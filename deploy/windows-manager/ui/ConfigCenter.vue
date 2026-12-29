<script setup>
import {ref,computed,watch,onBeforeUnmount,nextTick} from 'vue'
import {Search,ChevronDown,LockKeyhole,Pencil,ShieldCheck,Check,X,Database,Undo2} from 'lucide-vue-next'
import Acceptance from './Acceptance.vue'
const live=!!__LIVE__
const props=defineProps({api:Object,state:Object,schema:Object,settings:Object,sources:Object,blocked:Boolean,portBlock:String,focusKey:String})
const emit=defineEmits(['dirty','ports'])
const desk=window.go.main.Desktop
const max='spring.datasource.hikari.maximum-pool-size',min='spring.datasource.hikari.minimum-idle',days='app.status.retention-days'
const pair=['oss.access-key-id','oss.access-key-secret']
const term=ref(props.focusKey||''),group=ref('全部分组'),mode=ref('全部状态')
const draft=ref({}),base=ref(null),active=ref(null),values=ref({}),editing=ref(false),inline=ref(''),busy=ref(false)
const detail=ref(),summary=ref(),issue=ref(''),reason=ref('计划维护'),ack=ref(false),status=ref(''),grid=ref()
const rows=computed(()=>{
 const make=(f,editable)=>({...f,...props.schema.catalog[f.key],editable,simple:[min,max].includes(f.key)||f.key.startsWith('logging.level.'),level:f.key.startsWith('logging.level.')})
 const editable=props.schema.fields.filter(f=>f.key!=='@jdk').map(f=>make(f,true))
 return [...editable.filter(f=>[max,min].includes(f.key)),...editable.filter(f=>![max,min].includes(f.key)),...props.schema.readonly.map(f=>make(f,false))]
})
const conflicts=computed(()=>rows.value.filter(f=>props.sources?.[f.key]==='来源冲突'))
const groups=computed(()=>[...new Set(rows.value.map(x=>x.group))])
const changed=computed(()=>rows.value.filter(f=>f.key in draft.value))
const count=computed(()=>changed.value.length)
const risky=computed(()=>changed.value.some(f=>f.risk==='高'))
const shorter=computed(()=>Number(draft.value[days])<Number(base.value?.[days]))
const reviewState=computed(()=>props.state.review||{})
const pending=f=>['review','restart','drift'].includes(reviewState.value.state)&&reviewState.value.keys?.includes(f.key)
const source=f=>live?props.sources?.[f.key]||'未核实':f.masked?'受限配置 · 演练':'主配置 · 演练'
function stored(f){
 const v=props.settings?.[f.key]
 if(live)return v||'未核实'
 if(f.masked)return !f.editable?'仅显示状态':v?'已配置 · 隐藏':'未配置'
 if(!f.editable)return v||({'server.port':'18045','management.server.port':'18046','server.address':'127.0.0.1','management.server.address':'127.0.0.1','app.status.enabled':'开启','app.status.zone-id':'Asia/Shanghai','management.endpoint.health.show-details':'never','spring.lifecycle.timeout-per-shutdown-phase':'30s','mrr.developer-mode.allowed':'关闭'}[f.key]||'按模板设置')
 return v||'未配置'
}
function display(f,after=false){
 if(after&&f.masked)return '将替换 · 隐藏'
 if(f.editable&&!f.masked&&!f.simple&&f.key!==days){
  if(after)return '已修改 · 隐藏'
  return ['未配置','未核实','文件未定义','来源冲突'].includes(stored(f))?stored(f):f.key==='spring.datasource.url'?'PostgreSQL · 隐藏':'已配置 · 隐藏'
 }
 return after?draft.value[f.key]:stored(f)
}
const all=ref(false)
const frequent=['spring.datasource.url','image.url','image.server-url-default','image.server-url-ba01',days,'server.port','management.server.port']
const narrowed=computed(()=>!!term.value.trim()||mode.value!=='全部状态'||group.value!=='全部分组')
const filtered=computed(()=>rows.value.filter(f=>
 (all.value||narrowed.value||frequent.includes(f.key)||f.key in draft.value)&&(group.value==='全部分组'||group.value===f.group)&&[f.name,f.key,f.group,f.use,f.when].join(' ').toLowerCase().includes(term.value.trim().toLowerCase())&&
 ({'全部状态':true,'可编辑':f.editable&&!props.blocked,'只读':!f.editable||props.blocked,'高影响':f.risk==='高','已修改':f.key in draft.value,'来源冲突':source(f)==='来源冲突','待重启':pending(f)&&reviewState.value.state!=='review','待核实':pending(f)||stored(f)==='未核实'||['来源冲突','解析待核实'].includes(source(f))})[mode.value]))
watch([term,group,mode,all],()=>grid.value?.scrollTo(0,0))
const dirty=computed(()=>!!count.value||editing.value)
watch(dirty,v=>{emit('dirty',v);desk.SetDraft?.(v)},{flush:'sync'})
onBeforeUnmount(()=>{emit('dirty',false);desk.SetDraft?.(false)})
const needsPoolPair=f=>[max,min].includes(f.key)&&(!base.value?.[max]||!base.value?.[min])
const fieldsFor=f=>pair.includes(f.key)?pair:needsPoolPair(f)?[max,min]:[f.key]
function close(){
 detail.value?.close();active.value=null;values.value={};inline.value='';editing.value=false;issue.value=''
 if(!count.value)base.value=null
}
function clear(){
 draft.value={};base.value=null;reason.value='计划维护';ack.value=false
 close();summary.value?.close()
}
async function open(f,edit=false,quick=false){
 if(busy.value||inline.value||edit&&props.blocked)return
 issue.value='';status.value=''
 if(edit&&!base.value){
  busy.value=true
  try{base.value=await props.api.begin()}finally{busy.value=false}
  if(!base.value)return
 }
 if(edit&&needsPoolPair(f))quick=false
 active.value=f;editing.value=edit
 values.value=edit?Object.fromEntries(fieldsFor(f).map(k=>[k,f.masked?'':draft.value[k]??base.value[k]??''])):{}
 inline.value=quick?f.key:''
 await nextTick()
 if(!quick&&!detail.value.open)detail.value.showModal()
 if(edit){
  const el=(quick?grid:detail).value.querySelector('.entry')
  el?.focus();el?.select?.()
 }
}
async function validate(input){
 if(!Object.keys(input).length)return ''
 const upper=Number(input[max]??base.value[max]),lower=Number(input[min]??base.value[min])
 if((max in input||min in input)&&(!(upper>=1&&upper<=200)||!(lower>=0&&lower<=upper)))return '连接池上限应为 1 至 200，最少空闲连接不得超过上限。'
 return await desk.Check(input,base.value,false)
}
async function stage(){
 if(busy.value||props.blocked)return
 busy.value=true;issue.value=''
 try{
  const next={...draft.value}
  for(const [k,v] of Object.entries(values.value)){
   if(!v.trim()){issue.value='请完整填写新值，取消可保留原配置。';return}
   if(!active.value.masked&&base.value[k]===v)delete next[k]
   else next[k]=v
  }
  issue.value=await validate(next)
  if(issue.value)return
  draft.value=next;close()
 }catch{issue.value='未能完成本机校验，请检查输入。'}finally{busy.value=false}
}
function undo(f){
 for(const key of fieldsFor(f))delete draft.value[key]
 ack.value=false;issue.value=''
 if(!count.value)clear()
}
function review(){
 if(!count.value||inline.value)return
 issue.value='';ack.value=false;summary.value.showModal()
}
async function submit(){
 if(busy.value||props.blocked||!count.value||risky.value&&!ack.value)return
 busy.value=true
 try{
  issue.value=await validate({...draft.value})
  if(issue.value)return
  summary.value.close()
  if(await props.api.submit({...draft.value},reason.value))clear()
 }catch{status.value='未能确认保存结果，请刷新并核实配置和备份。'}finally{busy.value=false}
}
async function probe(){
 if(dirty.value||props.blocked||busy.value)return
 busy.value=true
 try{if(await props.api.probe()&&!live)status.value='模拟复核通过 · PostgreSQL 16 主库与业务表已核对，未建立实际连接。'}
 finally{busy.value=false}
}
defineExpose({count,review,inline,clear})
</script>
<template>
 <Acceptance :api="api" :state="state" :catalog="schema.catalog" :disabled="blocked||dirty||busy"/>
 <div class="hint danger" v-if="conflicts.length">发现 {{conflicts.length}} 项配置来源冲突。请核对普通与受限文件。<button class="text" @click="term='';group='全部分组';mode='来源冲突'">定位冲突项</button></div>
 <div v-if="status" role="status" class="hint">{{status}}</div>
 <article class="config-center">
  <div class="filters">
   <button class="btn scope" :disabled="!!inline" @click="all=narrowed?false:!all;term='';group='全部分组';mode='全部状态'">{{narrowed||all?'只看常用':'全部配置'}}</button>
   <label class="search"><Search/><input type="search" v-model="term" :disabled="!!inline" placeholder="搜索全部配置" aria-label="搜索配置"/></label>
   <div class="select"><select v-model="group" :disabled="!!inline" aria-label="配置分组"><option>全部分组</option><option v-for="g in groups" :key="g" :value="g">{{g}} · {{rows.filter(f=>f.group===g).length}}</option></select><ChevronDown/></div>
   <div class="select"><select v-model="mode" :disabled="!!inline" aria-label="配置状态"><option v-for="m of ['全部状态','可编辑','只读','高影响','已修改','待核实','待重启','来源冲突']" :key="m">{{m}}</option></select><ChevronDown/></div>
   <span class="spacer"/><span>{{filtered.length}} / {{rows.length}} 项</span>
  </div>
  <div class="grid" ref="grid">
   <table class="cfg"><thead><tr><th>配置名称 / 键名</th><th>{{live?'文件值':'演练值'}}</th><th>作用说明</th><th>操作</th></tr></thead>
    <tbody><tr v-for="f of filtered" :key="f.key" :data-key="f.key" :class="{edited:f.key in draft}">
     <td><button class="name" :disabled="!!inline" @click="open(f)">{{f.name}}</button><code :title="f.key">{{f.key}}</code></td>
     <td>
      <form class="quick" v-if="inline===f.key" @submit.prevent="stage" @keydown.esc.prevent="close">
       <select v-if="f.level" class="entry" :aria-label="f.name" v-model="values[f.key]"><option>INFO</option><option>WARN</option><option>ERROR</option></select>
       <input v-else class="entry" inputmode="numeric" :aria-label="f.name" v-model="values[f.key]"/>
       <button type="submit" class="icon" aria-label="暂存修改"><Check/></button><button type="button" class="icon" aria-label="取消修改" @click="close"><X/></button>
      </form>
      <button v-else-if="f.simple&&!blocked" class="btn quickedit" :disabled="!!inline" :aria-label="'行内编辑'+f.name" @click="open(f,true,true)">{{display(f,f.key in draft)}}<Pencil/></button>
      <span v-else class="value"><LockKeyhole v-if="f.masked||f.editable&&f.key!==days&&!f.simple"/>{{display(f,f.key in draft)}}</span>
      <small class="warn" v-if="source(f)==='来源冲突'">来源冲突</small>
      <small class="warn" v-if="inline===f.key&&issue" role="alert">{{issue}}</small>
      <small class="warn" v-if="f.key in draft">草稿 · 原值 {{display(f)}}</small>
      <small class="warn" v-else-if="pending(f)">{{reviewState.state==='review'?'待验收':'待重启'}}</small>
     </td>
     <td>{{f.use}}</td>
     <td><div class="actions"><button class="text view" :disabled="!!inline" @click="open(f)">查看</button>
       <button v-if="f.editable&&!blocked" class="btn edit" :disabled="!!inline" @click="open(f,true)">{{f.masked?'替换':'编辑'}}</button><button v-else-if="['server.port','management.server.port','app.status.frontend-health-url'].includes(f.key)&&!blocked" class="btn portAction" @click="emit('ports')" :disabled="!!portBlock||dirty" :title="portBlock">更换</button><span class="pill dim" v-else>只读</span></div></td>
    </tr></tbody>
   </table>
   <p v-if="!filtered.length" class="empty">没有符合条件的配置。<button class="text" @click="term='';mode='全部状态';group='全部分组'">清除筛选</button></p>
  </div>
  <div class="tools"><ShieldCheck/>{{blocked?'当前仅可查看':count?'草稿尚未保存，核对后统一写入。':rows.filter(f=>f.editable).length+' 项可编辑 · 点击带笔图标的值可直接修改。'}}
   <span class="spacer"/><button v-if="count" class="text" @click="clear" :disabled="!!inline"><Undo2/>撤销全部草稿</button>
   <button v-else class="text" :disabled="blocked||dirty||busy" @click="probe"><Database/>复核已保存数据库</button>
  </div>
 </article>
 <dialog class="setting" ref="detail" aria-labelledby="fieldTitle" @cancel.prevent="close">
  <template v-if="active&&!inline">
   <button class="close icon" aria-label="关闭" @click="close"><X/></button>
   <h2 id="fieldTitle">{{editing?(active.masked?'替换':'编辑'):'查看'}} · {{active.name}}</h2>
   <div class="tags"><span class="pill blue">{{active.group}}</span><span class="pill dim">{{active.editable&&!blocked?'可编辑':'只读'}}</span><span :class="['pill',active.risk==='高'?'bad':active.risk==='中'?'gold':'dim']">{{active.risk==='一般'?'一般影响':active.risk+'影响'}}</span></div>
   <code>{{active.key}}</code>
   <dl><dt>文件值</dt><dd>{{display(active)}}</dd><dt>配置来源</dt><dd>{{source(active)}}</dd><dt>运行值</dt><dd>未直接读取{{reviewState.state==='accepted'&&reviewState.keys?.includes(active.key)?' · 已人工验收':''}}</dd></dl>
   <h4>它有什么作用</h4><p>{{active.use}}{{active.when}}</p>
   <form v-if="editing" @submit.prevent="stage" autocomplete="off">
    <p v-if="needsPoolPair(active)">原文件缺少可核实的连接池参数，请一起填写两个值。</p>
    <label v-for="k of fieldsFor(active)" :key="k">{{schema.catalog[k].name}} · {{live?'新值':'仅限虚构数据'}}
     <select v-if="active.level" class="entry" v-model="values[k]"><option>INFO</option><option>WARN</option><option>ERROR</option></select>
     <input v-else class="entry" :type="active.masked?'password':'text'" :autocomplete="active.masked?'new-password':'off'" :placeholder="active.masked?'只接受替换，不回显原值':''" v-model="values[k]" spellcheck="false"/>
    </label>
    <button hidden type="submit" style="display:none">暂存修改</button>
   </form>
   <template v-if="['server.port','management.server.port','app.status.frontend-health-url'].includes(active.key)"><h4>为什么这里不能改</h4>
    <p>端口与网关、健康检查和运维脚本相互关联。请使用配置页上方的「更换端口」一起修改，安排在维护窗口执行。</p></template>
   <h4>取值与限制</h4><p>{{active.rule}}</p>
   <h4>修改影响与核验</h4><p>{{active.check}}</p>
   <div class="hint" v-if="editing&&active.key===days&&Number(values[days])<Number(base[days])">请核对院方留存要求。缩短期限后，已清理的历史无法通过调回天数恢复。</div>
   <div class="hint" v-if="editing&&active.key==='spring.datasource.url'">草稿只做本机检查。保存后可单独复核目标主库，不会向草稿地址发送口令。</div>
   <div class="hint danger" role="alert" v-if="issue">{{issue}}</div>
   <div class="row end"><button class="btn" @click="close">{{editing?'取消':'关闭'}}</button>
    <button v-if="editing" class="btn primary" :disabled="busy||blocked" @click="stage">暂存修改</button>
    <button v-else-if="active.editable&&!blocked" class="btn primary" @click="open(active,true)">{{active.masked?'替换凭据':'编辑配置'}}</button>
   </div>
  </template>
 </dialog>
 <dialog ref="summary" class="setting changes" aria-labelledby="saveTitle" @cancel="issue=''">
  <button class="close icon" aria-label="关闭" @click="summary.close()"><X/></button>
  <h2 id="saveTitle">核对配置变更</h2>
  <p>共 {{count}} 项。保存前自动备份，保存后由管理员择时重启并逐项验收。</p>
  <table><thead><tr><th>配置项</th><th>原值</th><th>草稿</th><th></th></tr></thead>
   <tbody><tr v-for="f in changed" :key="f.key"><td>{{f.name}}<small v-if="f.risk==='高'" class="warn">高影响</small></td><td>{{f.masked?'已隐藏':base?.[f.key]||'未设置'}}</td><td>{{f.masked?'将替换':draft[f.key]}}</td><td><button class="text" @click="undo(f)">撤销</button></td></tr></tbody>
  </table>
  <label>变更原因<select v-model="reason" class="entry"><option v-for="v of ['计划维护','故障处理','容量调整','凭据轮换','恢复配置']" :key="v">{{v}}</option></select></label>
  <div class="hint" v-if="shorter">缩短运行记录保留天数可能导致历史被清理。请先核实院方留存要求。</div>
  <label v-if="risky" class="ack"><input type="checkbox" v-model="ack"/>已核实高影响项、备份和恢复方案</label>
  <div class="hint danger" v-if="issue" role="alert">{{issue}}</div>
  <div class="row end"><button class="btn" @click="summary.close();issue=''">返回修改</button><button class="btn primary" :disabled="blocked||busy||risky&&!ack" @click="submit">确认保存</button></div>
 </dialog>
</template>
<style scoped>
.config-center{display:flex;flex-direction:column;height:calc(100vh - 175px);min-height:370px}
.filters{padding:13px 16px;gap:10px}
.search{width:40%;min-width:0}
.grid{overflow:auto;flex:1}
.cfg th{position:sticky;top:0;z-index:1}
.cfg th:first-child{width:30%}
.cfg th:nth-child(2){width:23%}
.cfg th:last-child{width:122px}
td,th{padding:11px 14px}
td:nth-child(3),.value{color:#465d78;line-height:1.65}
.cfg td:nth-child(3){font-size:12.5px}
.name{background:none;display:block;text-align:left;font-weight:610;line-height:1.45}
.name:hover{color:var(--blue)}
code{display:block;white-space:nowrap;text-overflow:ellipsis;overflow:hidden;font-size:11px;color:var(--muted);margin-top:5px}
.actions,.tools,.quick,.tags,.ack{display:flex;align-items:center;gap:10px}
.actions{justify-content:flex-end}
.actions .btn,.quickedit{height:30px;padding:0 10px;font-size:13px}
.quickedit{min-width:78px;justify-content:space-between}
.quickedit svg,.tools .text svg{color:var(--blue);width:13px;margin:0}
.quick{gap:2px}
.quick .entry{border:1px solid var(--blue);width:76px;min-width:40px;padding:6px}
.quick .icon{height:25px;width:23px;color:var(--blue);flex-shrink:0}
.quick svg{margin:0}
.warn,.cfg .warn{display:block;color:#975211;font-size:12px;margin-top:3px}
.edited td{background:#fffbf3}
.tools{border-top:1px solid var(--line);padding:13px 16px;font-size:12px;color:#4d647d}
.tools>svg{color:#12866c}
.setting{width:min(560px,88vw);max-height:91vh;padding:23px}
.tags{margin:18px 0 10px}
.setting code{font-size:12px}
dl{background:#f4f7fb;border-radius:10px;padding:12px 14px;margin-top:12px;font-size:13px}
dd{text-align:right}
h4,.setting label{display:block;margin:14px 0 4px;font-size:13px;font-weight:620}
.setting .ack{display:flex;font-weight:500}
.setting p{margin-top:4px;font-size:13px;line-height:1.7;color:#445b76}
.setting .entry{width:100%;padding:9px 11px;border:1px solid #dbe3f1;font-size:14px;font-weight:450;margin-top:6px}
.setting .hint{margin:12px 0 0}
.setting .end{position:sticky;bottom:-23px;background:white;border-top:1px solid var(--line);margin:14px -23px -23px;padding:13px 23px}
.changes{width:min(690px,90vw)}
.changes table{table-layout:fixed;margin-top:12px;overflow-wrap:anywhere}
.changes th:first-child{width:26%}
.changes th:last-child{width:62px}
@media(max-width:1000px){
 .cfg td,.cfg th{padding:10px}
 .cfg th:last-child{width:100px}
 .cfg th:nth-child(2){width:24%}
 .actions{gap:7px}
 .actions .btn{padding:0 7px}
 .value{font-size:12px}
}
@media(max-height:745px){.config-center{height:calc(100vh - 145px)}}
</style>
