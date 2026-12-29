<script setup>
import {ref,computed,onMounted,nextTick} from 'vue'
import {FolderPlus,LayoutDashboard,SlidersHorizontal,Package,History,Monitor,FlaskConical,RotateCcw,RefreshCw,ArrowRight,ChevronRight,ChevronDown,Globe,Server,Database,Check,ShieldCheck,Play,Square,Pause,RotateCw,CloudUpload,FileArchive,FileCheck2,ArrowLeft,TriangleAlert,HelpCircle,X,Search,CheckCircle2,LockKeyhole,HardDrive,FilePlus2} from 'lucide-vue-next'
import {useSession,scenarios,actions} from './session'
import Editor from './Editor.vue'
const {page,scenario,history,stamp,state,config,pkg,error,busy,zipBusy,notice,readOnly,blocked,badge,toast,go,reset,refresh,canDeploy,perform,checkZIP,sample}=useSession()
const menu=[['home','运维概览',LayoutDashboard],['config','配置管理',SlidersHorizontal],['deploy','安装与部署',Package],['logs','操作记录',History]]
const title=computed(()=>menu.find(item=>item[0]===page.value)?.[1])
const schema=ref(null),bootError=ref(''),term=ref(''),group=ref('全部'),logs=ref('全部')
const modal=ref(),op=ref(''),detail=ref(null),editing=ref(''),pending=ref({}),origin=ref(null)
const past=computed(()=>logs.value==='全部'?history.value:history.value.filter(h=>h.ok===(logs.value==='成功')))
const all=computed(()=>schema.value?[...schema.value.fields.filter(f=>f.key!=='@jdk'),...schema.value.readonly.map(f=>({...f,page:undefined}))]:[])
const list=computed(()=>all.value.filter(f=>(group.value==='全部'||f.group===group.value)&&(f.key+f.title+f.group).toLowerCase().includes(term.value.toLowerCase())))
const locked=computed(()=>readOnly.value?'当前场景只可查看，请切换演练场景。':blocked.value?'仍有导出任务进行中。模拟停机和部署已锁定。':state.pending?'演练配置已保存，重启模拟服务后生效。':'')
const nodes=computed(()=>[
 [Globe,'入口网关','Nginx  ·  80',!state.installed?'未安装':!state.running?'已停止':state.paused?'维护中':'运行中'],
 [Server,'MRR 后端','Java 21  ·  18045',!state.installed?'未安装':state.running?'运行中':'已停止'],
 [Database,'数据库','PostgreSQL 16  ·  5432',state.running?'连接正常':'已准备']
])
const statusClass=computed(()=>!state.running?'dim':state.paused?'gold':'good')
function switchTo(p){editing.value='';term.value='';group.value='全部';logs.value='全部';go(p)}
function startOver(){editing.value='';reset(schema.value.fields);term.value='';group.value='全部';logs.value='全部'}
function openEditor(kind){editing.value=kind;document.querySelector('main').scrollTo(0,0)}
function confirm(name,changes={},item=null){
 op.value=name;detail.value=item;pending.value=changes;origin.value=document.activeElement
 nextTick(()=>modal.value.showModal())
}
function cancel(){modal.value.close();op.value='';pending.value={};origin.value?.focus()}
function run(){
 const name=op.value,changes=pending.value;cancel();editing.value='';perform(name,changes)
}
function display(f){
 if(f.page===undefined)return f.masked?'仅显示状态':({'server.port':'18045','management.server.port':'18046','server.address':'127.0.0.1','management.server.address':'127.0.0.1','app.status.enabled':'开启','app.status.zone-id':'Asia/Shanghai','management.endpoint.health.show-details':'never','spring.lifecycle.timeout-per-shutdown-phase':'30s','mrr.developer-mode.allowed':'关闭'}[f.key]||'按模板设置')
 const v=config.value[f.key]
 return f.masked?(v?'已配置 · 隐藏':'未配置'):v
}
onMounted(async()=>{
 try{
  schema.value=await window.go.main.Desktop.Schema()
  if(!schema.value?.fields?.length)throw Error()
  startOver()
  await nextTick()
  document.documentElement.dataset.ready='yes'
 }catch{bootError.value='桌面校验组件未加载，请退出后重新打开应用。'}
})
</script>
<template>
<div class="frame" v-if="schema">
 <aside>
  <div class="brand"><b><FolderPlus :size="24"/></b><div>MRR<small>部署管理中心</small></div></div>
  <nav aria-label="主导航">
   <button v-for="[id,label,icon] of menu" :key="id" :class="{active:id===page}" :aria-current="id===page?'page':undefined" @click="switchTo(id)"><component :is="icon"/>{{label}}</button>
  </nav>
  <div class="spacer"></div>
  <div class="sandbox"><span><FlaskConical/> 本地演练</span><p>服务和配置只在内存中模拟。可真实校验本机 ZIP。</p></div>
  <button class="help" @click="confirm('help')"><HelpCircle/>使用说明<small>0.2.0</small></button>
 </aside>
 <section class="right">
  <header><Monitor/><strong>MRR-DEMO-01</strong><i class="vline"></i> Windows Server 2022 <span class="spacer"></span>
   <label for="scene">演练场景</label><div class="select"><select id="scene" v-model="scenario" @change="startOver"><option v-for="(name,id) of scenarios" :value="id" :key="id">{{name}}</option></select><ChevronDown/></div>
   <button class="icon" title="重置当前场景" aria-label="重置当前场景" @click="startOver();toast('已重置当前场景')"><RotateCcw/></button>
  </header>
  <main>
   <Editor v-if="editing" :fresh="editing==='install'" :fields="schema.fields" :base="config" :pkg="pkg" @back="editing=''" @submit="changes=>confirm(editing,changes)"/>
   <template v-else>
    <div class="heading"><h1>{{title}}</h1>
     <template v-if="page==='home'"><span>上次检查 {{stamp}}</span>
      <button class="btn" @click="refresh"><RefreshCw/>刷新</button>
      <button class="btn primary" @click="switchTo('deploy')"><CloudUpload/>{{state.installed?'部署新版本':'全新安装'}}</button>
     </template>
     <button class="btn primary" v-if="page==='config'&&state.installed" @click="openEditor('save')" :disabled="blocked"><SlidersHorizontal/>编辑配置</button>
     <div class="select" v-if="page==='logs'"><select aria-label="筛选操作记录" v-model="logs"><option>全部</option><option>成功</option><option>失败</option></select><ChevronDown/></div>
    </div>
    <div v-if="locked&&page!=='logs'" class="hint"><TriangleAlert/>{{locked}}</div>
    <div class="summary" v-if="page==='home'">
     <article class="health">
      <div class="headline"><b class="ring" :class="statusClass"><component :is="state.running&&!state.paused?Check:Pause"/></b>
       <div><h2>{{state.running&&!state.paused?'服务运行正常':badge}}</h2><p>{{!state.installed?'从安装与部署开始首次安装演练。':!state.running?'后端与网关均已停止，数据库保持运行。':state.paused?'入口返回维护提示，后端服务仍在运行。':'入口可访问，后端健康，运行版本与清单一致。'}}</p></div>
      </div>
      <div class="diagram">
       <div class="node" v-for="([icon,name,desc,status],idx) of nodes" :key="name">
        <div class="link" v-if="idx<2"><ChevronRight/></div>
        <b><component :is="icon"/></b><strong>{{name}}</strong><small>{{desc}}</small>
        <span :class="['status',status==='运行中'||status==='连接正常'?'good':status==='维护中'?'gold':'dim']"><i></i>{{status}}</span>
       </div>
      </div>
      <div class="row controls" v-if="state.installed">
       <template v-if="state.running">
        <button class="btn" :disabled="blocked" @click="confirm('restart')"><RotateCw/>重启 MRR</button>
        <button class="btn" :disabled="blocked" @click="confirm(state.paused?'resume':'pause')"><component :is="state.paused?Play:Pause"/>{{state.paused?'恢复访问':'暂停访问'}}</button>
        <button class="btn danger" :disabled="blocked" @click="confirm('stop')"><Square/>停止 MRR</button>
       </template>
       <button v-else class="btn primary" :disabled="blocked" @click="confirm('start')"><Play/>启动 MRR</button>
      </div>
      <button class="btn primary" v-else @click="switchTo('deploy')"><FilePlus2/>进入首装向导</button>
     </article>
     <article class="environment">
      <h3>版本与环境<button class="text" @click="switchTo('config')">查看配置<ChevronRight/></button></h3>
      <dl><dt>部署版本</dt><dd><strong>{{state.version?'v'+state.version:'未安装'}}</strong><code v-if="state.version">{{state.commit}}</code></dd>
       <dt>运行版本</dt><dd>{{state.running?'v'+state.version:'未运行'}} <span v-if="state.running" class="pill good"><Check/>一致</span></dd>
       <dt>前端模式</dt><dd>JAR 内嵌</dd>
       <dt>安装目录</dt><dd><code>C:\MRR</code></dd>
       <dt>网关维护</dt><dd>{{state.paused?'已开启':'已关闭'}}</dd>
      </dl>
      <div class="disk"><div><HardDrive/>系统盘可用<span class="spacer"></span><strong>148 GB</strong> / 256 GB</div><div class="meter"><span></span></div></div>
     </article>
    </div>
    <article v-if="page==='home'||page==='logs'" class="table">
      <h3 v-if="page==='home'">最近操作<button class="text" @click="switchTo('logs')">全部记录<ChevronRight/></button></h3>
      <table><thead><tr><th>时间</th><th>操作</th><th>结果</th><th>说明</th><th></th></tr></thead>
       <tbody><tr v-for="(line,i) of page==='home'?history.slice(0,3):past" :key="i">
        <td class="numeric">{{line.time}}</td><td>{{line.task}}</td><td><span class="pill" :class="line.ok?'good':'bad'">{{line.ok?'成功':'失败'}}</span></td><td>{{line.note}}</td>
        <td><button class="text" @click="confirm('detail',{},line)">详情</button></td></tr></tbody>
      </table><p class="empty" v-if="page==='logs'&&!past.length">没有匹配的记录。</p>
    </article>
    <template v-if="page==='config'">
     <article class="table" v-if="state.installed">
      <div class="filters"><label class="search"><Search/><input type="search" v-model="term" placeholder="搜索配置名、分组或键" aria-label="搜索配置"/></label>
       <div class="select"><select v-model="group" aria-label="配置分组"><option v-for="g of ['全部',...new Set(all.map(f=>f.group))]" :key="g">{{g}}</option></select><ChevronDown/></div><span class="spacer"></span>共 {{list.length}} 项</div>
      <table class="cfg"><thead><tr><th>分组</th><th>配置名称 / 键</th><th>演练值</th><th>权限</th></tr></thead>
      <tbody><tr v-for="f in list" :key="f.key"><td>{{f.group}}</td><td>{{f.title.split(' · ')[0]}}<small>{{f.key}}</small></td>
       <td><LockKeyhole v-if="f.masked"/>{{display(f)}}</td><td>{{f.page===undefined||blocked?'只读':'可编辑'}}</td></tr></tbody></table>
      <p class="empty" v-if="!list.length">没有找到匹配的配置。</p>
     </article><article v-else class="empty">尚未安装 MRR。<button class="text" @click="switchTo('deploy')">前往首装向导<ArrowRight/></button></article>
    </template>
    <template v-if="page==='deploy'">
     <article class="deploy"><h3>{{state.installed?'更新应用版本':'安装到全新服务器'}}<span class="pill blue">{{state.installed?'当前 v'+state.version:'首装演练'}}</span></h3>
      <div class="picker">
       <b><FileArchive/></b><h2>选择 Windows 完整离线包</h2><p>真实校验包内文件、版本清单、内嵌前端与运行时。校验过程不会执行包内程序。</p>
       <div class="row"><button class="btn primary" @click="checkZIP"><ShieldCheck/>选择 ZIP 并校验</button><button class="btn" @click="sample">使用演练包</button></div>
      </div>
      <div class="hint danger" v-if="error"><TriangleAlert/>{{error}}</div>
      <template v-if="pkg"><h3><FileCheck2/>{{pkg.name}} <span :class="['pill',pkg.real?'good':'gold']">{{pkg.real?'文件校验通过':'模拟包 · 未校验'}}</span></h3>
       <dl><dt>目标版本</dt><dd>v{{pkg.version}} · 配置结构 v{{pkg.schema}} · {{pkg.manager}}</dd>
       <template v-if="pkg.real"><dt>解压内容</dt><dd>{{pkg.files}} 个文件 · {{(pkg.size/1048576).toFixed(1)}} MiB</dd><dt>提交</dt><dd><code>{{pkg.commit}}</code></dd><dt>SHA-256</dt><dd><code>{{pkg.hash}}</code></dd></template></dl>
       <div class="bottom"><p>{{!canDeploy(pkg)&&!blocked?'需选择更高版本。':pkg.real?'请向可信发布渠道独立核对 SHA-256。':'示例数据仅用于操作演练。'}}</p>
       <button class="btn primary" :disabled="!canDeploy(pkg)" @click="state.installed?confirm('deploy'):openEditor('install')">{{state.installed?'模拟部署':'填写首装配置'}}<ArrowRight/></button></div>
      </template>
     </article>
     <div class="footnote">{{state.installed?'要试用全新安装，请在右上角选择「全新服务器」。':'模拟前提为已准备 JDK 21 和 PostgreSQL 16 专用空库。切勿填写真实凭据。'}}</div>
    </template>
   </template>
  </main>
 </section>
 <dialog ref="modal" @cancel.prevent="cancel" aria-labelledby="modal-title">
  <button class="close icon" aria-label="关闭" @click="cancel"><X/></button>
  <h2 id="modal-title">{{actions[op]?.[0]||(op==='detail'?detail?.task:'关于本地演练')}}</h2>
  <template v-if="actions[op]">
   <p>{{actions[op][1]}}</p>
   <p v-if="op==='install'||op==='deploy'">目标版本 v{{pkg?.version}} · C:\MRR</p>
   <p v-if="op==='save'">涉及 {{Object.keys(pending).length}} 项 · {{schema.fields.filter(f=>f.key in pending).map(f=>f.title.split(' · ')[0]).join('、')}}</p>
   <div class="row end"><button class="btn" @click="cancel">取消</button><button class="btn" :class="op==='stop'?'danger':'primary'" @click="run">{{actions[op][2]}}</button></div>
  </template>
  <template v-else-if="op==='detail'"><p>{{detail.time}} · {{detail.ok?'成功':'失败'}}</p><p>{{detail.note}}</p></template>
  <template v-else><p>选「全新服务器」可模拟安装，选「正常运行」可编辑 19 项配置、启停和更新。切换场景会清空本次演练数据。</p><p>只有你选择的本地 ZIP 会被实际读取，并在临时目录校验。不接触 Windows 服务、数据库或现场配置。请使用虚构数据。</p></template>
 </dialog>
 <div v-if="busy" class="overlay" role="status"><div><RefreshCw/>{{busy}}…</div></div>
 <div class="toast" v-else-if="notice" role="status"><CheckCircle2/>{{notice}}</div>
</div>
<div v-else class="empty">{{bootError||'正在加载部署管理中心…'}}</div>
</template>
