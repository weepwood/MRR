<script setup>
import {computed,onMounted,ref} from 'vue'
import {Activity,ArrowRight,CheckCircle2,ClipboardList,Download,MinusCircle,RefreshCw,ShieldCheck,TriangleAlert,XCircle} from 'lucide-vue-next'

const props=defineProps({request:Object,dirty:Boolean})
const emit=defineEmits(['go','activity','record','java'])
const result=ref(),problem=ref(''),note=ref(''),saving=ref(false),preview=ref()
const filter=ref('all'),checkedJava=ref('')
const marks={
 fail:['异常','bad',XCircle],warn:['需确认','gold',TriangleAlert],
 ok:['通过','good',CheckCircle2],skip:['未检查','dim',MinusCircle]
}
const levels=Object.keys(marks)
const labels={home:'查看概览',deploy:'前往部署',config:'核对配置',logs:'查看记录'}
const items=computed(()=>result.value?.items||[])
const count=level=>items.value.filter(i=>i.level===level).length
const attention=computed(()=>count('fail')+count('warn'))
const visible=computed(()=>items.value.filter(i=>filter.value==='all'||filter.value===i.level)
 .sort((a,b)=>levels.indexOf(a.level)-levels.indexOf(b.level)))
const expired=computed(()=>props.dirty||(result.value?.fresh&&checkedJava.value!==props.request.java))
const api=()=>window.go.main.Desktop
async function run(){
 if(props.dirty)return
 problem.value='';note.value='';filter.value='all';result.value=null
 emit('activity','检查运行环境')
 try{
  const data=await api().Diagnose({...props.request})
  if(!data?.items?.length||!data.id||!data.text)throw Error()
  result.value=data;checkedJava.value=props.request.java
  emit('record',data.fresh?'首装预检':'运行巡检',count('fail')+' 项异常，'+count('warn')+' 项需确认',!count('fail'))
 }catch(e){
  problem.value=typeof e==='string'?e:'检查未完成，请重新载入安装目录再试。'
 }finally{emit('activity','')}
}
function show(){problem.value='';preview.value.showModal()}
async function save(){
 if(saving.value||expired.value)return
 saving.value=true;problem.value=''
 try{
  if(await api().SaveReport(result.value.id)){
   preview.value.close();note.value='脱敏报告已保存到所选文件。'
   emit('record','导出脱敏报告','已保存本次检查的 TXT 报告',true)
  }
 }catch(e){problem.value=typeof e==='string'?e:'保存失败，请检查目录和文件名。'}
 finally{saving.value=false}
}
onMounted(run)
</script>
<template>
 <div class="diagnostics">
  <div class="heading"><h1>检查与诊断</h1>
   <button class="btn" @click="run" :disabled="dirty"><RefreshCw/>重新检查</button>
   <button class="btn primary" :disabled="!result||expired" @click="show"><ClipboardList/>预览脱敏报告</button>
  </div>
  <div v-if="dirty" class="hint" role="alert">请先在顶部载入安装目录，再进行检查。</div>
  <div v-if="problem&&!preview?.open" class="problem" role="alert">{{problem}}</div>
  <div v-if="note" class="hint result" role="status"><CheckCircle2/>{{note}}</div>
  <template v-if="result&&!dirty">
   <article class="inspection">
    <div class="overview">
     <b class="ring" :class="attention?'gold':'good'"><component :is="attention?Activity:ShieldCheck"/></b>
     <div><h2>{{result.fresh?'首装预检':'运行巡检'}}<span class="pill" :class="attention?'gold':'good'" role="status">{{attention?attention+' 项待处理':'已检查项未见异常'}}</span></h2>
      <p>{{result.demo?'演练结果':'本机结果'}} · {{result.time}} · 本次检查不连接数据库</p></div>
    </div>
    <label v-if="result.fresh" class="jdk">JDK 21 目录
     <input aria-label="预检 JDK 21 目录" class="root" :value="request.java" :readonly="result.demo" placeholder="填写本机 JDK 根目录后重新检查" @input="emit('java',$event.target.value)" @keydown.enter="run"/>
     <span v-if="expired">已修改，请重新检查</span>
    </label>
    <div class="selectors" role="group" aria-label="按检查结果筛选">
     <button :aria-pressed="filter==='all'" @click="filter='all'">全部 {{items.length}}</button>
     <button v-for="(mark,k) in marks" :key="k" :aria-pressed="filter===k" @click="filter=k">
      <component :is="mark[2]"/>{{mark[0]}} {{count(k)}}
     </button>
    </div>
    <div v-if="expired" class="empty">JDK 目录已变化，请重新检查后预览报告。</div>
    <ul v-else-if="visible.length" class="findings">
     <li v-for="i in visible" :key="i.code">
      <div><strong>{{i.name}}</strong><code>{{i.code}}</code></div>
      <span :class="['pill',marks[i.level][1]]"><component :is="marks[i.level][2]"/>{{marks[i.level][0]}}</span>
      <div>{{i.detail}}<p v-if="i.advice">{{i.advice}}</p></div>
      <button v-if="i.page" class="text" @click="emit('go',i.page)">{{labels[i.page]}}<ArrowRight/></button>
     </li>
    </ul>
    <p v-else class="empty">没有符合筛选条件的项目。</p>
   </article>
   <p class="scope">报告包含全部检查项。{{result.fresh?'数据库结果仅指该包上次手动验证的结果，正式安装时将重新检查。':'主动停机和维护期间，部分检查会跳过。'}}</p>
  </template>
  <dialog ref="preview" class="report" aria-labelledby="report-title" @cancel="problem=''">
   <h2 id="report-title">脱敏报告预览</h2>
   <p>只保存下方文字，未包含主机名、路径、IP、账号、凭据或日志原文。</p>
   <pre tabindex="0">{{result?.text}}</pre>
   <div v-if="problem" class="problem" role="alert">{{problem}}</div>
   <div class="row end"><button class="btn" @click="problem='';preview.close()" :disabled="saving">关闭</button>
   <button class="btn primary" @click="save" :disabled="saving||expired"><Download/>另存为 TXT</button></div>
  </dialog>
 </div>
</template>
<style scoped>
.overview,.selectors,.jdk,h2{display:flex;align-items:center;gap:12px}
.overview{padding:20px 22px 16px}
.overview p{margin-top:5px}
.jdk{padding:0 22px 15px;font-size:13px;font-weight:550}
.jdk span{color:#915a0b;font-weight:400}
.jdk input{flex:1;min-width:0;font-weight:400}
.selectors{padding:10px 16px;gap:5px;border-block:1px solid var(--line);background:#fafbfd}
.selectors button{color:var(--muted);font-size:13px;padding:7px 10px;background:transparent}
.selectors button:hover,.selectors [aria-pressed=true]{color:var(--blue);background:#eaf1ff}
.selectors svg,.findings button svg{width:15px;height:15px}
.findings{margin:0;list-style:none;padding:0 22px}
.findings li{display:grid;grid-template-columns:minmax(120px,21%) 84px minmax(0,1fr) auto;align-items:center;gap:14px;min-height:68px;padding:12px 0;font-size:13px}
.findings li+li{border-top:1px solid var(--line)}
.findings strong{font-weight:600;font-size:14px}
.findings code{display:block;color:var(--muted);font-size:11px;margin-top:2px}
.findings .pill{justify-self:start;white-space:nowrap}
.findings p{margin-top:3px;font-size:12.5px}
.scope{margin-top:14px}
.report{width:min(680px,88vw)}
.report pre{font:13px/1.8 ui-monospace,Consolas,monospace;white-space:pre-wrap;overflow:auto;max-height:47vh;background:var(--bg);border-radius:8px;border:1px solid var(--line);padding:16px;user-select:text;-webkit-user-select:text}
@media(max-width:1020px){.findings li{gap:8px;grid-template-columns:126px 75px minmax(0,1fr) auto}.findings{padding:0 16px}.selectors{gap:2px}}
</style>
