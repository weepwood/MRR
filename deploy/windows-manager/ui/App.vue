<script setup>
import {ref,computed,onMounted,nextTick} from 'vue'
import {ListChecks,DatabaseBackup,HeartPulse,Activity,FolderPlus,LayoutDashboard,SlidersHorizontal,Package,History,Monitor,FlaskConical,RotateCcw,RefreshCw,ArrowRight,ChevronRight,ChevronDown,Globe,Server,Database,Check,ShieldCheck,Play,Square,Pause,RotateCw,CloudUpload,FileArchive,FileCheck2,ArrowLeft,TriangleAlert,HelpCircle,X,Search,CheckCircle2,LockKeyhole,HardDrive,FilePlus2} from 'lucide-vue-next'
import {useSession,scenarios,actions} from '@session'
import FieldOps from './FieldOps.vue'
import Upgrade from './Upgrade.vue'
import Changes from './Changes.vue'
import Backups from './Backups.vue'
import Editor from './Editor.vue'
import Diagnostics from './Diagnostics.vue'
const live=!!__LIVE__
const {field,stage,backups,upgrades,record,verifyDatabase,status,base,rootInput,progress,init,load,elevate,begin,denied,hint,page,scenario,history,stamp,state,config,pkg,error,busy,zipBusy,notice,readOnly,blocked,badge,toast,go,reset,refresh,canDeploy,perform,checkZIP,sample}=useSession()
const menu=[
 ['home','运维概览',LayoutDashboard,'运行管理'],
 ['tasks','业务任务',ListChecks],
 ['deploy','安装与部署',Package,'部署维护'],
 ['config','配置管理',SlidersHorizontal],
 ['archives','数据库备份',DatabaseBackup],
 ['incident','故障恢复',HeartPulse,'故障排查'],
 ['diagnostics','检查与诊断',Activity],
 ['logs','操作记录',History]
]
const stepNumber=computed(()=>Number((live?stage.value:busy.value)?.match(/^第 (\d)\/7 步/)?.[1])||0)
const upgrade=ref(),recovery=ref(false)
const previewRows=computed(()=>schema.value?.fields.filter(f=>f.key in pending.value).map(f=>({
 title:f.title.split(' · ')[0],private:f.masked,
 before:f.masked?'已隐藏':(live?base.value:config.value)[f.key]||'未设置或无法展示',
 after:f.masked?'将更新':pending.value[f.key]
}))||[])
const java=ref(''),dbChecked=ref(false)
const checkRequest=computed(()=>live?{root:status.value.root,java:java.value}:{
 scenario:scenario.value==='upgradeFail'&&!state.upgradeFault?'running':scenario.value,installed:state.installed,running:state.running,paused:state.paused,java:java.value,package:!!pkg.value,dbChecked:dbChecked.value
})
function activity(label){busy.value=label;if(live)progress.value=''}
function editorDB(row){dbChecked.value=row?.level==='ok';if(!live&&row)record('验证数据库',row.detail,true)}
function setJava(value){java.value=value;dbChecked.value=false}
function resetChecks(){java.value=schema.value.fields.find(f=>f.key==='@jdk').initial;dbChecked.value=false}
const fieldPage=computed(()=>['tasks','incident','archives'].includes(page.value))
const title=computed(()=>menu.find(item=>item[0]===page.value)?.[1])
const schema=ref(null),bootError=ref(''),term=ref(''),group=ref('全部'),logs=ref('全部')
const modal=ref(),op=ref(''),detail=ref(null),editing=ref(''),pending=ref({}),origin=ref(null)
const past=computed(()=>logs.value==='全部'?history.value:history.value.filter(h=>h.ok===(logs.value==='成功')))
const all=computed(()=>schema.value?[...schema.value.fields.filter(f=>f.key!=='@jdk'),...schema.value.readonly.map(f=>({...f,page:undefined}))]:[])
const list=computed(()=>all.value.filter(f=>(group.value==='全部'||f.group===group.value)&&(f.key+f.title+f.group).toLowerCase().includes(term.value.toLowerCase())))
const locked=computed(()=>live?hint.value:state.single||state.interrupted?'请先在「故障恢复」核实现场。':state.fault||state.conflict?'当前为故障演练，打开「检查与诊断」查看原因。':readOnly.value?'当前场景只可查看，请切换演练场景。':blocked.value?'仍有导出任务进行中。模拟停机和部署已锁定。':'')
const nodes=computed(()=>live?[
 [Globe,'入口网关','Nginx · '+(status.value.web||'—'),status.value.gateway],
 [Server,'MRR 后端','Java · '+(status.value.business||'—'),status.value.backend],
 [Database,'数据库','PostgreSQL','未直连检查']
]:[
 [Globe,'入口网关','Nginx  ·  80',!state.installed?'未安装':!state.running||state.interrupted?'已停止':state.paused?'维护中':'运行中'],
 [Server,'MRR 后端','Java 21  ·  18045',!state.installed?'未安装':state.running&&!state.single&&!state.interrupted?'运行中':'已停止'],
 [Database,'数据库','PostgreSQL 16  ·  5432',state.fault?'未核实':state.running?'连接正常':'已准备']
])
const statusClass=computed(()=>live?(badge.value?.startsWith('运行正常')?'good':state.running?'gold':'dim'):state.fault?'gold':!state.running?'dim':state.paused?'gold':'good')
function switchTo(p){recovery.value=false;document.querySelector('main')?.scrollTo(0,0);editing.value='';term.value='';group.value='全部';logs.value='全部';go(p)}
function startOver(){resetChecks();recovery.value=scenario.value==='recovery';editing.value='';reset(schema.value.fields);if(recovery.value)go('config');term.value='';group.value='全部';logs.value='全部'}
async function openEditor(kind){
 if(live&&!await begin(kind))return
 editing.value=kind;document.querySelector('main').scrollTo(0,0)
}
async function confirm(name,changes={},item=null){
 if(live&&!['help','detail','save'].includes(name)){
  if(await perform(name,changes))editing.value=''
  if(name==='deploy')await afterUpgrade()
  return
 }
 op.value=name;detail.value=item;pending.value=changes;origin.value=document.activeElement
 nextTick(()=>modal.value.showModal())
}
function cancel(){modal.value.close();op.value='';pending.value={};origin.value?.focus()}
async function run(){
 const name=op.value,changes=pending.value
 if(name==='deploy'&&changes.manual==='yes'&&!detail.value){detail.value={verified:true};return}
 if(!live&&scenario.value==='unknownTasks'&&state.running&&['stop','restart','deploy'].includes(name)){
  state.paused=true
  if((detail.value?.drain||0)<2){
   detail.value={...detail.value,drain:(detail.value?.drain||0)+1}
   return
  }
  state.exceptions.unshift({time:new Date().toLocaleTimeString(),action:actions[name][0]})
  record('人工排空例外','已模拟记录管理员确认与维护窗口')
 }
 cancel()
 if(await perform(name,changes)||!live)editing.value=''
 if(name==='deploy')await afterUpgrade()
}
async function afterUpgrade(){await nextTick();await upgrade.value?.reload();document.querySelector('main')?.scrollTo(0,0)}
function showBackups(value){recovery.value=value;document.querySelector('main')?.scrollTo(0,0)}
function display(f){
 if(live)return status.value.settings?.[f.key]||'未核实'
 if(f.page===undefined)return f.masked?'仅显示状态':({'server.port':'18045','management.server.port':'18046','server.address':'127.0.0.1','management.server.address':'127.0.0.1','app.status.enabled':'开启','app.status.zone-id':'Asia/Shanghai','management.endpoint.health.show-details':'never','spring.lifecycle.timeout-per-shutdown-phase':'30s','mrr.developer-mode.allowed':'关闭'}[f.key]||'按模板设置')
 const v=config.value[f.key]
 return f.masked?(v?'已配置 · 隐藏':'未配置'):v
}
onMounted(async()=>{
 try{
  const data=await window.go.main.Desktop.Schema()
  if(!data?.fields?.length||(!data.smoke&&!!data.live!==live))throw Error()
  if(live){if(!data.smoke)await init()}else reset(data.fields)
  schema.value=data;resetChecks()
  await nextTick()
  if(!document.querySelector('main h1'))throw Error()
  document.documentElement.dataset.ready='yes'
  if(data.smoke)await window.go.main.Desktop.Ready()
 }catch{schema.value=null;bootError.value='桌面校验组件未加载，请退出后重新打开应用。'}
})
</script>
<template>
<div class="frame" v-if="schema">
 <aside :inert="busy ? '' : null">
  <div class="brand"><b><FolderPlus :size="24"/></b><div>MRR<small>部署管理中心</small></div></div>
  <nav aria-label="主导航">
   <template v-for="[id,label,icon,section] of menu" :key="id">
    <small class="nav-group" v-if="section">{{section}}</small>
    <button :data-page="id" :class="{active:id===page}" :aria-current="id===page?'page':undefined" @click="switchTo(id)"><component :is="icon"/>{{label}}</button>
   </template>
  </nav>
  <div class="spacer"></div>
  <div class="sandbox" v-if="live"><span><ShieldCheck/> 本机管理</span><p>{{readOnly?'只读模式':'管理员模式'}} · Windows</p>
   <button class="text" v-if="readOnly" @click="elevate">以管理员身份打开</button></div>
  <div class="sandbox" v-else><span><FlaskConical/> 本地演练</span><p>服务和配置只在内存中模拟。可真实校验本机 ZIP。</p></div>
  <button class="help" @click="confirm('help')"><HelpCircle/>使用说明<small>{{schema.version}}</small></button>
 </aside>
 <section class="right" :inert="busy ? '' : null">
  <header v-if="live"><Monitor/><strong>{{status.host||'Windows 本机'}}</strong><span class="spacer"></span>
   <label for="root">安装目录</label><input class="root" id="root" v-model="rootInput" :disabled="!!editing||recovery" @keydown.enter="load"/>
   <button class="btn" @click="load" :disabled="!!editing||recovery">载入</button>
  </header>
  <header v-else><Monitor/><strong>MRR-DEMO-01</strong><i class="vline"></i> Windows Server 2022 <span class="spacer"></span>
   <label for="scene">演练场景</label><div class="select"><select id="scene" v-model="scenario" @change="startOver"><option v-for="(name,id) of scenarios" :value="id" :key="id">{{name}}</option></select><ChevronDown/></div>
   <button class="icon" title="重置当前场景" aria-label="重置当前场景" @click="startOver();toast('已重置当前场景')"><RotateCcw/></button>
  </header>
  <main>
   <div v-if="live&&notice" role="status" class="hint result">{{notice}}<span class="spacer"></span><button class="text" aria-label="关闭提示" @click="notice=''"><X/></button></div>
   <Diagnostics v-if="!editing&&page==='diagnostics'" :key="live?status.root:scenario" :request="checkRequest" :dirty="live&&(!status.root||rootInput!==status.root)" @go="switchTo" @java="setJava" @record="record" @activity="activity"/>
   <Backups v-else-if="page==='config'&&recovery" :api="backups" :disabled="blocked" @back="showBackups(false)" @done="showBackups(false)"/>
   <Editor v-else-if="editing"  :java="java" :verify="verifyDatabase" @java="setJava" @db="editorDB"  :fresh="editing==='install'" :fields="schema.fields" :base="live?base:config" :host="live?status.host:undefined" :pkg="pkg" @back="editing=''" @submit="changes=>confirm(editing,changes)"/>
   <template v-else>
    <div class="heading"><h1>{{title}}</h1>
     <template v-if="page==='home'"><span>上次检查 {{stamp}}</span>
      <button v-if="state.fault||(live&&state.installed&&(!state.running||status.health!=='UP'))" class="btn" @click="switchTo('incident')"><HeartPulse/>故障恢复</button>
      <button v-else class="btn" @click="switchTo('diagnostics')"><Activity/>巡检</button>
      <button class="btn" @click="refresh"><RefreshCw/>刷新</button>
      <button class="btn primary" @click="switchTo('deploy')"><CloudUpload/>{{state.installed?'部署新版本':'全新安装'}}</button>
     </template>
     <button v-if="page==='deploy'" class="btn" @click="switchTo('diagnostics')"><Activity/>{{state.installed?'运行巡检':'环境预检'}}</button>
     <button class="btn" v-if="page==='config'&&state.installed" :disabled="blocked" @click="showBackups(true)"><History/>备份与恢复</button>
     <button class="btn primary" v-if="page==='config'&&state.installed" @click="openEditor('save')" :disabled="blocked"><SlidersHorizontal/>编辑配置</button>
     <div class="select" v-if="page==='logs'"><select aria-label="筛选操作记录" v-model="logs"><option>全部</option><option>成功</option><option>失败</option></select><ChevronDown/></div>
    </div>
    <div class="hint" v-if="state.pending&&page!=='logs'"><RotateCw/>{{live?state.pending:'配置待重启'}} · 核实配置后方可升级<span class="spacer"/>
     <button v-if="page!=='home'" class="text" :disabled="live?!!denied(state.running?'restart':'start'):blocked" @click="confirm(state.running?'restart':'start')">{{state.running?'重启 MRR':'启动 MRR'}}</button>
    </div>
    <div v-if="locked&&!fieldPage&&page!=='logs'" class="hint"><TriangleAlert/>{{locked}}</div>
    <FieldOps v-if="fieldPage" :key="page+(live?status.root:state.session)" :api="field" :page="page" :state="state" :root="live?status.root:''" :readonly="readOnly" :dirty="live&&(!status.root||rootInput!==status.root)" @go="switchTo" @activity="activity" @record="record" @refresh="refresh"/>
    <div class="summary" v-if="page==='home'&&(!live||status.root)">
     <article class="health">
      <div class="headline"><b class="ring" :class="statusClass"><component :is="statusClass==='good'?Check:Pause"/></b>
       <div v-if="live"><h2>{{badge}}</h2><p>{{status.fresh?'请准备 JDK 21、专用空库和完整离线包。':'入口 '+status.entry+' · 健康 '+status.health+' · 管理端口 '+(status.management||'—')}}</p></div>
       <div v-else-if="state.fault"><h2>运行异常</h2><p>{{state.upgradeFault?'入口保持维护，后端健康检查失败，运行版本未核实。':'入口、后端健康和运行版本需要核实。'}}</p></div>
       <div v-else><h2>{{state.running&&!state.paused?'服务运行正常':badge}}</h2><p>{{!state.installed?'从安装与部署开始首次安装演练。':!state.running?'后端与网关均已停止，数据库保持运行。':state.paused?'入口返回维护提示，后端服务仍在运行。':'入口可访问，后端健康，运行版本与清单一致。'}}</p></div>
      </div>
      <div class="diagram">
       <div class="node" v-for="([icon,name,desc,status],idx) of nodes" :key="name">
        <div class="link" v-if="idx<2"><ChevronRight/></div>
        <b><component :is="icon"/></b><strong>{{name}}</strong><small>{{desc}}</small>
        <span :class="['status',status==='运行中'||status==='连接正常'?'good':status==='维护中'?'gold':'dim']"><i></i>{{status}}</span>
       </div>
      </div>
      <div class="row controls" v-if="state.installed">
       <template v-if="live?!status.stopped:state.running">
        <button class="btn" :disabled="live?!!denied('restart'):blocked" :title="live?denied('restart'):''" @click="confirm('restart')"><RotateCw/>重启 MRR</button>
        <button class="btn" :disabled="live?!!denied(state.paused?'resume':'pause'):blocked" :title="live?denied(state.paused?'resume':'pause'):''" @click="confirm(state.paused?'resume':'pause')"><component :is="state.paused?Play:Pause"/>{{state.paused?'恢复访问':'暂停访问'}}</button>
        <button class="btn danger" :disabled="live?!!denied('stop'):blocked" :title="live?denied('stop'):''" @click="confirm('stop')"><Square/>停止 MRR</button>
       </template>
       <button v-else class="btn primary" :disabled="live?!!denied('start'):blocked" :title="live?denied('start'):''" @click="confirm('start')"><Play/>启动 MRR</button>
      </div>
      <button class="btn primary" v-else @click="switchTo('deploy')"><FilePlus2/>进入首装向导</button>
     </article>
     <article class="environment">
      <h3>版本与环境<button class="text" @click="switchTo('config')">查看配置<ChevronRight/></button></h3>
      <dl v-if="live"><dt>部署版本</dt><dd><strong>{{state.version?'v'+state.version:'未核实'}}</strong><code>{{state.commit}}</code></dd>
       <dt>运行身份</dt><dd>{{status.identity}}</dd>
       <dt>前端模式</dt><dd>{{status.frontend||'未核实'}}</dd>
       <dt>安装目录</dt><dd><code>{{status.root}}</code></dd>
       <dt>网关维护</dt><dd>{{status.maintenance||'未核实'}}</dd>
      </dl>
      <dl v-else><dt>部署版本</dt><dd><strong>{{state.version?'v'+state.version:'未安装'}}</strong><code v-if="state.version">{{state.commit}}</code></dd>
       <dt>运行版本</dt><dd v-if="state.fault">{{state.upgradeFault?'未核实':'不一致'}}</dd><dd v-else>{{state.running?'v'+state.version:'未运行'}} <span v-if="state.running" class="pill good"><Check/>一致</span></dd>
       <dt>前端模式</dt><dd>JAR 内嵌</dd>
       <dt>安装目录</dt><dd><code>C:\MRR</code></dd>
       <dt>网关维护</dt><dd>{{state.paused?'已开启':'已关闭'}}</dd>
      </dl>
      <div class="disk" v-if="live"><div><HardDrive/>安装盘可用<span class="spacer"></span><strong>{{status.free}}</strong></div></div>
      <div class="disk" v-else><div><HardDrive/>系统盘可用<span class="spacer"></span><strong>148 GB</strong> / 256 GB</div><div class="meter"><span></span></div></div>
     </article>
    </div>
    <article v-if="page==='home'||page==='logs'" class="table">
      <h3 v-if="page==='home'">最近操作<button class="text" @click="switchTo('logs')">全部记录<ChevronRight/></button></h3>
      <p v-if="live&&page==='logs'" class="session">最近 100 条本次会话记录，关闭窗口后清除。</p>
      <table><thead><tr><th>时间</th><th>操作</th><th>结果</th><th>说明</th><th></th></tr></thead>
       <tbody><tr v-for="(line,i) of page==='home'?history.slice(0,3):past" :key="i">
        <td class="numeric">{{line.time}}</td><td>{{line.task}}</td><td><span class="pill" :class="line.ok?'good':'bad'">{{line.ok?'成功':'失败'}}</span></td><td>{{line.note}}</td>
        <td><button class="text" @click="confirm('detail',{},line)">详情</button></td></tr></tbody>
      </table><p class="empty" v-if="live&&!history.length">本次会话暂无操作。</p><p class="empty" v-else-if="page==='logs'&&!past.length">没有匹配的记录。</p>
    </article>
    <template v-if="page==='config'">
     <div class="hint" v-if="live&&status.unknown">另有 {{status.unknown}} 项未识别配置，保留原文件内容。</div>
     <article class="table" v-if="state.installed">
      <div class="filters"><label class="search"><Search/><input type="search" v-model="term" placeholder="搜索配置名、分组或键" aria-label="搜索配置"/></label>
       <div class="select"><select v-model="group" aria-label="配置分组"><option v-for="g of ['全部',...new Set(all.map(f=>f.group))]" :key="g">{{g}}</option></select><ChevronDown/></div><span class="spacer"></span>共 {{list.length}} 项</div>
      <table class="cfg"><thead><tr><th>分组</th><th>配置名称 / 键</th><th>{{live?'当前值':'演练值'}}</th><th>权限</th></tr></thead>
      <tbody><tr v-for="f in list" :key="f.key"><td>{{f.group}}</td><td>{{f.title.split(' · ')[0]}}<small>{{f.key}}</small></td>
       <td><LockKeyhole v-if="f.masked"/>{{display(f)}}</td><td>{{f.page===undefined||blocked?'只读':'可编辑'}}</td></tr></tbody></table>
      <p class="empty" v-if="!list.length">没有找到匹配的配置。</p>
     </article><article v-else class="empty">尚未安装 MRR。<button class="text" @click="switchTo('deploy')">前往首装向导<ArrowRight/></button></article>
    </template>
    <template v-if="page==='deploy'">
     <Upgrade v-if="state.installed" ref="upgrade" :key="live?status.root:scenario" :state="state" :pkg="pkg" :error="error" :read="upgrades" :blocked="live?blocked:readOnly" :reason="live?denied('deploy'):''" :allow="canDeploy(pkg)" :can-resume="live?!denied('resume'):!blocked" @go="switchTo" @resume="confirm('resume')" @choose="checkZIP" @sample="sample" @submit="data=>confirm('deploy',data)"/>
     <template v-else>
     <article class="deploy"><h3>安装到全新服务器<span class="pill blue">{{live?'全新安装':'首装演练'}}</span></h3>
      <div class="picker">
       <b><FileArchive/></b><h2>选择 Windows 完整离线包</h2><p>真实校验包内文件、版本清单、内嵌前端与运行时。校验过程不会执行包内程序。</p>
       <div class="row"><button class="btn primary" @click="dbChecked=false;checkZIP()"><ShieldCheck/>选择 ZIP 并校验</button><button v-if="!live" class="btn" @click="dbChecked=false;sample()">使用演练包</button></div>
      </div>
      <div class="hint danger" v-if="error"><TriangleAlert/>{{error}}</div>
      <template v-if="pkg"><h3><FileCheck2/>{{pkg.name}} <span :class="['pill',pkg.real?'good':'gold']">{{pkg.real?'文件校验通过':'模拟包 · 未校验'}}</span></h3>
       <dl><dt>目标版本</dt><dd>v{{pkg.version}} · 配置结构 v{{pkg.schema}} · {{pkg.manager}}</dd>
       <template v-if="pkg.real"><dt v-if="pkg.database">迁移范围</dt><dd v-if="pkg.database">{{pkg.database}}</dd><dt>解压内容</dt><dd>{{pkg.files}} 个文件 · {{(pkg.size/1048576).toFixed(1)}} MiB</dd><dt>提交</dt><dd><code>{{pkg.commit}}</code></dd><dt>SHA-256</dt><dd><code>{{pkg.hash}}</code></dd></template></dl>
       <div class="bottom"><p v-if="live">{{denied('install')||'请独立核对 SHA-256、备份和迁移兼容性。'}}</p><p v-else>{{!canDeploy(pkg)&&!blocked?'需选择更高版本。':pkg.real?'请向可信发布渠道独立核对 SHA-256。':'示例数据仅用于操作演练。'}}</p>
       <button class="btn primary" :disabled="!canDeploy(pkg)" @click="openEditor('install')">填写首装配置<ArrowRight/></button></div>
      </template>
     </article>
     <div class="footnote" v-if="live">请载入尚未创建的本机目录。准备 JDK 21、PostgreSQL 16 专用空库和影像账号。禁止对已有数据执行首装。</div>
     <div class="footnote" v-else>模拟前提为已准备 JDK 21 和 PostgreSQL 16 专用空库。切勿填写真实凭据。</div>
     </template>
    </template>
   </template>
  </main>
 </section>
 <dialog :class="{reviewSave:op==='save'}" ref="modal"  @cancel.prevent="cancel" aria-labelledby="modal-title">
  <button class="close icon" aria-label="关闭" @click="cancel"><X/></button>
  <h2 id="modal-title">{{detail?.drain?'任务状态未知 · '+detail.drain+'/2':op==='save'?'核对配置变更':op==='deploy'&&pending.manual==='yes'&&!detail?'缺少可信摘要':actions[op]?.[0]||(op==='detail'?detail?.task:live?'关于本机管理':'关于本地演练')}}</h2>
  <template v-if="detail?.drain">
   <p>{{detail.drain===1?'入口已进入维护。请在批准的维护窗口，通过业务页面和 DBA 独立核查所有后台任务、外部写入和计划任务。':'将记录管理员身份、时间与本次操作。若无法确认排空，请取消并保留维护。'}}</p>
   <div class="row end"><button class="btn" @click="cancel">取消并保留维护</button><button class="btn primary" @click="run">{{detail.drain===1?'已人工核实排空':'确认并记录例外'}}</button></div>
  </template>
  <template v-else-if="op==='save'">
   <p>共 {{previewRows.length}} 项。先自动备份当前配置，保存后由管理员择时重启。</p>
   <Changes :rows="previewRows"/>
   <div class="row end"><button class="btn" @click="cancel">返回修改</button><button class="btn primary" @click="run">确认保存</button></div>
  </template>
  <template v-else-if="op==='deploy'&&pending.manual==='yes'&&!detail">
   <p>未取得独立可信摘要。请通过获批交付记录核实来源、版本及交接人，无法确认时取消。</p>
   <div class="row end"><button class="btn" @click="cancel">取消</button><button class="btn primary" @click="run">已人工核验</button></div>
  </template>
  <template v-else-if="actions[op]">
   <p>{{actions[op][1]}}</p>
   <p v-if="op==='install'||op==='deploy'">目标版本 v{{pkg?.version}} · C:\MRR</p>
   <p v-if="op==='deploy'">升级后入口保持维护，验收后手动恢复访问。失败不自动回滚。</p>
   <div class="row end"><button class="btn" @click="cancel">取消</button><button class="btn" :class="op==='stop'?'danger':'primary'" @click="run">{{actions[op][2]}}</button></div>
  </template>
  <template v-else-if="op==='detail'"><p>{{detail.time}} · {{detail.ok?'成功':'失败'}}</p><p>{{detail.note}}</p></template>
  <template v-else-if="live"><p>仅控制本机 MRR 后端和网关，不启停 PostgreSQL。载入目录后检查状态，管理员操作将再次确认。</p><p>在安装与部署中选择完整离线包。操作前核对摘要、任务排空、独占与可恢复备份。请勿同时执行脚本。配置保存后需安排重启。</p></template>
  <template v-else><p>选「单项恢复」试着只启动后端，选「任务未知」练习停机例外，选「数据库备份」练习还原。选「全新服务器」模拟安装，在「配置恢复」比较备份。选「升级核对」或「升级失败」后核对摘要和三项条件，再模拟部署。切换场景会清空本次演练数据。</p><p>只有你选择的本地 ZIP 会被实际读取，并在临时目录校验。不接触 Windows 服务、数据库或现场配置。请使用虚构数据。</p></template>
 </dialog>
 <div v-if="busy" class="overlay" role="status"><div><RefreshCw/><section class="busyStep"><strong>{{live&&stage?stage:busy}}…</strong>
    <progress v-if="stepNumber" :value="stepNumber" max="7" aria-label="升级进度"></progress>
    <small v-if="live&&progress&&stage!==progress">{{progress}}</small></section></div></div>
 <div class="toast" v-else-if="!live&&notice" role="status"><CheckCircle2/>{{notice}}</div>
</div>
<div v-else class="empty">{{bootError||'正在加载部署管理中心…'}}</div>
</template>
