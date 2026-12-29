<script setup>
import {computed,ref,watch,onBeforeUnmount} from 'vue'
import {ArrowUpRight,CheckCircle2,CircleAlert,RefreshCw,RotateCw,ChevronRight,Play,History,Settings2,Monitor,Server,DatabaseBackup,Images,Database,ClipboardCheck,ClipboardList,ChevronDown} from 'lucide-vue-next'
import {address} from './installPorts'
import {dailyMode} from './plans'
import {runTasks} from './runTasks'
const live=!!__LIVE__
const props=defineProps(['local','scenario','plans','installedNow','exam','state','status','stamp','ports','duty','blocked','limited','changed','progress','history','denied'])
const emit=defineEmits(['go','confirm','refresh','detail','info','ports'])
const data=ref(null),warning=ref(''),loading=ref(false)
const showAll=ref(false),daily=ref(null)
const physical=ref(null)
let lastPlan=0
let seq=0
async function load(){
 const id=++seq
 if(!props.state.installed||props.changed||props.limited)data.value=null
 warning.value='';loading.value=false
 if(!props.state.installed||props.changed||props.limited)return
 loading.value=true
 try{
  if(Date.now()-lastPlan>55000){
   lastPlan=Date.now()
   const schedule=await props.plans.read(dailyMode,props.status?.root||'').catch(()=>({warning:'定时备份状态未核实'}))
   if(id!==seq)return
   daily.value=schedule
  }
  const active=await props.local.read().catch(()=>null)
  if(id!==seq)return
  physical.value=active
  const d=await props.duty.read(props.status?.root||'')
  if(id===seq)data.value=d
 }catch{if(id===seq){data.value=null;warning.value='上次巡检结果无法读取'}}
 finally{if(id===seq)loading.value=false}
}
watch(()=>JSON.stringify([props.changed,props.limited,props.state.installed,props.state.session,props.status?.root]),()=>{data.value=null;daily.value=null;lastPlan=0;showAll.value=false})
watch(()=>[props.stamp,props.changed,props.limited,props.state.installed,props.state.session,props.status?.root],load,{immediate:true})
onBeforeUnmount(()=>{seq++})
const web=computed(()=>live?props.status.web:props.ports['@webPort'])
const app=computed(()=>live?props.status.business:props.ports['@appPort'])
const ready=computed(()=>props.state.running&&!props.state.fault&&!props.changed&&(!live||props.status.health==='UP'&&props.status.identity==='一致'&&props.status.entry===(props.state.paused?'维护响应 503':'首页及探针可达')&&!props.status.issues?.length))
const tasks=computed(()=>runTasks(props,data.value,warning.value,daily.value))
const issue=computed(()=>data.value?.alarms?.find(x=>!x.closed&&x.priority==='紧急')||data.value?.alarms?.find(x=>!x.closed))
const resourceFailed=computed(()=>props.exam?.level==='fail')
const probe=id=>data.value?.probes?.find(p=>p.id===id)
const sample=computed(()=>data.value?.last||'暂无巡检记录')
const unavailable=computed(()=>props.changed?'待刷新':props.limited?'需管理员核实':warning.value?'读取失败':stale.value?'结果过期':!data.value?.last?'未检查':'')
const db=computed(()=>unavailable.value||probe('db')?.state||'未检查')
const backup=computed(()=>props.changed?'待刷新':props.limited?'需管理员核实':warning.value?'读取失败':stale.value?'记录过期':!data.value?.proof?.generated?'核对备份':probe('backup')?.state==='异常'?'时效异常':probe('backup')?.state==='通过'?'时效通过':'查看校验记录')
const webText=computed(()=>props.changed?'待刷新':!ready.value?'未确认可用':props.state.paused?'维护中':resourceFailed.value?'启动脚本异常':props.exam?.level==='warn'?'体检待核实':props.exam?.level==='ok'?'启动脚本可达':'本机入口可达')
const stale=computed(()=>data.value?.stale||data.value?.sampleOld)
const problem=computed(()=>{
 const s=props.state
 if(props.changed)return ['状态待核实','请先刷新或载入正确的安装目录。']
 if(!live&&props.scenario==='stop')return ['数据库服务已停止','请先核实服务和磁盘，避免反复启动。','health','检查数据库']
 if(!live&&['gap','damage','auth','space','dump'].includes(props.scenario))return ['数据库或备份需核实','请检查连接、备份和磁盘。','health','检查数据库']
 if(!s.installed)return ['尚未安装 MRR','选择完整业务离线包后，按提示检查服务器并填写配置。','deploy','开始安装']
 if(!s.running&&!s.fault&&(!live||props.status.stopped))return ['服务已停止','两项服务均已停止。启动前请确认维护安排。']
 if(!ready.value)return ['服务状态需要核实','先检查服务、健康和运行版本。','incident','查看故障恢复']
 if(s.paused)return ['维护中，暂未开放访问','请核对下方网址、服务状态和版本。恢复后从院内电脑验证登录与调阅。']
 if(resourceFailed.value)return ['网页可能白屏','后台仍在运行，但首页的启动脚本加载失败。先核对最近部署记录。','logs','查看部署记录']
 if(props.exam?.level==='warn'||props.exam?.failed)return ['本机体检有待核实项','先核实上次检查发现的问题。','diagnostics','重新体检']
 if(data.value?.stale)return ['巡检结果已过期','上次检查结果不能代表当前状态。请检查关窗巡检任务。','watch','检查后台值守']
 if(warning.value)return [warning.value,'请检查本机值守和管理员权限。','watch','查看后台值守']
 if(issue.value)return [issue.value.name+' · '+issue.value.evidence,issue.value.verified?'复查通过，请确认业务效果。':issue.value.code.startsWith('ba0')?'先核对节点地址和影像服务，无需重启全部服务。':'请先查看异常原因并复查。','alerts','查看异常']
 if(physical.value?.enabled&&(physical.value.problem||physical.value.warning))return ['本机备份需要检查',physical.value.problem||physical.value.warning,'localVault','检查备份']
 if(s.pending||s.review?.state&&s.review.state!=='accepted')return [s.pending?'配置待重启':'配置待验收','请先完成配置重启或验收。','config','查看配置']
 return null
})
const imageState=computed(()=>{
 if(unavailable.value)return unavailable.value
 const items=data.value?.probes?.filter(p=>/^ba0/.test(p.id))||[]
 if(!items.length)return props.limited?'需管理员核实':'未检查'
 if(items.some(p=>p.state==='异常'))return '连接异常'
 if(items.every(p=>p.state==='未授权'))return '未授权'
 if(items.length===3&&items.every(p=>p.state==='通过'))return '连接检查通过'
 return '未全部核实'
})
const url=computed(()=>web.value?address(web.value):'未核实')
const physicalLine=computed(()=>!props.changed&&!props.limited&&physical.value?.enabled?physical.value:null)
const copyTime=computed(()=>physicalLine.value?.copies?.[0]?.time||'尚无已核实的全量')
const logState=computed(()=>physicalLine.value?.warning||physicalLine.value?.problem?'需要检查':!physicalLine.value?.stream?'日志未核实':physicalLine.value?.covered?'日志接收中':'连续性待核实')
const lines=computed(()=>[
 ['home',Server,'MRR 服务',(props.state.version?'v'+props.state.version:'版本待核实')+'　·　网关与后端',ready.value?'运行中':props.changed?'待刷新':live?props.status.backend:props.state.fault?'需检查':'已停止',!ready.value],
 ['client',Monitor,'访问入口',props.changed?'—':url.value,webText.value,!ready.value||props.state.paused||resourceFailed.value],
 ['health',Database,'数据库','PostgreSQL 16',!live&&props.scenario==='stop'?'已停止':db.value==='通过'?'主库与业务表通过':db.value,db.value!=='通过'||props.scenario==='stop'],
 ['scan',Images,'影像调阅','3 个影像节点',imageState.value,imageState.value!=='连接检查通过'],
 ['protect',DatabaseBackup,physicalLine.value?'本机备份':'最近备份',physicalLine.value?copyTime.value:data.value?.proof?.generated||'暂无本机备份证据',physicalLine.value?logState.value:backup.value,physicalLine.value?logState.value!=='日志接收中':backup.value!=='时效通过']
])
function open(){
 if(!ready.value||props.state.paused||!web.value)return
 if(live)window.runtime.BrowserOpenURL(url.value)
 else emit('info','演练地址 '+url.value+'，未打开实际网站。')
}
</script>
<template>
<section class="landing soloRun">
 <div class="heading"><h1>{{state.installed?'运行概览':'安装引导'}}</h1><span>上次检查 {{stamp}}</span>
  <button class="btn" @click="emit('refresh')" :disabled="loading"><RefreshCw/>刷新</button></div>
 <article>
  <div class="summaryBox" :class="problem?'warning':'fine'">
   <b><CircleAlert v-if="problem"/><CheckCircle2 v-else/></b>
   <div><h2>{{problem?.[0]||'服务运行正常'}}</h2>
    <p>{{problem?.[1]||(exam?.level==='ok'?'网页启动脚本检查通过，仍需从院内电脑验收。':installedNow?'请完成一键体检和业务验收。':'本机入口可达，后端健康，版本一致。')}}</p>
   </div>
   <button v-if="problem?.[2]" class="btn primary" @click="emit('go',problem[2])">{{problem[3]}}<ChevronRight/></button>
   <button v-if="ready&&state.paused" class="btn primary" :disabled="live?!!denied('resume'):blocked" @click="emit('confirm','resume')"><Play/>恢复访问</button>
   <button v-if="!state.running&&state.installed&&!changed&&!state.fault&&(!live||status.stopped)" class="btn primary" :disabled="live?!!denied('start'):blocked" @click="emit('confirm','start')">启动 MRR</button>
   <button v-if="!problem" class="btn" @click="emit('go','home')">服务控制</button>
   <button v-if="state.installed&&(!problem||problem[2]!=='diagnostics')" class="btn" :class="{primary:!problem}" @click="emit('go','diagnostics')" :disabled="changed||loading">一键体检</button>
  </div>
  <template v-if="state.installed">
   <button class="routeRow healthItem" v-for="[id,icon,label,desc,value,attention] in lines" :key="id" :data-to="id" @click="emit('go',id)">
    <component :is="icon"/><b>{{label}}</b><span>{{desc}}</span><strong :class="{attention}">{{value}}</strong><ChevronRight/></button>
   <div class="stamp">上次巡检 · {{sample}}<span class="spacer"/>{{stale?'结果已过期':data?.enabled?'关窗值守已启用':data?'关窗值守未启用':''}}
    <button v-if="ready&&!state.paused" class="text" @click="open">打开系统<ArrowUpRight/></button>
   </div>
  </template>
 </article>
 <article v-if="tasks.length" class="todo">
  <h3><ClipboardList/>待处理 · {{tasks.length}} 项<button class="text" v-if="tasks.length>2" @click="showAll=!showAll" :aria-expanded="showAll">{{showAll?'收起':'展开全部'}}<ChevronDown/></button></h3>
  <button class="task" v-for="item of tasks.slice(0,showAll?tasks.length:2)" :key="item.name" @click="emit('go',item.page)">{{item.name}}<span class="spacer"/><span>{{item.action}}<ChevronRight/></span></button>
 </article>
 <article class="recent">
  <h3>最近操作<button class="text" @click="emit('go','logs')">全部记录<ChevronRight/></button></h3>
  <button class="logLine" v-for="(item,i) in history.slice(0,2)" :key="i" @click="emit('detail',item)"><time>{{item.time}}</time><b>{{item.task}}</b><span>{{item.note}}</span><ChevronRight/></button>
  <p v-if="!history.length">本次会话暂无操作。可在全部记录中查阅历史。</p>
 </article>
</section>
</template>
<style scoped>
.stamp,.task,.task span{display:flex;align-items:center}
.stamp{color:var(--muted);font-size:12px;padding:9px 22px;background:#f7f9fd;border-top:1px solid var(--line);gap:12px}
.task{width:100%;border-radius:0;text-align:left;padding:12px 22px;white-space:normal;gap:10px}
.task+.task{border-top:1px solid var(--line)}
.task:hover{background:#f7faff}
.task span:last-child{white-space:nowrap;color:var(--blue);font-size:13px;gap:5px}
.task svg{width:15px}
.todo h3 svg{color:#a5570a}
@media(max-height:700px){.landing .healthItem{min-height:42px;padding-block:6px}.stamp{padding:6px 16px}}
</style>
