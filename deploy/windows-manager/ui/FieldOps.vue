<script setup>
import {ref,computed,onMounted,onBeforeUnmount} from 'vue'
import {RefreshCw,ArrowRight,CheckCircle2,TriangleAlert,HeartPulse,ShieldCheck,DatabaseBackup,FilePlus2,ListChecks,Play,Clock3} from 'lucide-vue-next'
const live=!!__LIVE__
const props=defineProps(['api','page','state','root','readonly','dirty'])
const emit=defineEmits(['go','activity','record','refresh'])
const result=ref(''),error=ref(''),local=ref(false),archives=ref([]),incident=ref(null),sample=ref(null),exceptions=ref([]),stale=ref(false)
const modal=ref(),target=ref(null),op=ref(''),sha=ref('')
const unavailable=computed(()=>props.readonly||!props.state.installed||props.state.interrupted)
const labels={create:'立即备份',register:'登记外部备份',verify:'重新校验',drill:'恢复演练',recover:'单项恢复'}
const routes={home:'服务控制',diagnostics:'检查与诊断',deploy:'安装与部署',config:'配置管理'}
const serviceName=computed(()=>incident.value?.action==='MRR-Gateway'?'网关':'后端')
const titles={none:'尚未检查',unknown:'任务状态未知',stale:'快照已过期',busy:'仍有任务，暂缓停机',clear:'已核对的任务均空闲'}
const taskState=computed(()=>stale.value?'stale':sample.value?.state||'none')
const color=k=>({ok:'good',clear:'good',busy:'gold',none:'blue',fail:'bad'}[k]||'gold')
const actionName=k=>({restart:'重启 MRR',deploy:'部署新版本',stop:'停止 MRR'}[k]||k)
const message=e=>typeof e==='string'?e:'无法确认操作结果，请刷新并核实现场。'
const size=n=>n>1048576?(n/1048576).toFixed(1)+' MiB':Math.ceil(n/1024)+' KiB'
let expire
onBeforeUnmount(()=>clearTimeout(expire))
async function load(probe){
 const {api,root,page}=props
 if(page==='incident'){incident.value=null;incident.value=await api.incident(root);return}
 if(unavailable.value)return
 if(page==='archives'){archives.value=[];archives.value=await api.archives(root)||[];return}
 if(probe){
  clearTimeout(expire)
  sample.value=null;stale.value=false
  const start=Date.now()
  sample.value=await api.tasks(root)
  if(sample.value.state!=='unknown')expire=setTimeout(()=>stale.value=true,Math.max(0,30000-Date.now()+start))
  emit('record','检查任务',titles[sample.value.state],sample.value.state!=='unknown')
 }
 exceptions.value=null
 exceptions.value=await api.exceptions(root)||[]
}
async function reload(probe=false){
 if(local.value||props.dirty)return
 local.value=true;error.value='';result.value=''
 if(probe)emit('activity','正在只读核对任务')
 try{await load(probe)}catch(e){error.value=message(e)}
 finally{local.value=false;if(probe)emit('activity','')}
}
onMounted(()=>reload())
function ask(which,row=null){
 op.value=which;target.value=row;sha.value=''
 if(live&&['create','recover'].includes(which))return execute()
 modal.value.showModal()
}
async function execute(){
 if(local.value||unavailable.value||props.dirty)return
 modal.value?.close()
 const {api,root}=props,k=op.value,label=labels[k]
 local.value=true;error.value='';result.value='';emit('activity',label)
 try{
  const info=k==='recover'?await api.recover(root,incident.value.action):await api.action(root,k,target.value?.id||'',sha.value.trim())
  if(info!=='cancelled'){result.value=info;emit('record',label,info)}
 }catch(e){error.value=message(e);emit('record',label,error.value,false)}
 finally{
  try{await load(false)}catch(e){error.value+=' '+message(e)}
  emit('activity','');local.value=false
  if(live&&k==='recover')emit('refresh')
 }
}
</script>
<template>
<div class="fieldops">
 <p v-if="dirty" class="hint">请先载入已修改的安装目录。</p>
 <template v-else>
 <p v-if="error" class="hint danger" role="alert"><TriangleAlert/>{{error}}</p>
 <p v-if="result" class="hint good" role="status"><CheckCircle2/>{{result}}</p>
 <article v-if="page==='archives'&&!state.installed&&!readonly" class="decision">
  <div class="row"><span class="signal blue"><DatabaseBackup/></span>
   <div><h2>这台电脑可作为独立备份机</h2><p>无需安装 MRR 业务服务。准备 PostgreSQL 16 客户端工具和受限备份盘后，点击右上角「异机备份」。</p></div>
  </div>
 </article>
 <p v-else-if="unavailable&&page!=='incident'" class="hint">{{readonly?'请以管理员身份打开，才能读取受限记录。':'需先核实已安装实例和服务归属。'}}<button class="text" @click="emit('go','incident')">查看故障恢复<ArrowRight/></button></p>
 <template v-if="page==='incident'">
  <article class="decision" v-if="incident">
   <div class="row"><span :class="['signal',color(incident.level)]"><HeartPulse/></span>
    <div><h2>{{incident.title}}</h2><p>{{incident.advice}}</p></div>
    <span class="spacer"/>
    <button v-if="incident.action" class="btn primary" :disabled="unavailable||local" @click="ask('recover')"><Play/>仅启动{{serviceName}}</button>
    <button v-else class="btn" @click="emit('go',incident.route)">{{routes[incident.route]}}<ArrowRight/></button>
   </div>
  </article>
  <article>
   <h3>现场核对<span class="spacer"/><small>{{incident?.time}}</small><button class="text" :disabled="local" @click="reload()"><RefreshCw/>重新检查</button></h3>
   <div class="evidence">
    <div v-for="r in incident?.items" :key="r.name">
     <component :is="r.level==='ok'?CheckCircle2:TriangleAlert" :class="r.level==='ok'?'pass':'attention'"/>
     <div><strong>{{r.name}}</strong><p>{{r.detail}}</p></div>
    </div>
   </div>
  </article>
  <div class="row guide"><ShieldCheck/><p>仅处理已注册且已停止的单项服务。启动后核对健康、版本和维护响应，验收后手动恢复访问。</p><span class="spacer"/><button class="text" @click="emit('go','diagnostics')">检查与诊断<ArrowRight/></button></div>
 </template>
 <template v-else-if="!unavailable&&page==='tasks'">
  <article class="decision">
   <div class="row">
    <span :class="['signal',color(taskState)]"><ListChecks/></span>
    <div><h2>{{titles[taskState]}}</h2>
     <p v-if="sample && !stale">一键检查 · {{({IDLE:'本次采样空闲',PREFLIGHT:'预检中',RUNNING:'运行中',CANCELLING:'取消中，等待查询退出'})[sample.databaseCheck]||'状态未知，需独立核实'}}</p>
     <p>{{(!stale && sample?.reason)||({busy:'请等待任务结束，暂停的 OCR 也需处理。不要强制停止服务。',clear:'停机前会再次查询。仍需确认外部写入和计划任务已结束。',stale:'下方为历史结果，请重新核对后再判断。',none:'查询后台任务、一键检查和执行锁，结果在 30 秒内有效。'})[taskState]}}</p>
    </div><span class="spacer"/><button class="btn primary probe" :disabled="local" @click="reload(true)"><RefreshCw/>检查任务</button>
   </div>
  </article>
  <article v-if="sample?.items?.length">
   <h3>任务汇总<span class="spacer"/><small>{{sample.time}} · {{stale?'已过期':'只读快照'}}</small></h3>
   <table class="jobs"><thead><tr><th>任务类型</th><th>等待 / 暂停</th><th>执行中</th><th>最早记录</th><th>状态</th></tr></thead>
    <tbody><tr v-for="r in sample.items" :key="r.name">
     <td>{{r.name}}</td><td>{{r.queued}}</td><td>{{r.inFlight}}</td><td>{{r.oldest||'—'}}</td>
     <td><span :class="['pill',stale?'dim':r.queued+r.inFlight?'gold':'good']">{{stale?'已过期':r.queued+r.inFlight?'需等待':'空闲'}}</span></td>
    </tr></tbody>
   </table>
  </article>
  <article v-else class="directions"><h3>停机前怎么做</h3>
   <p>1　由数据库管理员（DBA）配置专用只读账号，点击「检查任务」。</p>
   <p>2　有活动任务时请等待或联系业务负责人，清空后再去服务控制操作。</p>
   <p>3　结果未知时先排查权限和连接。只有在获批维护窗口独立确认排空，才能在停机流程中二次确认并记录例外。</p>
  </article>
  <div class="row guide"><ShieldCheck/><p>只显示汇总。停机前还需人工核实未入库的工作和外部写入。</p><span class="spacer"/><button class="text" @click="emit('go','home')">服务控制<ArrowRight/></button></div>
  <article v-if="sample?.previous?.length"><h3><Clock3/>上次停机检查<small>仅供复查</small></h3>
   <table><tbody><tr v-for="r in sample.previous" :key="r.phase"><td>{{r.time}}</td><td>{{r.action}}</td><td>{{r.phase}}</td><td>{{titles[r.state]}}</td></tr></tbody></table>
  </article>
  <article><h3><Clock3/>人工排空例外<small>最近 20 次</small></h3>
   <p class="blank" v-if="!exceptions">例外记录未核实</p><p class="blank" v-else-if="!exceptions.length">未查到例外记录</p>
   <table v-else><tbody><tr v-for="x in exceptions" :key="x.time+x.action"><td>{{x.time}}</td><td>{{actionName(x.action)}}</td><td>管理员已人工确认</td></tr></tbody></table>
  </article>
 </template>

 <template v-else-if="!unavailable">
  <article class="decision"><div class="row"><span class="signal blue"><DatabaseBackup/></span>
   <div><h2>保护数据库</h2><p>已有院方备份可直接登记。需要新副本时，备份到本机受限目录。</p></div>
   <span class="spacer"/><button class="btn" :disabled="local" @click="ask('register')"><FilePlus2/>登记外部备份</button>
   <button class="btn primary" :disabled="local" @click="ask('create')"><DatabaseBackup/>立即备份</button>
  </div></article>
  <article>
   <h3>备份记录<small>最近 50 份</small><span class="spacer"/><button class="text" @click="reload()" :disabled="local"><RefreshCw/>刷新记录</button></h3>
   <div class="archive" v-for="a in archives" :key="a.id">
    <div><strong>{{a.time}}</strong> <span :class="['pill',a.external?'dim':'blue']">{{a.external?'外部':a.rolling?'滚动':a.automatic?'定时':'本机'}}</span>
     <p>{{size(a.size)}} · {{a.independent?'独立摘要已比对':'本地摘要'}}</p>
     <details v-if="a.hash"><summary>查看 SHA-256</summary><code>{{a.hash}}</code><p v-if="a.independentAt">独立核对 {{a.independentAt}}</p></details>
    </div>
    <div><span :class="['pill',a.problem?'bad':'good']">{{a.problem||'校验通过'}}</span><p>{{a.problem?'请重新核实':a.checked}}</p></div>
    <div><strong>{{a.external?'仅登记与校验':a.problem?'演练已锁定':a.drill?'演练通过':a.drillState==='running'?'演练结果待核实':a.drillState==='failed'?'演练未通过':'尚未通过演练'}}</strong><p>{{!a.external&&!a.problem&&(a.drill||a.attempted)||'—'}}</p></div>
    <div class="row"><button class="text" :disabled="local||!a.hash" @click="ask('verify',a)">重新校验</button>
     <button class="btn" :disabled="local||a.external||!!a.problem" @click="ask('drill',a)">恢复演练</button></div>
   </div>
   <p class="blank" v-if="!archives.length">{{error?'请核实访问权限及记录状态。':'还没有备份记录。可以立即备份，或登记院方提供的 .dump 文件。'}}</p>
  </article>
  <article class="directions"><h3><ShieldCheck/>怎样判断备份可用</h3>
   <p><b>重新校验</b>　核对 SHA-256 和归档目录。外部备份需重新选择原文件。</p>
   <p><b>恢复演练</b>　用本机备份新建独立临时空库，实际还原并检查病案表和迁移记录，结束后清理。</p>
   <p>数据库归档不含外部影像、配置和密钥。请另行备份并在院方受控介质保留副本。</p>
  </article>
 </template>
 </template>
 <dialog ref="modal" aria-labelledby="op-title">
  <h2 id="op-title">{{labels[op]}}</h2>
  <p v-if="op==='recover'">仅启动{{serviceName}}，核实健康和版本后保持维护。请先确认备份和迁移状态。</p>
  <p v-if="op==='drill'">仅向新建的隔离实例还原本机备份。请预留足够空间，确认归档来源可信。不会覆盖生产库。</p>
  <p v-if="op==='create'">模拟生成一份新的本机数据库备份并校验。</p>
  <p v-if="op==='register'||op==='verify'">{{op==='register'||target?.external?'请选择院方授权的 PostgreSQL 自定义格式 .dump 文件。仅记录摘要和核对结果。':'核对本机归档的摘要和目录。'}}</p>
  <label v-if="op==='register'||op==='verify'">可信 SHA-256（可选）<input v-model.trim="sha" placeholder="从独立可信渠道取得的 64 位摘要" autocomplete="off" aria-label="可信归档摘要"/></label>
  <p v-if="!live">本次仅使用演示数据，不访问真实数据库和归档。</p>
  <div class="row end"><button class="btn" @click="modal.close()">取消</button><button class="btn primary" :disabled="!!sha&&!/^[a-f\d]{64}$/i.test(sha)" @click="execute">{{live&&(op==='register'||target?.external)?'选择归档':'确认继续'}}</button></div>
 </dialog>
</div>
</template>
<style scoped>
.fieldops{display:grid;gap:16px;grid-template-columns:minmax(0,1fr)}
.fieldops .hint{margin:0}
.fieldops .good{background:#e8f7f1;color:#087652}
.fieldops .decision{padding:21px}
.decision .row{gap:13px}
.decision p,.archive p{margin-top:4px}
.signal{display:grid;place-items:center;border-radius:12px;height:44px;min-width:44px}
.signal svg{height:24px;width:24px}
h3 small{color:var(--muted);font-weight:400}
.evidence{display:grid;grid-template-columns:repeat(2,minmax(0,1fr))}
.evidence>div{padding:12px 21px;display:flex;align-items:start;gap:11px;border-bottom:1px solid var(--line)}
.evidence>div:nth-child(odd){border-right:1px solid var(--line)}
.evidence>div svg{margin-top:2px}
.evidence strong,.archive strong{font-size:13px;font-weight:600}
.pass,.guide>svg{color:#0a9067}
.attention{color:#bc7614}
.guide{padding:0 4px}
.jobs td{padding-block:8px;font-variant-numeric:tabular-nums}
.blank{padding:25px 20px;text-align:center}
.archive{display:grid;grid-template-columns:1.4fr 1fr 1fr auto;gap:12px;align-items:center;padding:16px 20px;border-top:1px solid var(--line)}
.archive p,.archive summary{font-size:12px}
.archive summary{cursor:pointer;margin-top:3px;color:var(--blue)}
.archive code{display:block;max-width:205px}
.archive .row{justify-content:end}
.directions p{padding:11px 21px 0}
.directions p:last-child{padding-bottom:17px}
.directions b{color:#334964}
dialog input{display:block;width:100%;padding:8px 12px;border:1px solid var(--line);margin:6px 0 16px}
@media(max-width:1040px){
 .fieldops .decision{padding:15px}
 .decision .row{gap:8px}
 .archive{padding:12px 15px;gap:8px;grid-template-columns:1.5fr 1fr 1fr auto}
 .archive>div:last-child{flex-direction:column}
 .jobs td,.jobs th{padding-inline:14px}
}
</style>
