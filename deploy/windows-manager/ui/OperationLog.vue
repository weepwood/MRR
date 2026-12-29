<script setup>
import DateFilter from './DateFilter.vue'
import MenuSelect from './MenuSelect.vue'
import {ref,watch,computed} from 'vue'
import {RefreshCw,ChevronLeft,ChevronRight,ShieldCheck,FileDown,X} from 'lucide-vue-next'
const live=!!__LIVE__
const props=defineProps({api:Object,session:Array,catalog:Object,readonly:Boolean,blocked:Boolean})
const emit=defineEmits(['backup','go','detail'])
const kinds=['保存配置','更换端口','恢复原端口','配置验收','备份配置','恢复配置','复核数据库','启动 MRR','停止 MRR','重启 MRR','暂停访问','恢复访问','单项恢复','部署版本','一键安装','手动备份数据库','定时备份数据库','登记院方备份','重新校验归档','隔离恢复演练','按时间隔离恢复','隔离副本验收']
const results={ok:'成功',failed:'失败',running:'结果待核实',cancelled:'已取消'}
const day=ref(''),kind=ref(''),result=ref(''),page=ref(0),sessionOnly=ref(false)
const items=ref([]),count=ref(0),bad=ref(0),busy=ref(false),error=ref(''),modal=ref(),selected=ref(),report=ref(),message=ref('')
const restricted=computed(()=>live&&props.readonly)
let seq=0
async function reload(p=0){
 const n=++seq
 page.value=p;items.value=[];error.value='';count.value=bad.value=0
 if(restricted.value||sessionOnly.value){busy.value=false;return}
 busy.value=true
 try{
  const data=await props.api.history(day.value,kind.value,result.value,p)
  if(n!==seq)return
  items.value=data.rows||[];count.value=data.count;bad.value=data.bad
 }catch{if(n===seq)error.value='无法读取记录。请核对管理员权限、安装实例与受限目录。'}
 finally{if(n===seq)busy.value=false}
}
watch([day,kind,result,sessionOnly,restricted],()=>{modal.value?.close();selected.value=report.value=null;reload()},{immediate:true})
const scopes=computed(()=>[live?'本机记录':'演练记录','本次会话'])
function selectTab(i){
 sessionOnly.value=i===1
 document.getElementById('record-tab-'+i)?.focus()
}
function tabKey(e){
 if(!['ArrowLeft','ArrowRight','Home','End'].includes(e.key))return
 e.preventDefault()
 selectTab(e.key==='Home'?0:e.key==='End'?1:sessionOnly.value?0:1)
}
function view(x){
 selected.value=x;message.value='';report.value=null;modal.value.showModal()
}
async function exportReport(save){
 if(busy.value||restricted.value)return
 busy.value=true;message.value=''
 try{
  if(!save)report.value=await props.api.report(selected.value)
  else if(await window.go.main.Desktop.SaveReport(report.value.id))message.value='已另存脱敏 TXT。'
 }catch{message.value='生成或保存失败，请关闭后重新预览。'}
 finally{busy.value=false}
}
function go(page,key){modal.value.close();emit('go',page,key)}
</script>
<template>
 <article class="log">
  <div class="bar">
   <div class="recordTabs" role="tablist" aria-label="记录范围" @keydown="tabKey">
    <button v-for="(name,i) of scopes" :key="name" :id="'record-tab-'+i" role="tab" type="button"
     :aria-selected="sessionOnly===(i===1)" :tabindex="sessionOnly===(i===1)?0:-1"
     aria-controls="record-panel" @click="sessionOnly=i===1">{{name}}</button>
   </div>
   <span class="spacer"/>
   <button class="btn" v-if="!sessionOnly" :disabled="busy||restricted" @click="reload()"><RefreshCw/>刷新</button>
  </div>
  <div id="record-panel" role="tabpanel" :aria-labelledby="'record-tab-'+Number(sessionOnly)">
  <template v-if="!sessionOnly">
   <div v-if="restricted" class="empty">仅本机管理员可查看持久记录。</div>
   <template v-else>
    <div class="filters">
     <DateFilter v-model="day" :disabled="busy"/>
     <MenuSelect class="kindPicker" label="操作类型" v-model="kind" :disabled="busy" :width="210" :options="[{label:'全部操作',value:''},...kinds]"/>
     <MenuSelect class="resultPicker" label="筛选操作记录" v-model="result" :disabled="busy" :options="[{label:'全部结果',value:''},...Object.entries(results).map(([value,label])=>({value,label}))]"/>
     <button class="text" :disabled="busy" @click="day=kind=result=''">重置</button>
    </div>
    <p class="note" v-if="bad">有 {{bad}} 条记录无法验证，已跳过，请在本机核实文件。</p>
    <table><thead><tr><th>时间</th><th>操作</th><th>结果</th><th>最后阶段</th><th>关联项</th><th></th></tr></thead>
     <tbody><tr v-for="x of items" :key="x.id"><td class="numeric">{{x.time}}</td><td>{{x.task}}</td>
      <td><span :class="['pill',x.result==='ok'?'good':x.result==='failed'?'bad':'gold']">{{results[x.result]}}</span></td><td>{{x.phase}}</td>
      <td>{{x.keys?.length?x.keys.length+' 项配置':x.backup?'配置备份':x.reference?'关联记录':'—'}}</td>
      <td><button class="text" @click="view(x)">详情</button></td></tr></tbody>
    </table>
    <p v-if="!items.length" class="empty">{{busy?'正在读取…':error||'没有匹配的记录。'}}</p>
    <div class="bar last"><ShieldCheck/><span>{{live?'本机保留，不自动清理。仅支持导出脱敏摘要。':'仅本次演练，切换场景或退出后清空。'}}</span><span class="spacer"/>{{count}} 条
     <button class="icon" aria-label="上一页" :disabled="!page||busy" @click="reload(page-1)"><ChevronLeft/></button>{{page+1}} / {{Math.max(1,Math.ceil(count/30))}}
     <button class="icon" aria-label="下一页" :disabled="(page+1)*30>=count||busy" @click="reload(page+1)"><ChevronRight/></button>
    </div>
   </template>
  </template>
  <template v-else>
   <p class="note">本次会话最多显示 100 条，关闭后清空。</p>
   <table><thead><tr><th>时间</th><th>操作</th><th>结果</th><th>说明</th><th></th></tr></thead>
    <tbody><tr v-for="(x,i) in session" :key="i"><td>{{x.time}}</td><td>{{x.task}}</td><td>{{x.ok?'成功':'失败'}}</td><td>{{x.note}}</td><td><button class="text" @click="emit('detail',x)">详情</button></td></tr></tbody>
   </table><p v-if="!session.length" class="empty">本次会话暂无操作。</p>
  </template>
  </div>
 </article>
 <dialog ref="modal" aria-labelledby="log-title">
  <button class="close icon" aria-label="关闭" @click="modal.close()"><X/></button>
  <template v-if="selected">
   <h2 id="log-title">{{report?'脱敏交接预览':selected.task+' · '+results[selected.result]}}</h2>
   <template v-if="report">
    <p>仅包含时间、操作类型、阶段与结果。请核对以下内容后手动另存。</p>
    <pre>{{report.text}}</pre>
   </template>
   <template v-else>
    <dl><dt>操作时间</dt><dd>{{selected.time}}</dd><dt>操作人{{live?' SID':''}}</dt><dd>{{selected.operator}}</dd>
     <dt>记录编号</dt><dd>{{selected.id}}</dd><dt>最后阶段</dt><dd>{{selected.phase}}</dd>
     <template v-if="selected.reason"><dt>操作原因</dt><dd>{{selected.reason}}</dd></template>
     <template v-if="selected.reference"><dt>关联编号</dt><dd>{{selected.reference}}</dd></template>
     <template v-if="selected.backup"><dt>配置备份</dt><dd><button class="text" :disabled="blocked" @click="modal.close();emit('backup',selected.backup)">查看备份 #{{selected.backup.slice(-8)}}<ChevronRight/></button></dd></template>
    </dl>
    <div v-if="selected.keys?.length"><h4>涉及配置 · {{selected.keys.length}} 项</h4>
     <button class="key" v-for="k of selected.keys" :key="k" @click="go('config',k)">{{catalog[k]?.name}}<code>{{k}}</code><ChevronRight/></button>
    </div>
    <p v-if="['failed','running'].includes(selected.result)">请先核实现场状态，避免重复执行。<button v-if="['按时间隔离恢复','隔离副本验收'].includes(selected.task)" class="text" @click="go('pick')">查看恢复记录</button><button v-else class="text" @click="go('incident')">故障恢复</button></p>
   </template>
   <p role="status" v-if="message">{{message}}</p>
   <div class="row end">
    <button class="btn" @click="report?(report=null,message=''):modal.close()">{{report?'返回详情':'关闭'}}</button>
    <button class="btn primary" :disabled="busy" @click="exportReport(!!report)"><FileDown/>{{report?'另存为 TXT':'预览脱敏摘要'}}</button>
   </div>
  </template>
 </dialog>
</template>
<style scoped>
.bar,.recordTabs,.key{display:flex;gap:8px;align-items:center}
.bar{height:56px;padding:0 20px;border-bottom:1px solid var(--line)}
.bar .btn{height:32px;padding:0 12px}
.recordTabs{height:100%;gap:28px}
.recordTabs button{position:relative;align-self:stretch;font-size:15px;padding:0 2px;background:transparent;color:var(--muted);font-weight:500}
.recordTabs button:focus-visible{outline-offset:-5px}
.recordTabs button:hover{color:var(--blue)}
.recordTabs button[aria-selected=true]{color:var(--blue);font-weight:650}
.recordTabs button[aria-selected=true]::after{content:"";position:absolute;bottom:-1px;left:0;right:0;height:3px;background:currentColor;border-radius:3px 3px 0 0}
.filters{padding:16px 20px;gap:12px}
.filters :deep(.kindPicker){width:170px}
.filters :deep(.resultPicker){width:136px}
.filters .text{margin-left:3px}
td,th{padding:14px 12px}
.last{height:50px}.last,.note{font-size:12px;color:var(--muted);border-top:1px solid var(--line);border-bottom:none}
.last>svg{color:#0c8763}
.note{padding:11px 18px}
dialog{width:min(580px,88vw);max-height:87vh}
dl,pre{background:#f5f8fc;border-radius:10px;margin:18px 0;padding:14px;gap:10px}
pre{line-height:2;font-family:inherit;white-space:pre-wrap}
dd{overflow-wrap:anywhere;text-align:right}
.key{width:100%;padding:10px 0;border-bottom:1px solid var(--line);font-size:13px;justify-content:flex-start}
.key:hover{color:var(--blue)}
code{color:var(--muted);font-size:11px;flex:1;text-align:right}
@media(max-width:1000px){td,th{padding:12px 8px;font-size:12px}}
</style>
