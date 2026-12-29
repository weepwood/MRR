<script setup>
import MenuSelect from './MenuSelect.vue'
import InstallPorts from "./InstallPorts.vue"
import {reactive,computed,ref,watch} from 'vue'
import {ArrowLeft,ArrowRight,ShieldCheck,FlaskConical,Check} from 'lucide-vue-next'
const live=!!__LIVE__
const props=defineProps({ports:Object,portRoot:String,scenario:String,java:String,verify:Function,host:String,fresh:Boolean,fields:Array,base:Object,pkg:Object})
const emit=defineEmits(['update:ports','back','submit','db','java'])
const portPanel=ref(),tab=ref(0),problem=ref(''),saving=ref(false)
const draft=reactive({}), sections=['数据库与影像','节点与运行参数','存储与日志']
for(const f of props.fields)draft[f.key]=f.masked?'':props.fresh||f.key==='@jdk'?f.initial:props.base[f.key]
const advice=['按现场实际情况填写。数据库端口默认是 5432，与上面的三个端口分开。','只改医院提供的影像节点地址。连接池控制同时访问数据库的连接数，一般保留默认值。','未使用 OSS 对象存储时，两个密钥都留空。日志级别一般保留默认值。']
const dbDialog=ref(),probe=ref(null)
const dbKeys=['@jdk','spring.datasource.url','spring.datasource.username','spring.datasource.password']
if(props.fresh)draft['@jdk']=props.java
watch(()=>dbKeys.map(k=>draft[k]),()=>{
 probe.value=null
 if(props.fresh){emit('java',draft['@jdk']);emit('db',null)}
})
async function checkDB(confirmed=false){
 if(!props.fresh||saving.value)return
 const missing=dbKeys.find(key=>!draft[key])
 if(missing){problem.value='请填写 '+props.fields.find(f=>f.key===missing).title;return}
 problem.value='';probe.value=null
 if(!live&&!confirmed){dbDialog.value.showModal();return}
 saving.value=true
 try{
  if(live)probe.value=await props.verify(Object.fromEntries(dbKeys.map(k=>[k,draft[k]])))
  else{
   dbDialog.value.close()
   probe.value={level:'ok',detail:'已模拟验证 PostgreSQL 16、空库与权限，未发起连接。'}
  }
  emit('db',probe.value)
 }catch{problem.value='验证未完成，请重新检查离线包、JDK 和连接信息。'}
 finally{saving.value=false}
}
const shown=computed(()=>props.fields.filter(f=>f.page===tab.value&&(!live||props.fresh||f.key!=='@jdk')))
function fill(){
 if(live)return
 Object.assign(draft,{'spring.datasource.password':'sample-db-only-21','image.username':'training_user','image.password':'sample-img-only-21'})
 problem.value='';tab.value=0
}
async function submit(){
 if(saving.value)return
 saving.value=true
 const input={},base={},changes={}
 for(const f of props.fields){
  const val=draft[f.key]
  if(!f.masked&&f.key!=='@jdk')base[f.key]=props.base[f.key]
  if(!props.fresh&&(f.key==='@jdk'||!val||val===props.base[f.key]))continue
  input[f.key]=val
  if(f.key!=='@jdk'&&val)changes[f.key]=f.masked?true:val
 }
 try{
  if(props.fresh){
   if(!await portPanel.value.beforeSubmit()){problem.value='请先核对首装端口。';return}
   Object.assign(input,props.ports);Object.assign(changes,props.ports)
  }
  const msg=await window.go.main.Desktop.Check(input,base,props.fresh)
  if(msg){
   problem.value=msg
   const f=props.fields.find(f=>msg.includes(f.title))
   if(f)tab.value=f.page
   else if(msg.includes('连接池'))tab.value=1
   else if(msg.includes('OSS'))tab.value=2
   else if(msg.includes('jdbc'))tab.value=0
   return
  }
  for(const f of props.fields)if(f.key.startsWith('logging.level.')){if(changes[f.key])changes[f.key]=changes[f.key].toUpperCase()}
  if(changes['image.basePath'])changes['image.basePath']=changes['image.basePath'].replaceAll('\\','/')
  problem.value=''
  if(live&&!props.fresh){
   for(const key of Object.keys(changes))if(changes[key]!==true)input[key]=changes[key]
  }
  emit('submit',live?input:changes)
 }catch{problem.value='配置校验组件没有响应，请重试。'}finally{saving.value=false}
}
</script>
<template>
 <div class="heading"><button class="btn icon back" aria-label="返回" @click="emit('back')"><ArrowLeft/></button><h1>{{fresh?'全新安装':'编辑配置'}}</h1><span>{{live?(fresh?'目标 v'+pkg.version:host):fresh?'演练目标 v'+pkg.version:'MRR-DEMO-01'}}</span></div>
 <form @submit.prevent="submit" autocomplete="off">
  <article>
   <InstallPorts ref="portPanel" v-if="fresh" compact :root="portRoot" :scenario="scenario" :model-value="ports" @update:model-value="v=>{problem='';emit('update:ports',v)}"/>
   <p v-if="fresh" class="setupAdvice">第 3 步 · 填写配置。先填数据库和影像，再点「验证数据库」。其余两组可按需调整，安装后回到运行页验收。</p>
   <div class="formTabs"><button v-for="(label,i) in sections" :key="label" type="button" :class="{chosen:tab===i}" @click="tab=i">{{label}}</button></div>
   <div class="secure"><ShieldCheck/>{{live?(fresh?'请确认专用空库和影像账号。安装会生成新密钥。':'凭据留空保留原值。保存前会备份，保存后需重启。'):fresh?'仅使用虚构数据。首组必填，OSS 可选。':'已有凭据不回显。留空保留原值，请勿输入真实密码。'}}
    <button v-if="!live&&fresh" class="text" type="button" @click="fill"><FlaskConical/>填入演练凭据</button></div>
   <p v-if="fresh" class="setupAdvice">{{advice[tab]}}</p>
   <div class="formGrid" @input="problem=''">
    <label v-for="f in shown" :key="f.key"><span>{{f.title}}<small v-if="f.key==='@jdk'&&!fresh"> · 只读</small></span>
     <MenuSelect v-if="f.key.startsWith('logging.level.')" v-model="draft[f.key]" :label="f.title" :options="['INFO','WARN','ERROR']" @update:model-value="problem=''"/>
     <input v-else :id="'field-'+f.key" spellcheck="false" maxlength="1000" :type="f.masked?'password':'text'" v-model="draft[f.key]" :disabled="!fresh&&f.key==='@jdk'" :placeholder="f.masked?(fresh?(live?'请输入新值':'仅填演练值'):'不修改'):''" autocomplete="off" />
    </label>
   </div>
   <div class="db-check" v-if="fresh&&tab===0">
    <button type="button" class="btn" @click="checkDB()" :disabled="saving"><ShieldCheck/>验证数据库</button>
    <p v-if="probe" role="status" :class="probe.level==='ok'?'good':'bad'">{{probe.detail}} {{probe.advice}}</p>
    <p v-else>{{live?'单独确认后只读核验 PostgreSQL 16、已有表和架构权限，安装时仍会复查。':'只演练检查流程，请勿输入真实数据。'}}</p>
   </div>
   <div class="problem" v-if="problem" role="alert">{{problem}}</div>
   <div class="bottom"><button type="button" class="btn" @click="emit('back')">取消</button><span class="spacer"></span>
    <button v-if="tab<2" class="btn" type="button" @click="tab++">下一组<ArrowRight/></button>
    <button class="btn primary" type="submit" :disabled="saving"><Check/>{{live?(fresh?'一键安装':'保存配置'):fresh?'一键安装演练':'保存演练配置'}}</button>
   </div>
  </article>
 </form>
 <dialog v-if="!live" ref="dbDialog" aria-labelledby="probe-title">
  <h2 id="probe-title">模拟数据库验证</h2>
  <p>演练验证版本、空库与权限的流程，不会连接数据库。</p>
  <div class="row end"><button class="btn" @click="dbDialog.close()">取消</button><button class="btn primary" @click="checkDB(true)">确认验证</button></div>
 </dialog>
</template>
