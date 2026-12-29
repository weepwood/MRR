<script setup>
import SingleDB from './SingleDB.vue'
import Vault from './Vault.vue'
import {createVault,localDatabase} from './vault'
import PlanPanel from './PlanPanel.vue'
import {createPlans,peerMode} from './plans'
import MenuSelect from './MenuSelect.vue'
import Run from './Run.vue'
import ChangePorts from './ChangePorts.vue'
import {Network,Settings2} from 'lucide-vue-next'
import SetupGuide from "./SetupGuide.vue"
import {defaults,address} from "./installPorts"
import {ref,computed,onMounted,onBeforeUnmount,nextTick,watch} from 'vue'
import {ListChecks,DatabaseBackup,HeartPulse,Activity,FolderPlus,LayoutDashboard,SlidersHorizontal,Package,History,Monitor,FlaskConical,RotateCcw,RefreshCw,ArrowRight,ChevronRight,Globe,Server,Database,Check,ShieldCheck,Play,Square,Pause,RotateCw,CloudUpload,ArrowLeft,TriangleAlert,HelpCircle,X,Search,CheckCircle2,LockKeyhole,HardDrive,FilePlus2} from 'lucide-vue-next'
import {useSession,scenarios,actions} from '@session'
import {RadioTower,BellRing,ClipboardList,ServerCog,ChartNoAxesCombined} from 'lucide-vue-next'
import Duty from './duty/Duty.vue'
import FieldOps from './FieldOps.vue'
import Upgrade from './Upgrade.vue'
import ConfigCenter from './ConfigCenter.vue'
import OperationLog from './OperationLog.vue'
import Backups from './Backups.vue'
import Editor from './Editor.vue'
import Diagnostics from './Diagnostics.vue'
const live=!!__LIVE__
const {manage,track,fault,duty,center,field,stage,backups,upgrades,record,verifyDatabase,status,base,rootInput,progress,init,load,elevate,begin,denied,hint,page,scenario,history,stamp,state,config,pkg,error,busy,zipBusy,notice,readOnly,blocked,badge,toast,go,reset,refresh,canDeploy,perform,checkZIP,sample}=useSession()
const plans=createPlans()
const vault=createVault()
const local=localDatabase(()=>live?status.value.root:"")
const pendingAlerts=ref(0)
const menu=[
 ['duty','运维概览',LayoutDashboard,'运行值守'],
 ['scan','业务巡检',Activity],
 ['alerts','告警中心',BellRing],
 ['watch','后台值守',RadioTower],
 ['storage','容量与备份',ChartNoAxesCombined],
 ['shift','值班交接',ClipboardList],
 ['home','服务控制',ServerCog,'部署维护'],
 ['tasks','业务任务',ListChecks],
 ['deploy','安装与部署',Package],
 ['config','配置管理',SlidersHorizontal],
 ['archives','数据库备份',DatabaseBackup],
 ['incident','故障恢复',HeartPulse,'故障排查'],
 ['diagnostics','检查与诊断',Activity],
 ['daily','定时备份',DatabaseBackup],
 ['client','客户端检测',Monitor],
 ['logs','操作记录',History]
]
const stepNumber=computed(()=>Number((live?stage.value:busy.value)?.match(/^第 (\d)\/7 步/)?.[1])||0)
const upgrade=ref(),recovery=ref(false)
const java=ref(''),dbChecked=ref(false)
const ports=ref({...defaults})
const freshOnly=computed(()=>!state.installed&&(!live||status.value.fresh))
const pages=[['run','运行',Activity],['config','配置',SlidersHorizontal],['archives','备份',DatabaseBackup],['deploy','安装与升级',Package]]
const navigation=[...pages,['tools','更多工具',Settings2],['client','客户端检测',Monitor]]
const tools=ref(),portDialog=ref(false),toolsOpen=ref(false)
const selected=computed(()=>toolsOpen.value?'tools':page.value==='single'?'config':page.value==='localVault'?'archives':['config','deploy','archives','client','run'].includes(page.value)?page.value:['storage','daily','vault'].includes(page.value)?'archives':'tools')
const extras=computed(()=>menu.filter(([id])=>!['config','archives','deploy','client','daily'].includes(id)&&(!freshOnly.value||['home','incident','diagnostics','logs','client'].includes(id))))
const activeChange=computed(()=>live?status.value.portChange:state.portChange)
const previous=computed(()=>live?status.value.previousPorts:state.previousPorts)
const current=computed(()=>live?{'@webPort':status.value.web,'@appPort':status.value.business,'@managementPort':status.value.management}:ports.value)
const unverified=computed(()=>live&&!!(fault.value||rootInput.value!==status.value.root))
const portBlock=computed(()=>{
 if(readOnly.value||unverified.value)return '请以管理员身份载入当前目录'
 if(activeChange.value==='invalid')return '备份校验失败，请检查关联配置'
 if(dirty.value)return '请先处理配置草稿'
 if(activeChange.value)return ''
 if(state.pending||state.review?.state&&state.review.state!=='accepted')return '请先重启并验收已有配置'
 if(blocked.value||!live&&scenario.value==='unknownTasks')return '请先核对服务和业务任务'
 if(live&&!status.value.running&&!status.value.stopped)return '请先核实两项服务状态'
 return ''
})
function more(id){tools.value.close();switchTo(id)}
async function changePorts(base,next){
 portDialog.value=false
 if(portBlock.value)return
 const id=activeChange.value||'', label=id?'恢复原端口':'更换端口'
 if(live){
  const root=status.value.root
  const done=await manage(label,()=>window.go.main.Live.ChangePorts(root,id?{}:base,id?{}:next,id))
  if(done||activeChange.value){const note=notice.value;go('run');notice.value=note}
  return
 }
 for(const step of ['模拟核对任务与维护','模拟备份并切换端口','模拟核实健康和版本']){
  busy.value=step;await new Promise(r=>setTimeout(r,320))
 }
 state.previousPorts=id?null:base;state.portChange=id?'':'demo'
 ports.value=next;state.running=true;state.paused=true
 config.value['server.port']=next['@appPort'];config.value['management.server.port']=next['@managementPort']
 config.value['app.status.frontend-health-url']=address(next['@webPort'])+'healthz.txt'
 track(label,'核实验收');record(label,'已核实版本，保持维护');busy.value=''
 go('run');toast(label+'完成，等待手动恢复访问')
}

watch(()=>live?status.value.root:state.session,()=>{ports.value={...defaults}})
const checkRequest=computed(()=>live?{root:status.value.root,installed:state.installed,java:java.value,ports:state.installed?undefined:ports.value}:{
 ports:state.installed?undefined:ports.value,
 scenario:scenario.value==='upgradeFail'&&!state.upgradeFault?'running':scenario.value,installed:state.installed,running:state.running,paused:state.paused,java:java.value,package:!!pkg.value,dbChecked:dbChecked.value
})
const lastExam=ref(null),afterInstall=ref(false)
let expires
function rememberExam(r){
 clearTimeout(expires)
 lastExam.value=r
 if(r&&!r.failed&&r.level==='ok')expires=setTimeout(()=>{lastExam.value=null},300000)
}
onBeforeUnmount(()=>clearTimeout(expires))
watch(()=>live?status.value.root:state.session,()=>{afterInstall.value=false})
watch(()=>JSON.stringify([unverified.value,live?status.value.root:state.session,state.installed,state.version,state.fullCommit,state.running,state.paused,state.pending,state.review?.state,readOnly.value,
 live?[status.value.entry,status.value.health,status.value.identity,status.value.web,status.value.business,status.value.management,status.value.issues]:[ports.value,state.fault]]),()=>rememberExam(null))
function activity(label){busy.value=label;if(live)progress.value=''}
async function chooseSetup(){dbChecked.value=false;await checkZIP()}
function editorDB(row){dbChecked.value=row?.level==='ok';if(!live&&row)record('验证数据库',row.detail,true)}
function setJava(value){java.value=value;dbChecked.value=false}
function resetChecks(){java.value=schema.value.fields.find(f=>f.key==='@jdk').initial;dbChecked.value=false}
const fieldPage=computed(()=>['tasks','incident','archives'].includes(page.value))
const title=computed(()=>pages.find(item=>item[0]===page.value)?.[1]||menu.find(item=>item[0]===page.value)?.[1])
const schema=ref(null),bootError=ref('')
const modal=ref(),op=ref(''),detail=ref(null),editing=ref(''),pending=ref({}),origin=ref(null)
const locked=computed(()=>live?hint.value:state.single||state.interrupted?'请先在「故障恢复」核实现场。':state.fault||state.conflict?'当前为故障演练，打开「检查与诊断」查看原因。':readOnly.value?'当前场景只可查看，请切换演练场景。':blocked.value?'仍有导出任务进行中。模拟停机和部署已锁定。':'')
const nodes=computed(()=>live?[
 [Globe,'入口网关','Nginx · '+(status.value.web||'—'),status.value.gateway],
 [Server,'MRR 后端','Java · '+(status.value.business||'—'),status.value.backend],
 [Database,'数据库','PostgreSQL','未直连检查']
]:[
 [Globe,'入口网关','Nginx  ·  '+ports.value['@webPort'],!state.installed?'未安装':!state.running||state.interrupted?'已停止':state.paused?'维护中':'运行中'],
 [Server,'MRR 后端','Java 21  ·  '+ports.value['@appPort'],!state.installed?'未安装':state.running&&!state.single&&!state.interrupted?'运行中':'已停止'],
 [Database,'数据库','PostgreSQL 16  ·  5432',state.fault?'未核实':state.running?'连接正常':'已准备']
])
const statusClass=computed(()=>live?(badge.value?.startsWith('运行正常')?'good':state.running?'gold':'dim'):state.fault?'gold':!state.running?'dim':state.paused?'gold':'good')
const panel=ref(),dirty=ref(false),leaveDialog=ref(),focusId=ref(''),focusKey=ref('')
let leaveAction
function guarded(fn){
 if(!dirty.value)return fn()
 leaveAction=fn;leaveDialog.value.showModal()
}
function discard(){
 leaveDialog.value.close();panel.value?.clear();leaveAction?.();leaveAction=null
}
function switchTo(p,key=''){
 if(page.value==='config'&&p==='config'&&dirty.value)return
 guarded(()=>{
  recovery.value=false;focusKey.value=key;editing.value=''
  document.querySelector('main')?.scrollTo(0,0);go(p)
 })
}
function startOver(scene=scenario.value){
 guarded(()=>{
  local.reset();vault.reset();plans.reset();scenario.value=scene;focusKey.value=focusId.value=''
  resetChecks();recovery.value=scene==='recovery';editing.value='';reset(schema.value.fields)
  if(recovery.value)go('config')
  document.querySelector('main')?.scrollTo(0,0)
 })
}
const scenes=Object.entries(scenarios).map(([value,label])=>({value,label}))
async function openEditor(kind){
 if(live&&!await begin(kind))return
 editing.value=kind;document.querySelector('main').scrollTo(0,0)
}
async function confirm(name,changes={},item=null){
 if(live&&!['help','detail'].includes(name)){
  const main=page.value==='run'
  if(await perform(name,changes)){rememberExam(null);afterInstall.value=name==='install';editing.value='';if(main||name==='install'){const note=notice.value;go('run');notice.value=note}}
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
 if(await perform(name,changes)||!live){editing.value='';rememberExam(null);afterInstall.value=name==='install'}
 if(name==='deploy')await afterUpgrade()
}
async function afterUpgrade(){await nextTick();await upgrade.value?.reload();document.querySelector('main')?.scrollTo(0,0)}
function showBackups(value,id=''){
 guarded(()=>{
  focusId.value=id;focusKey.value='';recovery.value=value
  document.querySelector('main')?.scrollTo(0,0)
 })
}
function linkBackup(id){switchTo('config');showBackups(true,id)}
onMounted(async()=>{
 try{
  const data=await window.go.main.Desktop.Schema()
  if(!data?.fields?.length||(!data.smoke&&!!data.live!==live))throw Error()
  if(live){
   if(!data.smoke){
    await init()
    if(!readOnly.value&&!state.installed){
     try{if((await vault.read()).enabled)go('vault');else if((await plans.read(peerMode,'')).enabled)go('client')}catch{notice.value='异机备份或客户端任务待核实，请打开对应页面检查。'}
    }
   }
  }else{
   if(data.startConfig)scenario.value='configuration'
   if(data.startPorts)scenario.value='ports'
   reset(data.fields)
   if(data.startLogs)go('logs')
   if(data.startClient)go('client')
   if(data.startBackup)go('daily')
   if(data.startSingle){await local.inspect('','check');go('single')}
   if(data.startVault){vault.demo();go('vault')}
  }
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
   <button v-for="[id,label,icon] in navigation" :key="id" :data-page="id"
    :class="{active:id===selected,moreTools:id==='tools',clientLink:id==='client'}"
    :aria-current="id===selected?'page':undefined" :aria-haspopup="id==='tools'?'dialog':undefined"
    @click="id==='tools'?(toolsOpen=true,tools.showModal()):switchTo(id)"><component :is="icon"/>{{label}}</button>
  </nav>
  <div class="spacer"></div>
  <div class="sandbox" v-if="live"><span><ShieldCheck/> 本机管理</span><p>{{readOnly?'只读模式':'管理员模式'}} · Windows</p>
   <button class="text" v-if="readOnly" @click="elevate">以管理员身份打开</button></div>
  <div class="sandbox" v-else><span><FlaskConical/> 本地演练</span><p>服务和配置只在内存中模拟。可真实校验本机 ZIP。</p></div>
  <button class="help" @click="confirm('help')"><HelpCircle/>使用说明<small>{{schema.version}}</small></button>
 </aside>
 <section class="right" :inert="busy ? '' : null">
  <header v-if="live"><Monitor/><strong>{{status.host||'Windows 本机'}}</strong><span class="spacer"></span>
   <span v-if="page==='vault'">独立备份机 · 本机受限存储</span>
   <span v-else-if="page==='client'">院内访问检查 · 无需安装业务服务</span>
   <template v-else><label for="root">安装目录</label><input class="root" id="root" v-model="rootInput" :disabled="!!editing||recovery||dirty" @keydown.enter="load"/>
   <button class="btn" @click="load" :disabled="!!editing||recovery||dirty">载入</button></template>
  </header>
  <header v-else><Monitor/><strong>MRR-DEMO-01</strong><i class="vline"></i> Windows Server 2022 <span class="spacer"></span>
   <label for="scene">演练场景</label><MenuSelect id="scene" label="演练场景" :model-value="scenario" :options="scenes" :width="220" @update:model-value="startOver"/>
   <button class="icon" title="重置当前场景" aria-label="重置当前场景" @click="startOver()"><RotateCcw/></button>
  </header>
  <main>
   <div v-if="live&&notice" role="status" class="hint result">{{notice}}<span class="spacer"></span><button class="text" aria-label="关闭提示" @click="notice=''"><X/></button></div>
   <div class="hint portWait" role="status" v-if="!editing&&activeChange">
    <Network/>{{activeChange==='invalid'?'端口备份校验失败，请人工核实，勿开放入口。':'端口变更待核实。恢复访问前可还原原端口。'}}
    <span class="spacer"/><button v-if="previous" class="text" :disabled="!!portBlock" @click="portDialog=true">还原原端口</button>
   </div>
   <Run :plans="plans" :exam="lastExam" :installed-now="afterInstall" v-if="!editing&&page==='run'" :state="state" :status="status" :stamp="stamp" :duty="duty" :limited="readOnly" :blocked="blocked" :ports="ports" :denied="denied" :history="history" :changed="unverified" @refresh="refresh" @tools="tools.showModal()" @info="toast" @go="switchTo" @confirm="confirm"/>
   <SingleDB v-else-if="!editing&&page==='single'" :key="live?status.root:state.session" :root="live?status.root:''" :api="local" :limited="readOnly||unverified" @go="switchTo" @activity="activity"/>
   <Vault v-else-if="!editing&&page==='localVault'" :key="'local'+(live?status.root:state.session)" :local="true" :api="local" :limited="readOnly||unverified" @go="switchTo" @activity="activity" @record="record"/>
   <Vault v-else-if="!editing&&page==='vault'" :api="vault" :limited="readOnly" @go="switchTo" @activity="activity" @record="record"/>
   <PlanPanel v-else-if="!editing&&['daily','client'].includes(page)" :key="page+(live?status.root:state.session)" :api="plans" :page="page" :root="live?status.root:''" :limited="readOnly" :changed="unverified" :installed="state.installed" @go="switchTo" @activity="activity" @record="record"/>
   <Duty v-else-if="!editing&&['duty','scan','alerts','watch','storage','shift'].includes(page)" :key="live?status.root:state.session" :page="page" :title="title" :api="duty" @count="pendingAlerts=$event" :state="state" :root="live?status.root:''" :limited="readOnly" :changed="live&&rootInput!==status.root" :scenario="scenario" @go="switchTo" @activity="activity"/>
   <Diagnostics @exam="rememberExam" v-else-if="!editing&&page==='diagnostics'" :key="live?status.root:scenario" :request="checkRequest" :dirty="live&&(!status.root||unverified)" @go="switchTo" @java="setJava" @record="record" @activity="activity"/>
   <Backups v-else-if="page==='config'&&recovery" :api="backups" :focus-id="focusId" :disabled="blocked" @back="showBackups(false)" @done="showBackups(false)"/>
   <Editor v-else-if="editing"  v-model:ports="ports" :port-root="live?status.root:''" :scenario="scenario" :java="java" :verify="verifyDatabase" @java="setJava" @db="editorDB"  :fresh="editing==='install'" :fields="schema.fields" :base="live?base:config" :host="live?status.host:undefined" :pkg="pkg" @back="editing=''" @submit="changes=>confirm(editing,changes)"/>
   <template v-else>
    <div class="heading"><h1>{{title}}</h1>
     <template v-if="page==='home'"><span>上次检查 {{stamp}}</span>
      <button v-if="state.fault||(live&&state.installed&&(!state.running||status.health!=='UP'))" class="btn" @click="switchTo('incident')"><HeartPulse/>故障恢复</button>
      <button v-else class="btn" @click="switchTo('diagnostics')"><Activity/>巡检</button>
      <button class="btn" @click="refresh"><RefreshCw/>刷新</button>
      <button class="btn primary" @click="switchTo('deploy')"><CloudUpload/>{{state.installed?'部署新版本':'全新安装'}}</button>
     </template>
     <button v-if="page==='deploy'" class="btn" @click="switchTo('diagnostics')"><Activity/>{{state.installed?'运行巡检':'环境预检'}}</button>
     <button v-if="page==='config'&&state.installed" class="btn singleLink" :disabled="blocked||unverified" @click="switchTo('single')"><Database/>数据库管理</button>
     <button v-if="page==='archives'&&state.installed" class="btn primary localLink" @click="switchTo('localVault')"><ShieldCheck/>本机物理备份</button>
     <button v-if="page==='archives'" class="btn vaultLink" :class="{primary:!state.installed}" @click="switchTo('vault')"><HardDrive/>异机备份</button>
     <button v-if="page==='archives'&&state.installed" class="btn dailyLink" @click="switchTo('daily')"><DatabaseBackup/>定时备份</button>
     <button v-if="page==='archives'&&state.installed" class="btn" @click="switchTo('storage')">容量与备份</button>
     <button v-if="page==='config'&&state.installed&&!activeChange" class="btn changePortBtn" :disabled="!!portBlock" :title="portBlock" @click="portDialog=true"><Network/>更换端口</button>
     <button class="btn" v-if="page==='config'&&state.installed" :disabled="blocked" @click="showBackups(true)"><History/>备份与恢复</button>
     <button class="btn primary" v-if="page==='config'&&state.installed&&panel?.count" @click="panel.review()" :disabled="!panel?.count||blocked||!!panel?.inline"><ListChecks/>核对变更（{{panel?.count||0}}）</button>
    </div>
    <div class="hint" v-if="state.pending&&page!=='logs'"><RotateCw/>{{live?state.pending:'配置待重启'}} · 核实配置后方可升级<span class="spacer"/>
     <button v-if="page!=='home'" class="text" :disabled="dirty||(live?!!denied(state.running?'restart':'start'):blocked)" @click="confirm(state.running?'restart':'start')">{{state.running?'重启 MRR':'启动 MRR'}}</button>
    </div>
    <div class="hint" v-if="!state.pending&&page!=='config'&&['review','invalid','drift','restart'].includes(state.review?.state)"><TriangleAlert/>{{state.review.state==='review'?'配置待验收':'配置需复核'}} · 已暂停版本升级<span class="spacer"/><button class="text" @click="switchTo('config')">查看配置<ChevronRight/></button></div>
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
      <h3>版本与环境<button v-if="state.installed" class="text" @click="switchTo('config')">查看配置<ChevronRight/></button></h3>
      <p v-if="state.installed&&(live?status.web:ports['@webPort'])" class="instanceURL">本机访问 <strong>{{address(live?status.web:ports['@webPort'])}}</strong></p>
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
    <article v-if="page==='home'" class="table">
     <h3>最近操作<button class="text" @click="switchTo('logs')">全部记录<ChevronRight/></button></h3>
     <table><thead><tr><th>时间</th><th>操作</th><th>结果</th><th>说明</th><th></th></tr></thead>
      <tbody><tr v-for="(line,i) of history.slice(0,3)" :key="i">
       <td class="numeric">{{line.time}}</td><td>{{line.task}}</td><td><span class="pill" :class="line.ok?'good':'bad'">{{line.ok?'成功':'失败'}}</span></td><td>{{line.note}}</td>
       <td><button class="text" @click="confirm('detail',{},line)">详情</button></td></tr></tbody>
     </table><p class="empty" v-if="!history.length">本次会话暂无操作。</p>
    </article>
    <OperationLog v-if="page==='logs'" :key="live?status.root:state.session" :api="center" :session="history" :catalog="schema.catalog" :readonly="readOnly" :blocked="blocked" @backup="linkBackup" @go="switchTo" @detail="line=>confirm('detail',{},line)"/>
    <template v-if="page==='config'">
     <div class="hint" v-if="live&&status.unknown">另有 {{status.unknown}} 项未识别配置，保留原文件内容。</div>
     <div class="hint" v-if="state.installed&&portBlock&&!dirty&&!readOnly&&!activeChange">更换端口前，{{portBlock}}</div>
     <ConfigCenter v-if="state.installed" ref="panel" :key="live?status.root:state.session" :api="center" :state="state" :schema="schema" :settings="live?status.settings:config" :sources="live?status.sources:{}" :blocked="blocked||!!activeChange" :focus-key="focusKey" :port-block="portBlock" @ports="portDialog=true" @dirty="v=>dirty=v"/>
     <article v-else class="empty">尚未安装 MRR。<button class="text" @click="switchTo('deploy')">前往首装向导<ArrowRight/></button></article>
    </template>
    <template v-if="page==='deploy'">
     <Upgrade v-if="state.installed" ref="upgrade" :key="live?status.root:scenario" :state="state" :pkg="pkg" :error="error" :read="upgrades" :blocked="live?blocked:readOnly" :reason="live?denied('deploy'):''" :allow="canDeploy(pkg)&&!activeChange" :can-resume="live?!denied('resume'):!blocked" @go="switchTo" @resume="confirm('resume')" @choose="checkZIP" @sample="sample" @submit="data=>confirm('deploy',data)"/>
     <SetupGuide v-else v-model:ports="ports" :request="checkRequest" :changed="unverified" :limited="readOnly" :pkg="pkg" :error="error" :allowed="canDeploy(pkg)" :reason="live?denied('install'):''" :choose="chooseSetup" :sample="sample" @activity="activity" @java="setJava" @record="record" @edit="openEditor('install')"/>
    </template>
   </template>
  </main>
 </section>
 <ChangePorts v-if="portDialog" :root="live?status.root:''" :current="current" :previous="previous" :running="state.running" @close="portDialog=false" @apply="changePorts"/>
 <dialog ref="tools" @close="toolsOpen=false" aria-labelledby="moreLabel" class="toolGrid">
  <div class="row"><h2 id="moreLabel">更多工具</h2><span class="spacer"/><button class="icon" aria-label="关闭" @click="tools.close()"><X/></button></div>
  <div class="toolList"><button v-for="[id,label,icon] of extras" :key="id" :data-page="id" @click="more(id)"><component :is="icon"/>{{label}}<span class="spacer"/><ChevronRight/></button></div>
 </dialog>
 <dialog ref="leaveDialog" aria-label="丢弃草稿"><h2>离开配置管理？</h2><p>本次修改尚未保存，离开后将清空草稿。</p>
  <div class="row end"><button class="btn" @click="leaveDialog.close()">继续编辑</button><button class="btn danger" @click="discard">丢弃并离开</button></div>
 </dialog>
 <dialog ref="modal"  @cancel.prevent="cancel" aria-labelledby="modal-title">
  <button class="close icon" aria-label="关闭" @click="cancel"><X/></button>
  <h2 id="modal-title">{{detail?.drain?'任务状态未知 · '+detail.drain+'/2':op==='deploy'&&pending.manual==='yes'&&!detail?'缺少可信摘要':actions[op]?.[0]||(op==='detail'?detail?.task:live?'关于本机管理':'关于本地演练')}}</h2>
  <template v-if="detail?.drain">
   <p>{{detail.drain===1?'入口已进入维护。请在批准的维护窗口，通过业务页面和 DBA 独立核查所有后台任务、外部写入和计划任务。':'将记录管理员身份、时间与本次操作。若无法确认排空，请取消并保留维护。'}}</p>
   <div class="row end"><button class="btn" @click="cancel">取消并保留维护</button><button class="btn primary" @click="run">{{detail.drain===1?'已人工核实排空':'确认并记录例外'}}</button></div>
  </template>
  <template v-else-if="op==='deploy'&&pending.manual==='yes'&&!detail">
   <p>未取得独立可信摘要。请通过获批交付记录核实来源、版本及交接人，无法确认时取消。</p>
   <div class="row end"><button class="btn" @click="cancel">取消</button><button class="btn primary" @click="run">已人工核验</button></div>
  </template>
  <template v-else-if="actions[op]">
   <p>{{actions[op][1]}}</p>
   <p v-if="op==='install'">本机访问 {{address(ports['@webPort'])}} · 业务 {{ports['@appPort']}} · 管理 {{ports['@managementPort']}}</p>
   <p v-if="op==='install'||op==='deploy'">目标版本 v{{pkg?.version}} · C:\MRR</p>
   <p v-if="op==='deploy'">升级后入口保持维护，验收后手动恢复访问。失败不自动回滚。</p>
   <div class="row end"><button class="btn" @click="cancel">取消</button><button class="btn" :class="op==='stop'?'danger':'primary'" @click="run">{{actions[op][2]}}</button></div>
  </template>
  <template v-else-if="op==='detail'"><p>{{detail.time}} · {{detail.ok?'成功':'失败'}}</p><p>{{detail.note}}</p></template>
  <template v-else-if="live"><p>仅控制本机 MRR 后端和网关，不启停 PostgreSQL。载入目录后检查状态，管理员操作将再次确认。</p><p>在安装与部署中选择完整离线包。操作前核对摘要、任务排空、独占与可恢复备份。请勿同时执行脚本。配置保存后需安排重启。</p></template>
  <template v-else><p>选「值守启用」配置巡检，选「影像调阅异常」体验告警处置，在「后台值守」模拟关窗和登录补看。选「配置管理」试用表格和弹窗，选「配置验收」逐项核查效果，选「运维交接」预览脱敏摘要。选「单项恢复」试着只启动后端，选「任务未知」练习停机例外，选「数据库备份」练习还原。选「全新服务器」模拟安装，在「配置恢复」比较备份。选「升级核对」或「升级失败」后核对摘要和三项条件，再模拟部署。切换场景会清空本次演练数据。</p><p>仅真实校验所选本地 ZIP 和手动另存 TXT。不接触 Windows 服务、数据库或现场配置。请使用虚构数据。</p></template>
 </dialog>
 <div v-if="busy" class="overlay" role="status"><div><RefreshCw/><section class="busyStep"><strong>{{live&&stage?stage:busy}}…</strong>
    <progress v-if="stepNumber" :value="stepNumber" max="7" aria-label="升级进度"></progress>
    <small v-if="live&&progress&&stage!==progress">{{progress}}</small></section></div></div>
 <div class="toast" v-else-if="!live&&notice" role="status"><CheckCircle2/>{{notice}}</div>
</div>
<div v-else class="empty">{{bootError||'正在加载部署管理中心…'}}</div>
</template>
