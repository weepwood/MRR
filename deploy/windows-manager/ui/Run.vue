<script setup>
import {computed,ref,watch,onBeforeUnmount} from 'vue'
import {ArrowUpRight,CheckCircle2,CircleAlert,RefreshCw,RotateCw,ChevronRight,Play,History,Settings2,Monitor,Server,DatabaseBackup,Images} from 'lucide-vue-next'
import {address} from './installPorts'
const live=!!__LIVE__
const props=defineProps(['state','status','stamp','ports','duty','blocked','limited','changed','progress','history','denied'])
const emit=defineEmits(['go','confirm','refresh','tools','info','ports'])
const data=ref(null),warning=ref(''),loading=ref(false)
let seq=0
async function load(){
 const id=++seq
 data.value=null;warning.value='';loading.value=false
 if(!props.state.installed||props.changed||props.limited)return
 loading.value=true
 try{
  const d=await props.duty.read(props.status?.root||'')
  if(id===seq)data.value=d
 }catch{if(id===seq)warning.value='上次巡检结果无法读取'}
 finally{if(id===seq)loading.value=false}
}
watch(()=>[props.stamp,props.changed,props.limited,props.state.installed,props.state.session,props.status?.root],load,{immediate:true})
onBeforeUnmount(()=>{seq++})
const web=computed(()=>live?props.status.web:props.ports['@webPort'])
const app=computed(()=>live?props.status.business:props.ports['@appPort'])
const ready=computed(()=>props.state.running&&!props.state.fault&&!props.changed&&(!live||props.status.health==='UP'&&props.status.identity==='一致'&&props.status.entry===(props.state.paused?'维护响应 503':'首页及探针可达')&&!props.status.issues?.length))
const issue=computed(()=>data.value?.alarms?.find(x=>!x.closed))
const stale=computed(()=>data.value?.stale)
const problem=computed(()=>{
 const s=props.state
 if(props.changed)return ['状态待核实','请先刷新或载入正确的安装目录。']
 if(!s.installed)return ['尚未安装 MRR','准备好完整业务离线包后，先检查端口再安装。','deploy','开始安装']
 if(!s.running&&!s.fault&&(!live||props.status.stopped))return ['服务已停止','两项服务均已停止。启动前请确认维护安排。']
 if(!ready.value)return ['服务状态需要核实','先检查服务、健康和运行版本。','incident','查看故障恢复']
 if(s.paused)return ['维护中，暂未开放访问','请核对下方网址、服务状态和版本。恢复后从院内电脑验证登录与调阅。']
 if(stale.value)return ['巡检结果已过期','上次检查结果不能代表当前状态。请检查关窗巡检任务。','watch','检查后台值守']
 if(warning.value)return [warning.value,'请检查本机值守和管理员权限。','watch','查看后台值守']
 if(issue.value)return [issue.value.name+' · '+issue.value.evidence,issue.value.verified?'复查通过，请确认业务效果。':issue.value.code.startsWith('ba0')?'先核对节点地址和影像服务，无需重启全部服务。':'请先查看异常原因并复查。','alerts','查看异常']
 if(s.pending||s.review?.state&&s.review.state!=='accepted')return [s.pending?'配置待重启':'配置待验收','请先完成配置重启或验收。','config','查看配置']
 return null
})
const imageState=computed(()=>{
 if(stale.value)return '结果过期'
 const items=data.value?.probes?.filter(p=>/^ba0/.test(p.id))||[]
 if(!items.length)return props.limited?'需管理员核实':'未检查'
 if(items.some(p=>p.state==='异常'))return '连接异常'
 if(items.every(p=>p.state==='通过'))return '连接检查通过'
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
 <div class="heading"><h1>运行</h1><span>上次检查 {{stamp}}</span><button class="btn" @click="emit('refresh')" :disabled="loading"><RefreshCw/>刷新</button></div>
 <article>
  <div class="lead">
   <div class="row"><CircleAlert v-if="problem" class="amber"/><CheckCircle2 v-else class="green"/><h2>{{problem?.[0]||'服务运行正常'}}</h2></div>
   <p>{{problem?.[1]||'网页入口可访问，后台健康，运行版本与部署记录一致。'}}</p>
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
   <div class="line"><b><Monitor/>网页入口</b><code>{{url}}</code><strong :class="{green:ready&&!state.paused}">{{changed?'待刷新':!ready?'未确认可用':state.paused?'维护中':'可访问'}}</strong></div>
   <div class="line"><b><Server/>业务服务</b><span>{{state.version?'v'+state.version:'版本待核实'}} · {{app||'端口待核实'}}</span><strong :class="{green:ready}">{{ready?'运行中':changed?'待刷新':live?status.backend:state.fault?'需检查':'已停止'}}</strong></div>
   <button class="line" @click="emit('go','scan')"><b><Images/>影像节点</b><span>{{data?.last||'暂无巡检记录'}}</span><strong>{{imageState}}<ChevronRight/></strong></button>
   <button class="line" @click="emit('go','archives')"><b><DatabaseBackup/>最近备份</b><span>{{data?.proof?.generated||'暂无本机备份证据'}}</span><strong>{{stale?'记录过期':data?.proof?.generated?'查看校验记录':'查看备份'}}<ChevronRight/></strong></button>
  </template>
 </article>
 <article class="more">
  <button @click="emit('go','logs')"><History/>最近操作<span class="spacer"/><small>{{history[0]?.task}}</small><ChevronRight/></button>
  <button @click="emit('tools')"><Settings2/>更多操作<span class="spacer"/><small>巡检、值守、维护与诊断</small><ChevronRight/></button>
 </article>
</section>
</template>
<style scoped>
.soloRun article{margin-bottom:16px}.lead{padding:24px 26px}.lead .row>svg{width:26px;height:26px}.lead h2{font-size:21px}.lead p{color:var(--muted);margin:8px 0 18px 36px}.buttons{margin-left:36px;flex-wrap:wrap}.buttons .text{margin-left:5px}.line,.more button{border-radius:0;border-top:1px solid var(--line);width:100%;padding:16px 26px;display:flex;align-items:center;gap:12px}.more button:first-child{border:0}.line{display:grid;grid-template-columns:1fr 1.15fr 1fr;text-align:left}.line strong,.line b{display:flex;align-items:center;gap:8px;font-weight:550}.line strong{justify-content:end}.line svg,.more svg,.more small,.line span,.line code{color:var(--muted)}.line code{font-size:13px}.line strong svg{width:15px}.line strong.green,.green{color:#0b7859}.amber{color:#a5570a}.more button:hover,button.line:hover{background:#f7faff}.more small{font-size:13px;font-weight:400}
@media(max-width:980px){.line,.more button{padding:14px 18px}.line{grid-template-columns:1fr 1.4fr 1fr}}
</style>
