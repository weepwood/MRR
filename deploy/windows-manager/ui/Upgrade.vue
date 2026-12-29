<script setup>
import {computed,ref,onMounted,watch} from 'vue'
import {FileArchive,ShieldCheck,ArrowRight,History,AlertTriangle,Check,Play,RefreshCw,FileCheck2} from 'lucide-vue-next'
const live=!!__LIVE__
const props=defineProps({state:Object,pkg:Object,error:String,blocked:Boolean,reason:String,allow:Boolean,canResume:Boolean,read:Function})
const emit=defineEmits(['choose','sample','submit','resume','go'])
const expected=ref(''),manual=ref(false),checked=ref([]),refused=ref(false),rows=ref([]),problem=ref('')
const phases=['复核环境','校验并解包','进入维护','排空与停服','切换版本','启动与健康检查','核实入口']
const tips=['请核实授权、可用空间和当前版本。','原服务未切换。重新取得可信包并核对摘要。','请先核对维护文件和网关实际响应。','核对服务状态与任务排空情况，确认安全后再操作。','核对 current、previous 与已落地的发布目录，勿直接覆盖。','核对后端健康、实际版本及数据库迁移状态。请保持维护，禁止自动回滚。','核对网关维护响应、健康与运行版本，验收前不要开放入口。']
const checks=[['window','已获维护授权，确认独占操作'],['backup','数据库和配置已有可恢复备份'],['migration','已核对实际迁移状态及兼容性']]
const names={ok:'升级完成',failed:'升级失败',running:'未确认结束',cancelled:'已取消',invalid:'记录异常'}
const latest=computed(()=>rows.value[0])
const match=computed(()=>!!props.pkg&&/^[0-9a-f]{64}$/i.test(expected.value.trim())&&expected.value.trim().toLowerCase()===props.pkg.hash)
const source=computed(()=>match.value||!expected.value.trim()&&manual.value&&!refused.value)
const awaitingReview=computed(()=>!!props.state.review?.state&&props.state.review.state!=='accepted')
const eligible=computed(()=>props.allow&&!props.state.pending&&!awaitingReview.value&&source.value&&checked.value.length===checks.length)
const blockedBy=computed(()=>props.state.pending?'请先重启并核实配置。':awaitingReview.value?'请先完成配置验收。':!props.allow?props.reason||'需使用兼容的更高版本。':!source.value?'请先核实离线包来源。':checked.value.length!==checks.length?'请完成升级前核对。':'升级后保持维护，验收后手动恢复访问。')
function reset(){expected.value='';manual.value=false;checked.value=[];refused.value=false}
watch(()=>props.pkg,reset)
async function reload(){
 if(props.blocked)return
 problem.value=''
 try{rows.value=await props.read()}catch(e){problem.value=typeof e==='string'?e:'无法读取升级记录'}
}
onMounted(reload)
defineExpose({reload})
function inspectDigest(){
 if(expected.value.trim())manual.value=false
 if(/^[0-9a-f]{64}$/i.test(expected.value.trim())&&!match.value)refused.value=true
}
function proceed(){
 if(!eligible.value)return
 emit('submit',{expected:expected.value.trim(),manual:manual.value?'yes':'no',version:props.state.version,commit:props.state.fullCommit,window:'yes',backup:'yes',migration:'yes'})
}
</script>
<template>
 <div class="upgrade">
  <article v-if="!pkg&&latest" class="outcome">
   <h3><component :is="latest.result==='ok'?ShieldCheck:AlertTriangle"/>{{names[latest.result]}}
    <span v-if="latest.target" class="pill" :class="latest.result==='ok'?'good':'gold'">v{{latest.from}} → v{{latest.target}}</span>
    <span class="spacer"/><small>{{latest.time}}</small>
   </h3>
   <ol v-if="latest.step" class="steps">
    <li v-for="(p,i) in phases" :key="p" :class="{done:i+1<latest.step||latest.result==='ok',issue:i+1===latest.step&&latest.result!=='ok'}"><b><Check v-if="i+1<latest.step||latest.result==='ok'"/><template v-else>{{i+1}}</template></b>{{p}}</li>
   </ol>
   <div class="bottom">
    <p v-if="latest.result==='ok'">{{state.paused?'入口保持维护。请核实版本、迁移和业务状态，验收后再开放访问。':'上次升级已完成，请以当前运行状态为准。'}}</p>
    <p v-else>{{latest.step?'最后记录在「'+phases[latest.step-1]+'」。'+tips[latest.step-1]:'记录无法核实，请检查本机受限目录。'}}</p>
    <button v-if="latest.result==='ok'&&state.paused&&state.version===latest.target" class="btn primary" :disabled="!canResume" @click="emit('resume')"><Play/>恢复访问</button>
    <button class="btn" v-else @click="emit('go','diagnostics')">运行巡检</button>
   </div>
  </article>
  <article v-if="!pkg&&!state.upgradeFault" class="deploy">
   <h3>版本升级<span class="pill blue">{{state.version?'当前 v'+state.version:'版本未核实'}}</span></h3>
   <div class="picker"><b><FileArchive/></b><h2>选择 Windows 完整离线包</h2>
    <p>先比较版本、配置结构及迁移范围。选择文件不会停服或执行包内程序。</p>
    <div class="row"><button class="btn primary" @click="emit('choose')"><ShieldCheck/>选择 ZIP 并校验</button><button v-if="!live" class="btn" @click="emit('sample')">使用演练包</button></div>
   </div>
   <div v-if="error" class="hint danger"><AlertTriangle/>{{error}}</div>
  </article>
  <template v-else-if="pkg">
   <article>
    <h3><FileCheck2/>{{pkg.name}}<span class="pill" :class="pkg.real?'good':'blue'">{{pkg.real?'包内校验通过':'演练包'}}</span>
     <span class="spacer"/><button class="text" @click="emit('choose')">重新选择 ZIP</button>
    </h3>
    <div class="versions">
     <div><small>当前版本</small><strong>v{{state.version||'未核实'}}</strong><code>{{state.commit}}</code></div>
     <ArrowRight/>
     <div><small>目标版本</small><strong>v{{pkg.version}}</strong><code>{{pkg.commit?.slice(0,8)}}</code></div>
    </div>
    <div class="metadata"><div v-for="(v,i) in [state,pkg]" :key="i">配置结构 {{v.schema??'待核实'}}<span>迁移范围</span><code>{{v.database||'待核实'}}</code></div></div>
    <p class="summary-note">{{pkg.real?pkg.files+' 个文件 · '+(pkg.size/1048576).toFixed(1)+' MiB · ':''}}{{pkg.manager}}。迁移范围来自发布清单，未直连数据库。</p>
    <details v-if="pkg.real"><summary>完整提交号</summary><p>当前 <code>{{state.fullCommit}}</code><br/>目标 <code>{{pkg.commit}}</code></p></details>
   </article>
   <article>
    <h3>升级前核对<span class="spacer"/><small>已确认 {{checked.length}} / 3</small></h3>
    <div class="review">
     <div class="digest"><strong>本机 SHA-256</strong><code>{{pkg.hash}}</code></div>
     <div class="digest"><label for="expected">可信摘要</label><input id="expected" spellcheck="false" autocomplete="off" v-model="expected" @input="inspectDigest" placeholder="粘贴来自独立可信渠道的 64 位 SHA-256"/>
      <span v-if="match" class="pill good">摘要一致</span>
      <button v-if="!live&&!pkg.real&&!match" class="text" @click="expected=pkg.hash;manual=false">填入演练摘要</button>
     </div>
     <p v-if="!match&&(expected.trim()||refused)" role="alert" class="mismatch">摘要格式错误或不匹配。请重新核实来源和文件，禁止升级。</p>
     <label v-else-if="!expected.trim()" class="exception"><input type="checkbox" v-model="manual"/>无法取得独立摘要，改为人工核验并二次确认</label>
     <div class="prechecks"><label v-for="[key,name] of checks" :key="key"><input type="checkbox" v-model="checked" :value="key"/>{{name}}</label></div>
    </div>
    <div class="bottom"><p :class="{mismatch:!allow}">{{blockedBy}}</p><button class="btn primary" :disabled="!eligible" @click="proceed">{{live?'一键部署':'模拟部署'}}<ArrowRight/></button></div>
   </article>
  </template>
  <article v-if="!blocked">
   <h3><History/>升级记录<span class="spacer"/><small>最近 30 条</small><button class="icon" aria-label="刷新升级记录" @click="reload"><RefreshCw/></button></h3>
   <p v-if="problem||!rows.length" class="no-history">{{problem||'暂无本机升级记录'}}</p>
   <table v-else><thead><tr><th>时间</th><th>版本</th><th>来源核对</th><th>最后阶段</th><th>结果</th></tr></thead>
    <tbody><tr v-for="r of rows" :key="r.id"><td class="numeric">{{r.time}}</td><td>{{r.target?r.from+' → '+r.target:'—'}}</td><td>{{r.target?r.manual?'人工核验':'摘要一致':'—'}}</td><td>{{phases[r.step-1]||'—'}}</td><td><span class="pill" :class="r.result==='ok'?'good':'gold'">{{names[r.result]}}</span></td></tr></tbody></table>
  </article>
 </div>
</template>
<style scoped>
.upgrade{display:grid;gap:15px}
article{min-width:0}
h3{overflow-wrap:anywhere}
h3>svg,.versions>svg{color:var(--blue)}
small,.summary-note,.versions code{color:var(--muted)}
.versions,.metadata{display:grid;grid-template-columns:1fr 30px 1fr;align-items:center;gap:12px;margin:16px 22px 5px}
.versions>div,.metadata>div,.digest,.review label,.steps{display:flex;gap:10px;align-items:center}
.versions strong{font-size:22px;letter-spacing:-.4px}
.versions>div:last-child strong{color:var(--blue)}
.versions code{background:#f2f5fa;padding:2px 6px;border-radius:5px}
.metadata{font-size:12px;margin-top:0;color:#475e7d}
.metadata>div{flex-wrap:wrap;gap:3px 10px}
.metadata div:last-child{grid-column:3}
.metadata span{border-left:1px solid var(--line);padding-left:10px}
.metadata code{font-size:11px}
details{margin:0 22px 12px;font-size:12px;color:var(--blue)}summary{cursor:pointer}
.summary-note,.no-history{margin:12px 22px 16px}
.review{padding:14px 22px;display:grid;gap:12px;font-size:13px}
.digest label,.digest strong{min-width:96px;font-weight:550}
.digest input{flex:1;font-family:monospace}
.digest code{overflow-wrap:anywhere}
input[type=checkbox]{accent-color:var(--blue);height:16px;width:16px;margin:0;flex-shrink:0}
.exception{color:#8a5611}
.mismatch{color:#b23744}
.prechecks{border-top:1px solid var(--line);padding-top:12px;display:flex;flex-wrap:wrap;gap:9px 23px}
.review label{gap:7px}
.steps{list-style:none;padding:5px 17px;margin:16px 0;gap:5px}
.steps li{flex:1;text-align:center;display:grid;justify-items:center;gap:9px;font-size:12px;color:var(--muted);position:relative}
.steps li:not(:first-child):before{content:"";height:2px;width:calc(100% - 37px);background:var(--line);position:absolute;left:calc(-50% + 16px);top:13px}
.steps b{display:grid;place-items:center;background:#eef3fa;border-radius:50%;width:28px;height:28px}
.done b{color:#08785f;background:#e1f7ef}
.issue b,.issue{color:#b23744!important}
.issue b{background:#fff1f0}
@media(max-width:1060px){.metadata code{width:100%}.versions,.metadata{gap:4px}.prechecks{gap:8px 18px}.upgrade td,.upgrade th{padding:9px}}
</style>
