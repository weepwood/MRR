<script setup>
import {ref,computed,watch,provide,onMounted,onBeforeUnmount,nextTick} from 'vue'
import {RefreshCw,ShieldCheck,FileText,SlidersHorizontal,TriangleAlert,ArrowRight} from 'lucide-vue-next'
import Summary from './Summary.vue'
import Lists from './Lists.vue'
import Watch from './Watch.vue'
import Popups from './Popups.vue'
import './duty.css'
const props=defineProps({api:Object,state:Object,root:String,title:String,page:String,scenario:String,limited:Boolean,changed:Boolean})
const emit=defineEmits(['activity','go','count'])
const live=!!__LIVE__
const data=ref(),message=ref(''),loading=ref(false),error=ref(''),mode=ref(''),target=ref(''),filter=ref('全部'),volume=ref('')
let timer,active=true
const unavailable=computed(()=>!props.state.installed||live&&(props.changed||!props.root||props.limited))
const locked=computed(()=>unavailable.value||props.limited||loading.value||!!error.value)
const open=computed(()=>data.value?.alarms?.filter(x=>!x.closed)||[])
const problem=computed(()=>open.value.find(a=>a.priority==='紧急'&&!a.verified&&a.id!==data.value?.silenced)||open.value.find(a=>!a.verified&&a.id!==data.value?.silenced)||open.value[0])
const stateOf=a=>a.closed?'已恢复':a.verified?'待验收':a.owner?'已认领':'待认领'
const tone=a=>a.closed?'ok':a.verified||a.owner?'blue':a.priority==='紧急'?'bad':'warn'
const ruleText=(d)=>d.limits?'剩余低于 15% · 备份超过 '+(d.weekly?'7 天 2 小时':'24 小时')+' · 演练超过 30 天':'未启用容量与时效判断'
function show(name,id=''){target.value=id;mode.value=name;message.value=''}
function go(id,key=''){mode.value='';emit('go',id,key)}
async function read(silent=false){
 if(unavailable.value||loading.value||mode.value)return
 loading.value=true
 try{
  const x=await props.api.read(props.root)
  if(!active)return
  data.value=x;error.value=''
  if(!silent)message.value=''
 }catch(e){error.value=typeof e==='string'?e:'值守状态读取失败，请核对管理员权限和安装实例。'}
 finally{loading.value=false}
}
async function execute(op,id='',rules=data.value.rules){
 if(locked.value)return false
 loading.value=true;message.value=''
 if(!mode.value)emit('activity',op==='scan'?'正在复查业务依赖和容量':'正在办理值守操作')
 try{
  const x=await props.api.act(props.root,op,id,{...rules})
  if(!active)return false
  data.value=x
  message.value=({enable:'已启用。请等待首次心跳，再完成提醒测试。',rules:'授权与规则已更新，请重新巡检。',scan:'本轮复查完成。手动复查不会刷新后台心跳。',test:'已登记测试，请等待提醒任务运行。确认收到后刷新查看结果。',disable:'已停用关窗值守，保留本机记录。',resolve:'已记录人工验收。',mute:'已暂停该节点重复提醒，其他告警不受影响。'})[op]||''
  return true
 }catch(e){message.value=typeof e==='string'?e:'操作未完成，请刷新并核查现场状态。';return false}
 finally{loading.value=false;emit('activity','')}
}
provide('duty',{data,open,problem,locked,loading,message,mode,target,filter,volume,stateOf,tone,ruleText,show,go,execute,props})
watch([open,error],([items,err])=>emit('count',err?0:items.length))
watch(()=>props.page,()=>{filter.value='全部';message.value='';read()})
watch(unavailable,v=>{if(v){data.value=null;mode.value=''}else read()})
onMounted(()=>{read();timer=setInterval(()=>{if(!document.hidden)read(true)},15000)})
onBeforeUnmount(()=>{active=false;emit("count",0);clearInterval(timer)})
</script>
<template>
 <section class="duty">
  <div class="heading">
   <h1>{{title}}</h1>
   <button v-if="page==='duty'&&state.installed" class="link versionJump" @click="go('home')">{{state.version?'v'+state.version:'版本待核实'}} · 服务控制<ArrowRight/></button>
   <span v-if="data" class="muted">{{data.stale?'采集过期':data.last?'最近巡检 '+data.last.slice(-8):'尚未巡检'}}</span><span class="grow"/>
   <template v-if="data&&!error">
    <button v-if="['duty','shift'].includes(page)" class="btn" :disabled="locked" @click="show('report')"><FileText/>交接预览</button>
    <button v-if="['scan','storage'].includes(page)" class="btn" :disabled="locked" @click="show('rules')"><SlidersHorizontal/>授权与规则</button>
    <button class="btn primary" v-if="['duty','scan','storage'].includes(page)" :disabled="locked" @click="execute('scan')"><RefreshCw/>立即巡检</button>
    <button class="btn primary" v-if="page==='watch'" :disabled="locked" @click="show(data.enabled?(live?'test':'exercise'):'enable')"><ShieldCheck/>{{!data.enabled?'启用后台值守':live?'测试本机提醒':'关窗演练'}}</button>
    <button class="btn primary" v-if="page==='alerts'" @click="go('watch')"><ShieldCheck/>后台值守</button>
   </template>
   <button v-if="!unavailable&&page!=='duty'" class="icon" :disabled="loading" aria-label="刷新值守记录" @click="read()"><RefreshCw/></button>
  </div>
  <article class="empty" v-if="unavailable">{{!state.installed?'请先完成安装，再配置本机值守。':changed?'请先载入变更后的安装目录。':'请以本机管理员身份打开并核实安装目录。'}}<button class="link" @click="go(state.installed?'home':'deploy')">{{state.installed?'服务控制':'安装与部署'}}<ArrowRight/></button></article>
  <div class="banner" v-else-if="error" role="alert">{{error}}<span class="grow"/><button class="link" @click="read()">重新读取</button></div>
  <template v-else-if="data">
   <div v-if="message&&!mode" class="banner info" role="status">{{message}}<span class="grow"/><button class="link" @click="message=''">关闭</button></div>
   <div class="banner" v-if="data.stale"><TriangleAlert/>超过两个周期没有新心跳。下方为历史证据，请先核对后台任务。<button class="link" @click="go('watch')">值守状态</button></div>
   <div class="banner" v-else-if="!data.enabled&&page!=='watch'">后台值守尚未启用，关窗后不会巡检。<button class="link" @click="go('watch')">前往设置</button></div>
   <div class="banner" v-else-if="data.signal?.includes('过期')">{{data.signal}}</div>
   <Summary v-if="page==='duty'||page==='storage'"/>
   <Watch v-else-if="page==='watch'"/>
   <Lists v-else/>
   <Popups/>
   <div v-if="!live" class="demoNote">本地演练 · 服务、系统任务和提醒均为模拟。切换场景会重置记录。</div>
  </template>
  <div class="empty" v-else>正在读取本机记录…</div>
 </section>
</template>
