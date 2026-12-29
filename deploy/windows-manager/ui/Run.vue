<script setup>
import {computed,ref,watch,onBeforeUnmount} from 'vue'
import {ArrowUpRight,CheckCircle2,CircleAlert,RefreshCw,RotateCw,ChevronRight,Play,History,Settings2,Monitor,Server,DatabaseBackup,Images,Database,ClipboardCheck,ClipboardList,ChevronDown} from 'lucide-vue-next'
import {address} from './installPorts'
import {dailyMode} from './plans'
import {runTasks} from './runTasks'
const live=!!__LIVE__
const props=defineProps(['plans','installedNow','exam','state','status','stamp','ports','duty','blocked','limited','changed','progress','history','denied'])
const emit=defineEmits(['go','confirm','refresh','tools','info','ports'])
const data=ref(null),warning=ref(''),loading=ref(false)
const showAll=ref(false),daily=ref(null)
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
 if(!s.installed)return ['尚未安装 MRR','选择完整业务离线包后，按提示检查服务器并填写配置。','deploy','开始安装']
 if(!s.running&&!s.fault&&(!live||props.status.stopped))return ['服务已停止','两项服务均已停止。启动前请确认维护安排。']
 if(!ready.value)return ['服务状态需要核实','先检查服务、健康和运行版本。','incident','查看故障恢复']
 if(s.paused)return ['维护中，暂未开放访问','请核对下方网址、服务状态和版本。恢复后从院内电脑验证登录与调阅。']
 if(resourceFailed.value)return ['网页可能白屏','后台仍在运行，但首页的启动脚本加载失败。先核对最近部署记录。','logs','查看部署记录']
 if(props.exam?.level==='warn'||props.exam?.failed)return ['本机体检有待核实项','先核实上次检查发现的问题。','diagnostics','重新体检']
 if(data.value?.stale)return ['巡检结果已过期','上次检查结果不能代表当前状态。请检查关窗巡检任务。','watch','检查后台值守']
 if(warning.value)return [warning.value,'请检查本机值守和管理员权限。','watch','查看后台值守']
 if(issue.value)return [issue.value.name+' · '+issue.value.evidence,issue.value.verified?'复查通过，请确认业务效果。':issue.value.code.startsWith('ba0')?'先核对节点地址和影像服务，无需重启全部服务。':'请先查看异常原因并复查。','alerts','查看异常']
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
function open(){
 if(!ready.value||props.state.paused||!web.value)return
 if(live)window.runtime.BrowserOpenURL(url.value)
 else emit('info','演练地址 '+url.value+'，未打开实际网站。')
}
</script>
<template>
<section class="soloRun">
 <div class="heading"><h1>运行</h1><span>本机检查 {{stamp}}</span><button class="btn" @click="emit('refresh')" :disabled="loading"><RefreshCw/>刷新</button>
  <button v-if="state.installed" class="btn" :class="{primary:installedNow&&!exam}" :disabled="changed||loading" @click="emit('go','diagnostics')"><ClipboardCheck/>一键体检</button></div>
 <article>
  <div class="lead">
   <div class="row"><CircleAlert v-if="problem" class="amber"/><CheckCircle2 v-else class="green"/><h2>{{problem?.[0]||'服务运行正常'}}</h2></div>
   <p>{{problem?.[1]||(exam?.level==='ok'?'本机网页启动脚本检查通过 · '+exam.time+'。仍需从院内电脑验收。':installedNow?'安装完成，请点「一键体检」检查网页并按清单验收。':'本机入口可达，后台健康，版本一致。点「一键体检」检查网页启动脚本。')}}</p>
   <div class="row buttons">
    <button v-if="problem?.[2]" class="btn primary" @click="emit('go',problem[2])">{{problem[3]}}<ChevronRight/></button>
    <button v-else-if="ready&&!state.paused" class="btn primary" @click="open"><ArrowUpRight/>打开系统</button>
    <button v-if="!problem&&ready" class="btn" :disabled="live?!!denied('restart'):blocked" @click="emit('confirm','restart')"><RotateCw/>重启 MRR</button>
    <button v-if="ready&&state.paused" class="btn primary" :disabled="live?!!denied('resume'):blocked" @click="emit('confirm','resume')"><Play/>恢复访问</button>
    <button v-if="!state.running&&state.installed&&!changed&&!state.fault&&(!live||status.stopped)" class="btn primary" :disabled="live?!!denied('start'):blocked" @click="emit('confirm','start')"><Play/>启动 MRR</button>
    <button v-if="state.installed" class="text" @click="emit('go','home')">服务控制<ChevronRight/></button>
   </div>
  </div>
  <template v-if="state.installed">
   <div class="line"><b><Monitor/>本机入口</b><code>{{changed?'—':url}}</code><strong :class="{green:ready&&!state.paused&&!problem,red:resourceFailed}">{{webText}}</strong></div>
   <div class="line"><b><Server/>业务服务</b><span>{{state.version?'v'+state.version:'版本待核实'}} · {{app||'端口待核实'}}</span><strong :class="{green:ready}">{{ready?'运行中':changed?'待刷新':live?status.backend:state.fault?'需检查':'已停止'}}</strong></div>
   <div class="stamp">上次巡检 · {{sample}}<span class="spacer"/>{{stale?'结果已过期':data?.enabled?'关窗值守已启用':data?'关窗值守未启用':''}}</div>
   <button class="line" @click="emit('go','scan')"><b><Database/>数据库</b><span>PostgreSQL 16</span><strong :class="{green:db==='通过',red:db==='异常'}">{{db==='通过'?'主库与业务表通过':db}}<ChevronRight/></strong></button>
   <button class="line" @click="emit('go','scan')"><b><Images/>影像节点</b><span>3 个调阅节点</span><strong :class="{green:imageState==='连接检查通过',red:imageState==='连接异常'}">{{imageState}}<ChevronRight/></strong></button>
   <button class="line" @click="emit('go','archives')"><b><DatabaseBackup/>最近备份</b><span>{{data?.proof?.generated||'暂无本机备份证据'}}</span><strong :class="{green:backup==='时效通过',red:backup==='时效异常'}">{{backup}}<ChevronRight/></strong></button>
  </template>
 </article>
 <article v-if="tasks.length" class="todo">
  <h3><ClipboardList/>待处理 · {{tasks.length}} 项<button class="text" v-if="tasks.length>2" @click="showAll=!showAll" :aria-expanded="showAll">{{showAll?'收起':'展开全部'}}<ChevronDown/></button></h3>
  <button class="task" v-for="item of tasks.slice(0,showAll?tasks.length:2)" :key="item.name" @click="emit('go',item.page)">{{item.name}}<span class="spacer"/><span>{{item.action}}<ChevronRight/></span></button>
 </article>
 <article class="more">
  <button @click="emit('go','logs')"><History/>最近操作<span class="spacer"/><small>{{history[0]?.task}}</small><ChevronRight/></button>
  <button @click="emit('tools')"><Settings2/>更多操作<span class="spacer"/><small>巡检、值守、维护与诊断</small><ChevronRight/></button>
 </article>
</section>
</template>
<style scoped>
.stamp,.task,.task span{display:flex;align-items:center}
.stamp{color:var(--muted);font-size:12px;padding:8px 26px;background:#f7f9fd;border-top:1px solid var(--line)}
.task{width:100%;border-radius:0;text-align:left;padding:12px 22px;white-space:normal;gap:10px}
.task+.task{border-top:1px solid var(--line)}
.task:hover{background:#f7faff}
.task span:last-child{white-space:nowrap;color:var(--blue);font-size:13px;gap:5px}
.task svg{width:15px}
.todo h3 svg{color:#a5570a}
.line .red{color:#b23744}

.soloRun article{margin-bottom:16px}.lead{padding:20px 26px}.lead .row>svg{width:26px;height:26px}.lead h2{font-size:21px}.lead p{color:var(--muted);margin:8px 0 18px 36px}.buttons{margin-left:36px;flex-wrap:wrap}.buttons .text{margin-left:5px}.line,.more button{border-radius:0;border-top:1px solid var(--line);width:100%;padding:13px 26px;display:flex;align-items:center;gap:12px}.more button:first-child{border:0}.line{display:grid;grid-template-columns:1fr 1.15fr 1fr;text-align:left}.line strong,.line b{display:flex;align-items:center;gap:8px;font-weight:550}.line strong{justify-content:end}.line svg,.more svg,.more small,.line span,.line code{color:var(--muted)}.line code{font-size:13px}.line strong svg{width:15px}.line strong.green,.green{color:#0b7859}.amber{color:#a5570a}.more button:hover,button.line:hover{background:#f7faff}.more small{font-size:13px;font-weight:400}
@media(max-width:980px){.line,.more button{padding:14px 18px}.line{grid-template-columns:1fr 1.4fr 1fr}}
</style>
