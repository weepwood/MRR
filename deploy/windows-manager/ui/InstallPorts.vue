<script setup>
import {ref,computed,watch,onBeforeUnmount,nextTick} from 'vue'
import {RefreshCw,CheckCircle2,TriangleAlert,Network,ChevronDown} from 'lucide-vue-next'
import {defaults,definition,previewPorts,address} from './installPorts'
const props=defineProps({modelValue:Object,current:Object,root:String,scenario:String,disabled:Boolean,compact:Boolean})
const emit=defineEmits(['update:modelValue'])
const live=!!__LIVE__
const result=ref([]),pending=ref(false),error=ref(''),expand=ref(false)
const values=computed(()=>definition.map(x=>props.modelValue[x.key]))
const issue=computed(()=>values.value.map((v,i)=>{
 if(!/^[1-9][0-9]{0,4}$/.test(v)||Number(v)>65535)return '请填 1 至 65535 的整数'
 return values.value.indexOf(v)!==i?'与'+definition[values.value.indexOf(v)].title+'重复':''
}))
const success=computed(()=>result.value.length===3&&result.value.every(x=>['可用','保持不变'].includes(x.state))&&!error.value)
const visible=computed(()=>!props.compact||expand.value||!!error.value||issue.value.some(Boolean)||result.value.length&&!success.value)
const main=ref()
let timer,seq=0
async function verify(){
 clearTimeout(timer)
 const id=++seq
 pending.value=false;result.value=[];error.value=''
 if(props.disabled||issue.value.some(Boolean))return false
 pending.value=true
 try{
  const snapshot={...props.modelValue}
  const checks=live?(props.current?await window.go.main.Live.CheckPortChange(props.root,{...props.current},snapshot):await window.go.main.Live.CheckInstallPorts(props.root,snapshot)):previewPorts(snapshot,props.scenario)
  if(!live&&props.current)for(const [i,{key}] of definition.entries()){
   if(snapshot[key]===props.current[key])checks[i]={port:snapshot[key],state:'保持不变'}
  }
  if(id!==seq)return false
  if(checks.length!==3||checks.some((c,i)=>c.port!==values.value[i]))throw Error()
  result.value=checks
  return success.value
 }catch(e){if(id===seq)error.value=typeof e==='string'?e:'未能检查端口，请稍后重试。';return false}
 finally{if(id===seq)pending.value=false}
}
async function beforeSubmit(){
 if(await verify())return true
 expand.value=true
 await nextTick()
 main.value?.scrollIntoView({block:'center'})
 return false
}
defineExpose({beforeSubmit,success})
function update(key,v){
 emit('update:modelValue',{...props.modelValue,[key]:v})
}
watch(()=>[props.modelValue,props.current,props.root,props.disabled,props.scenario],(_,old)=>{
 clearTimeout(timer);seq++;pending.value=false;result.value=[];error.value=''
 if(props.disabled||issue.value.some(Boolean))return
 if(!old)verify()
 else{pending.value=true;timer=setTimeout(verify,350)}
},{immediate:true,flush:'sync'})
onBeforeUnmount(()=>{seq++;clearTimeout(timer)})
</script>
<template>
 <section ref="main" class="portBox" :class="{compact}" :aria-label="current?'更换端口':'首装端口'">
  <div class="portHead">
   <Network/><strong>{{compact?'首装端口':'访问与端口'}}</strong>
   <span role="status" :class="{ok:success}">{{disabled?'请以管理员身份载入新目录':pending?'正在检查…':success?(current&&definition.every(d=>modelValue[d.key]===current[d.key])?'当前设置':live?'全部可用':'模拟可用'):error?'检查未完成':'请调整标记项'}}</span>
   <span v-if="compact&&!visible" class="short">{{values.join('  /  ')}}</span>
   <div class="spacer"/>
   <button type="button" class="text" v-if="compact&&success" @click="expand=!expand" :aria-expanded="!!visible">{{visible?'收起':'修改端口'}}<ChevronDown/></button>
   <button type="button" class="text" v-else-if="!compact" :disabled="disabled||pending" @click="verify"><RefreshCw/>重新检查</button>
  </div>
  <div v-show="visible">
   <div class="portLine" v-for="({title,note,key},i) of definition" :key="key">
    <label :for="'p'+i">{{title}}</label>
    <div class="portHelp">{{current?'当前 '+current[key]+' · ':''}}{{note}}</div>
    <input :id="'p'+i" spellcheck="false" :value="modelValue[key]" :aria-invalid="!!issue[i]" :aria-describedby="'ps'+i" :disabled="disabled" inputmode="numeric" autocomplete="off" @input="update(key,$event.target.value)" @keydown.enter.prevent="verify"/>
    <div :id="'ps'+i" role="status" class="portState" :class="{ok:['可用','保持不变'].includes(result[i]?.state),warn:issue[i]||result[i]&&!['可用','保持不变'].includes(result[i].state)}">
     <CheckCircle2 v-if="['可用','保持不变'].includes(result[i]?.state)"/><TriangleAlert v-else-if="issue[i]||result[i]"/>
     {{issue[i]||result[i]?.state||(pending?'检查中…':'待检查')}}
     <button type="button" v-if="result[i]?.suggestion" class="text" :disabled="disabled" @click="update(key,result[i].suggestion)">改用 {{result[i].suggestion}}</button>
    </div>
   </div>
   <div class="portFoot">
    <span v-if="error" role="alert" class="warn">{{error}}</span>
    <span v-else-if="success">{{current?'更换后本机访问':'安装后本机访问'}} <b>{{address(values[0])}}</b></span>
    <span v-else-if="pending">正在核对三个端口…</span>
    <span v-else-if="result.some(x=>x.suggestion)">点「改用」即可换端口，也可以自己填写。其他程序不受影响。</span>
    <span v-else-if="result.length">请换一个端口后重试，检查通过再安装。</span>
    <span v-else>三个端口需要各不相同。</span>
    <span class="spacer"/>
    <button type="button" v-if="compact" class="text" :disabled="disabled||pending" @click="verify">重新检查</button>
    <button type="button" class="text" :disabled="disabled" @click="emit('update:modelValue',{...(current||defaults)})">{{current?'撤销修改':'恢复默认'}}</button>
   </div>
   <p v-if="current">只改需要调整的端口。更换网页入口后，院内电脑需使用新地址。{{live?'':'本地演练不检查真实端口。'}}</p>
   <p v-else-if="!compact">{{live?'全部可用就保留默认值。这里只检查本机，院内其他电脑请用服务器地址访问。':scenario==='ports'?'本地演练 · 假设其他网站已使用 80。这里不检查 Mac 的真实端口。':'本地演练 · 不检查 Mac 的真实端口。切换「入口端口占用」可练习处理冲突。'}}</p>
  </div>
 </section>
</template>
<style scoped>
.portBox{background:white;border:1px solid var(--line);border-radius:12px;margin:0 0 16px;font-size:14px;overflow:hidden}
.portHead,.portFoot,.portState{display:flex;align-items:center;gap:8px;flex-wrap:wrap}
.portHead{min-height:50px;padding:10px 21px}
.portHead>svg{color:var(--blue)}
.portHead strong{font-size:16px}
.portHead span,.portHelp,.portFoot,.portBox p{color:#526982;font-size:13px}
.portHead .ok,.ok{color:#08705a}
.portLine{padding:10px 21px;border-top:1px solid var(--line);display:grid;grid-template-columns:108px minmax(144px,1fr) 96px minmax(205px,.9fr);gap:12px;align-items:center}
.portLine label{font-weight:600}
.portLine input{font-weight:600;font-variant-numeric:tabular-nums;font-size:14px;width:100%}
.portLine input[aria-invalid=true]{border-color:#c57040}
.portState,.portBox .text{font-size:13px}
.warn{color:#994609}
.portState svg{width:16px}
.portState button{background:#ebf2ff;padding:5px 9px}
.portFoot{padding:12px 21px;gap:16px;border-top:1px solid var(--line);background:#f8faff}
.portFoot b{color:#263d5a;overflow-wrap:anywhere}
.portBox p{padding:0 21px 13px;background:#f8faff;margin:0}
.compact{margin:0;border:none;border-bottom:1px solid var(--line);border-radius:0}
.compact .portHead strong{font-size:14px}
.compact .portHead{background:#f8faff;min-height:42px}
@media(max-width:1010px){.portLine{grid-template-columns:100px 1fr 80px 176px;gap:8px}.portHelp{font-size:12px}.portState{gap:4px}}
@media(max-width:870px){.portLine{grid-template-columns:1fr 88px 155px}.portLine .portHelp{grid-column:1/-1;grid-row:2}.short{display:none}}
</style>
