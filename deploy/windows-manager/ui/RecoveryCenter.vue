<script setup>
import {ref,computed,onMounted,watch,nextTick} from 'vue'
import {TriangleAlert,ArrowLeft,ArrowRight,Clock3,ShieldCheck,DatabaseBackup,FolderClock,Check,RefreshCw,History,Stethoscope,Info,CircleCheck,CalendarDays} from 'lucide-vue-next'
import DBHealth from './DBHealth.vue'
import MenuSelect from './MenuSelect.vue'
import {stamp,parseTime,gb,recoveryAPI} from './recovery'
const live=!!__LIVE__
const props=defineProps(['view','root','scenario','locked','local'])
const emit=defineEmits(['go','activity','record'])
const api=recoveryAPI(props.root,props.scenario)
const state=ref({}),day=ref(''),clock=ref(''),drive=ref(''),health=ref(),backup=ref()
const step=ref(0),busy=ref(false),error=ref(''),plan=ref(),result=ref(),checks=ref([false,false,false])
const hasDB=computed(()=>props.view==='health')
const options=computed(()=>(state.value.drives||[]).map(value=>({value,label:value+' 盘'})))
const windows=computed(()=>(state.value.windows||[]).filter(w=>!w.problem&&w.from<=w.until))
const target=computed(()=>parseTime(day.value,clock.value))
const preferred=ref('')
const chosen=computed(()=>{
 const candidates=windows.value.filter(w=>w.from<=target.value&&w.until>=target.value)
 return candidates.find(w=>w.id===preferred.value)||candidates[0]
})
function selectCopy(w){
 preferred.value=w.id
 if(w.from>target.value||w.until<target.value)jump(w.until)
 error.value=''
}
const latest=computed(()=>Math.max(0,...windows.value.map(w=>w.until)))
const tip=computed(()=>state.value.block||(!windows.value.length?state.value.windows?.[0]?.problem||'缺少已完成的物理全量和相应连续日志。单库导出不能按时间回放。'
 :!target.value?'请输入正确的服务器日期和时分秒。':!chosen.value?'目标超出候选范围或经过日志缺口，请重选时间。'
 :!drive.value?'没有可用的本机固定 NTFS 盘。':!live&&props.scenario==='lost'&&target.value>parseTime('2026-12-29','14:32:10')?'此时误删已发生，请往前调整。':''))
const start=computed(()=>{const d=new Date(target.value*1000);d.setMinutes(0,0,0);return d.getTime()/1000})
const zone=computed(()=>{
 const offset=-new Date((target.value||Date.now()/1000)*1000).getTimezoneOffset()
 return 'UTC'+(offset<0?'−':'+')+String(Math.floor(Math.abs(offset)/60)).padStart(2,'0')+':'+String(Math.abs(offset)%60).padStart(2,'0')
})
const labels=['核对实例、业务版本和所需记录','核对关联信息与影像文件','核对目标时间之后的新增和修改']
const jump=t=>{const s=stamp(t);day.value=s.slice(0,10);clock.value=s.slice(11)}
const pos=t=>Math.max(0,Math.min(100,100*(t-start.value)/3600))
function page(n){step.value=n;nextTick(()=>document.querySelector('main')?.scrollTo(0,0))}
async function task(label,fn){
 if(props.locked||busy.value)return
 busy.value=true;error.value='';emit('activity',label)
 try{await fn()}catch(e){error.value=typeof e==='string'?e:'未能完成操作，请核实备份和本机权限。';emit('record',label,error.value,false)}
 finally{busy.value=false;emit('activity','')}
}
async function read(){
 preferred.value='';state.value={};health.value=null;backup.value=null;plan.value=null;result.value=null;page(0)
 await task(hasDB.value?'只读检查本机数据库':'读取本机备份和日志提交时间',async()=>{
  if(hasDB.value){
   health.value=await api.health()
   backup.value=await props.local.read().catch(()=>null)
  }else{
   state.value=await api.times()
   const d=state.value.drives||[]
   drive.value=d.includes(state.value.recommended)?state.value.recommended:d.find(x=>x!=='C')||d[0]||''
   if(latest.value)jump(!live&&props.scenario==='lost'?parseTime('2026-12-29','14:31:10'):latest.value)
  }
 })
}
onMounted(read)
watch(()=>props.locked,v=>{if(v){health.value=null;plan.value=null;state.value={};result.value=null;page(0)}else read()})
watch([day,clock,drive],()=>{plan.value=null;error.value='';checks.value=[false,false,false]})
function preflight(){
 if(tip.value||!chosen.value)return
 task('检查全量与日志，较大备份需要更长时间',async()=>{
  plan.value=await api.check(chosen.value.id,target.value,drive.value);page(1)
 })
}
const confirmBox=ref()
async function recover(){
 confirmBox.value.close()
 if(!plan.value?.token||tip.value)return
 const key=plan.value.token;plan.value=null;page(2)
 await task('隔离恢复中，请勿关闭管理器',async()=>{
  const x=await api.recover(key)
  if(!x?.stopped||!x?.verified)throw '未核实暂停和停止状态，请先核查现场。'
  result.value=x;checks.value=[false,false,false];page(3)
  emit('record','按时间隔离恢复','临时库已核实并停止，未切换',true)
 })
 if(error.value){state.value={};page(0)}
}
function accept(){
 if(!checks.value.every(Boolean))return
 task('登记隔离副本验收',async()=>{
  await api.accept(result.value.id,[...checks.value]);result.value.accepted=true
  emit('record','隔离副本验收','已登记，未写入正式数据库',true)
 })
}
</script>
<template>
<section class="landing restoreFlow">
 <div class="heading"><h1>{{hasDB?'数据库健康诊断':'按时间恢复'}}</h1>
  <button class="btn" v-if="!hasDB" @click="emit('go','health')"><Stethoscope/>数据库诊断</button>
  <button class="btn" v-if="step===0" :disabled="locked||busy" @click="read"><RefreshCw/>重新检查</button>
 </div>
 <p v-if="!live" class="demoOnly">本机演练 · {{hasDB?'只显示模拟结果，不连接实际数据库。':'使用虚构的备份组，示例误删时间为 12-29 14:32:10。'}}</p>
 <div class="hint" v-if="locked">请用管理员身份载入已安装的本机 MRR 目录。</div>
 <template v-else>
  <div v-if="error" role="alert" class="problem">{{error}}<button v-if="!hasDB" class="text" @click="read">重新读取备份</button></div>
  <DBHealth v-if="hasDB&&health" :h="health" :backup="backup" :scenario="scenario" @go="emit('go',$event)"/>
  <button v-else-if="hasDB&&error" class="btn" @click="emit('go','single')">核对数据库配置</button>
  <template v-if="!hasDB">
   <div class="progressSteps"><div v-for="(label,i) in ['选择时间','检查条件','隔离恢复','核验结果']" :key="label" :class="{now:i<=step}" :aria-current="step===i?'step':null"><b><Check v-if="step>i"/><template v-else>{{i+1}}</template></b>{{label}}</div></div>
   <template v-if="step===0&&!busy">
    <div v-if="state.last?.id" class="hint">上次任务 · {{state.last.stage}}<span class="spacer"/>
     <button class="text" v-if="state.last.verified&&state.last.stopped" @click="result=state.last;checks=[false,false,false];page(3)">查看结果</button></div>
    <article v-if="windows.length">
     <h3>希望回到什么时候？<small>服务器时间 · {{zone}}</small></h3>
     <div class="pad">
      <div class="fields"><CalendarDays/><input v-model.trim="day" aria-label="目标日期" placeholder="YYYY-MM-DD" maxlength="10"/><Clock3/><input v-model.trim="clock" aria-label="目标时间" placeholder="HH:MM:SS" maxlength="8"/><b>之前</b>
       <span class="spacer"/><button class="text" @click="jump(latest)">最近候选时间</button></div>
      <div class="quick"><button v-for="n in [1,5]" :key="n" :disabled="!target" @click="jump(target-n*60)">往前 {{n}} 分钟</button><button v-if="!live&&scenario==='lost'" @click="jump(parseTime('2026-12-29','14:31:10'))">误删前 1 分钟</button></div>
      <div class="ruler" v-if="target"><div class="bar">
       <i v-for="w in windows" :key="w.id" :style="{left:pos(w.from)+'%',width:(pos(w.until)-pos(w.from))+'%'}"></i>
       <input type="range" aria-label="在本小时内调整时间" :aria-valuetext="clock" :min="start" :max="start+3599" :value="target" @input="jump(+$event.target.value)"/>
       <span v-for="i in [0,1,2,3,4]" :key="i" :style="{left:i*25+'%'}">{{stamp(start+i*900).slice(11,16)}}</span>
      </div></div>
      <div class="explain"><Info/>{{tip||'蓝色为候选范围。只回放所选时间之前的提交，实际能否到达需在临时库验证。'}}</div>
     </div>
    </article>
    <div v-else-if="!error" class="hint"><TriangleAlert/>{{tip}}<span class="spacer"/><button class="text" @click="emit('go','localVault')">本机备份计划</button></div>
    <div class="foot" v-if="windows.length"><span>恢复盘</span><MenuSelect label="恢复盘" :width="124" v-model="drive" :options="options"/><span class="spacer"/><button class="btn primary" @click="preflight" :disabled="!!tip||!!error">检查恢复条件<ArrowRight/></button></div>
    <article class="copyList" v-if="state.windows?.length"><h3>备份与候选时间范围<small>优先选用能覆盖目标时间的最近一次全量</small></h3>
     <div class="interval" v-for="w in state.windows" :key="w.id" :class="{picked:chosen?.id===w.id}">
      <DatabaseBackup/><section><b>{{gb(w.size)}} · {{w.legacy?'旧版备份，按首个可证实的提交缩小范围':'本机全量'}}{{w.gap?' · 后续缺段':''}}</b>
       <p>{{w.problem||stamp(w.from)+' 至 '+stamp(w.until)}}</p></section><span class="spacer"/>
      <button v-if="!w.problem" class="text" :aria-pressed="chosen?.id===w.id" @click="selectCopy(w)">{{chosen?.id===w.id?'已选用':'选用此备份'}}</button>
     </div>
    </article>
    <details><summary>只有一条扫描记录不见了？</summary><p>先核对筛选条件、权限、记录是否已停用和影像是否存在。不要直接改数据库标记。确认误删后先选早 1 至 5 分钟的时间试恢复。</p></details>
   </template>
   <template v-if="step===1&&plan">
    <article><h3>恢复前检查<small>{{stamp(target)}} 之前 · {{zone}}</small></h3>
     <div class="interval"><DatabaseBackup/><section><b>物理全量 · {{gb(chosen.size)}}</b><p>已检查清单和目标范围，执行时再次核对文件。</p></section></div>
     <div class="interval"><FolderClock/><section><b>配套日志 · {{plan.segments}} 段</b><p>恢复到临时目录后核实能否到达目标。不会修改业务入口。</p></section></div>
     <div class="interval"><ShieldCheck/><section><b>{{drive}} 盘可用 {{gb(plan.free)}} · 预计需要 {{gb(plan.need)}}</b><p>{{plan.token?'含解压、回放及余量。请在低峰操作。':'空间不足，请返回选择另一块盘。'}}</p></section></div>
     <div v-if="drive===state.source||drive===state.archive" class="interval"><TriangleAlert/><section><b>恢复盘与{{drive===state.source?'正式数据库':'备份'}}共用分区</b><p>恢复会占用大量空间，建议优先选择其他健康磁盘。请先核实磁盘和可用空间。</p></section></div>
    </article>
    <div class="foot"><button class="btn" @click="plan=null;page(0)"><ArrowLeft/>重选时间或磁盘</button><span class="spacer"/><button class="btn primary" :disabled="!plan.token" @click="confirmBox.showModal()"><History/>一键恢复到临时库</button></div>
   </template>
   <template v-if="step===3&&result">
    <article><h3><CircleCheck/>临时库已只读核实并停止</h3><div class="pad">
     <p>目标 {{result.target}} 之前　·　最后回放的事务 {{result.last}}</p>
     <p v-if="live">隔离副本保留在 <code>{{result.drive}}:\MRR-IsolatedRecovery\trial-{{result.id}}</code>。该目录含敏感数据，请按院内规定保管。</p>
     <div class="explain">已核实集群身份、业务表、只读状态和回放暂停。未查询病案内容。请在隔离环境另行核实所需记录，勿直接覆盖正式库。</div>
     <p v-if="!live&&scenario==='lost'">示例比对 · 临时库找到了误删记录 A，没有后续新增记录 B。建议保留正式库，核实后仅补回所需记录。</p>
     <p v-if="result.accepted">已登记人工验收，未执行切换或数据补回。</p>
     <label v-else v-for="(s,i) in labels" :key="s"><input type="checkbox" v-model="checks[i]"/>{{s}}</label>
    </div></article>
    <div class="foot"><button class="btn" @click="read">返回时间选择</button><span class="spacer"/>
     <button v-if="!result.accepted" class="btn primary" :disabled="!checks.every(Boolean)" @click="accept">登记人工验收</button></div>
   </template>
  </template>
 </template>
 <dialog ref="confirmBox" aria-label="确认隔离恢复"><h2>恢复到独立临时库？</h2><p>{{stamp(target)}} 之前 · {{zone}}，{{drive}} 盘。</p>
  <p>如有磁盘读写故障，请取消并先保全原盘。按整个数据库集群回放。仅允许本机专用账号核实，随后停止并保留副本。正式库、影像和访问入口保持原样。</p>
  <div class="row end"><button class="btn" @click="confirmBox.close()">取消</button><button class="btn primary" @click="recover">{{live?'确认隔离恢复':'开始演练'}}</button></div>
 </dialog>
</section>
</template>
<style scoped>
.restoreFlow .demoOnly{font-size:13px;color:#526b94;margin:-7px 0 14px}
.restoreFlow .fields,.quick,.foot,.interval,.progressSteps,.progressSteps>div,.explain,label{display:flex;align-items:center;gap:11px}
.progressSteps{margin:0 4px 20px;gap:13px}
.progressSteps>div{color:var(--muted);font-size:13px;white-space:nowrap}
.progressSteps>div:not(:last-child){flex:1}
.progressSteps>div:not(:last-child):after{content:'';height:1px;flex:1;background:#d3dfed}
.progressSteps b{width:25px;height:25px;border-radius:50%;display:grid;place-items:center;background:#e5ebf4}
.progressSteps .now{color:var(--blue);font-weight:650}
.now b{background:var(--blue);color:white}
.pad{padding:19px 22px}
.fields input{width:140px;height:40px;font-size:15px}
.fields input:nth-of-type(2){width:114px}
.fields svg,.interval svg{color:#54749a}
.quick,.explain,.foot,label{margin-top:15px}
.quick button{height:28px;color:#31598e;font-size:12px;padding:0 10px;border:1px solid #d4e2fb;background:#f5f8ff}
.ruler{padding:26px 20px 28px}
.bar{position:relative;height:8px;background:repeating-linear-gradient(-45deg,#e1e6ee,#e1e6ee 3px,#eef2f8 3px,#eef2f8 6px);border-radius:5px}
.bar i,.bar input,.bar span{position:absolute}
.bar i{background:#5284e6;height:100%;border-radius:6px}
.bar input{appearance:none;-webkit-appearance:none;width:calc(100% + 20px);height:28px;margin:0;left:-10px;top:-10px;padding:0;border:0;cursor:pointer;background:transparent}
.bar input::-webkit-slider-thumb{-webkit-appearance:none;width:20px;height:20px;border-radius:50%;background:var(--blue);box-shadow:0 0 0 1px #386be8;border:3px solid white}
.bar span{transform:translateX(-50%);top:14px;color:var(--muted);font-size:12px}
.interval{padding:15px 21px;font-size:13px}
.interval+.interval{border-top:1px solid var(--line)}
.copyList{margin-top:16px}
.picked{background:#f5f9ff}
.explain{background:#f1f6ff;color:#36557f;font-size:13px;line-height:1.7;padding:10px 13px;border-radius:8px}
.foot :deep(.menuTrigger){width:110px}
summary{cursor:pointer;color:#345d98;font-size:13px;margin-top:16px}
label{font-size:13px}
label input{height:16px;width:16px;margin:0;accent-color:var(--blue)}
.pad>p+p,.pad .explain+p,details p{margin-top:10px}
h3 small{color:var(--muted)}
@media(max-height:700px){.pad,.interval{padding:11px 18px}.progressSteps{margin-bottom:12px}.ruler{padding:18px 18px 24px}.quick,.explain,.foot{margin-top:10px}}
</style>
