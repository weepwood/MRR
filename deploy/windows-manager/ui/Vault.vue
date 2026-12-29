<script setup>
import {computed,ref,onMounted,onBeforeUnmount} from 'vue'
import {ArrowLeft,ArrowRight,RefreshCw,HardDrive,Server,DatabaseBackup,RadioTower,ShieldCheck,TriangleAlert,Play,FolderPlus,CheckCircle2} from 'lucide-vue-next'
import {defaults} from './vault'
import {days,scheduleLabel} from './plans'
const props=defineProps(['api','limited','local'])
const emit=defineEmits(['go','activity','record'])
const live=!!__LIVE__
const state=ref({}),form=ref(defaults()),retain=ref(false),quantity=ref('2')
const error=ref(''),info=ref(''),busy=ref(false),loaded=ref(false),checked=ref(''),modal=ref(),pending=ref('')
const caption=computed(()=>props.local?'本机物理备份':'异机备份')
const folder=computed(()=>props.local?'MRR-LocalVault':'MRR-Vault')
const spec=computed(()=>({...form.value,keep:retain.value?Number(quantity.value):0}))
const validDrive=computed(()=>/^[C-Z]$/.test(form.value.drive))
const valid=computed(()=>{
 const {host,database,port,clock}=form.value
 return validDrive.value&&(props.local?host==='127.0.0.1':/^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(host)&&host.split('.').length===4&&host.split('.').every(x=>/^(0|[1-9]\d{0,2})$/.test(x)&&Number(x)<256))&&/^[1-9]\d{0,4}$/.test(port)&&Number(port)<65536&&/^[a-zA-Z_][a-zA-Z_0-9]{0,62}$/.test(database)&&/^([01]\d|2[0-3]):[0-5]\d$/.test(clock)&&(!retain.value||/^[2-8]$/.test(quantity.value))
})
const verified=computed(()=>valid.value&&checked.value===JSON.stringify(spec.value))
const problem=computed(()=>state.value.warning||state.value.problem)
const latest=computed(()=>state.value.copies?.[0])
const protectedNow=computed(()=>!problem.value&&state.value.stream&&state.value.covered&&latest.value)
const size=n=>n==null?'—':(n/2**30).toFixed(1)+' GiB'
const frequency=computed(()=>scheduleLabel(form.value.weekday,form.value.clock))
const keepText=computed(()=>spec.value.keep?'最近 '+spec.value.keep+' 份':'全部保留')
const names={prepare:'准备目录',check:'检查连接',enable:'启用异机备份',full:'立即全量备份',disable:'停用计划',gap:'模拟中断',resume:'模拟重连'}
let timer,seq=0
function set(v,init=false){
 state.value=v
 if((v.enabled||init)&&v.spec?.drive){
  form.value={...v.spec};retain.value=!!v.spec.keep;quantity.value=String(v.spec.keep||2)
 }
}
async function read(silent=false){
 if(busy.value||props.limited||modal.value?.open)return
 const current=++seq
 try{
  const r=await props.api.read()
  if(current!==seq)return
  set(r,!loaded.value)
  loaded.value=true
  if(!silent){error.value='';info.value='';checked.value=''}
 }catch(e){
  if(current!==seq)return
  loaded.value=false;checked.value=''
  error.value=typeof e==='string'?e:'无法核对备份状态，请刷新。'
 }
}
onMounted(()=>{read();if(live)timer=setInterval(()=>{if(!document.hidden&&state.value.enabled)read(true)},20000)})
onBeforeUnmount(()=>{seq++;clearInterval(timer)})
function choose(op){
 if(!live&&['disable','enable','full'].includes(op)){pending.value=op;modal.value.showModal();return}
 execute(op)
}
async function execute(op){
 if(props.limited||!loaded.value||busy.value||op==='enable'&&!verified.value)return
 modal.value?.close()
 busy.value=true;seq++;error.value='';info.value=''
 emit('activity',names[op])
 try{
  const input=op==='prepare'?{...defaults(),drive:form.value.drive}:spec.value
  const r=await props.api.run(op,state.value.id||'',input)
  set(r)
  checked.value=r.ready?JSON.stringify(input):''
  if(op==='prepare')info.value='目录已就绪。请 DBA 放好凭据文件和根证书，再检查连接。'
  if(op==='full')info.value=live?'已请求全量备份，请等待后台任务接收并核验。':'补做全量已完成，清单与归档核对通过。'
  if(op==='disable')info.value='已撤销授权，原备份组全部保留。'
  emit('record',caption.value,names[op],true)
 }catch(e){
  checked.value=''
  error.value=typeof e==='string'?e:'操作未完成，请核实计划和权限。'
 }finally{
  busy.value=false;emit('activity','')
 }
}
</script>

<template>
<section class="vault">
 <div class="heading">
  <button class="btn back icon" aria-label="返回备份" @click="emit('go','archives')"><ArrowLeft/></button>
  <h1>{{caption}}</h1>
  <span v-if="!live">本地演练 · 示例数据，不连接数据库</span>
  <button class="btn" :disabled="busy||limited" @click="read()"><RefreshCw/>刷新</button>
 </div>
 <div v-if="limited" class="hint">请以管理员身份载入正确的本机目录。</div>
 <div v-if="error" class="problem" role="alert">{{error}}</div>
 <div v-if="info" class="hint result" role="status">{{info}}</div>
 <template v-if="loaded&&!limited">
  <template v-if="state.enabled">
   <article class="vaultSummary">
    <div class="vtop">
     <div class="statusIcon" :class="{warn:problem,pending:!problem&&!protectedNow}"><component :is="problem?TriangleAlert:protectedNow?ShieldCheck:RefreshCw"/></div>
     <div><h2>{{problem?'备份需要检查':state.running?'正在接收全量备份':protectedNow?caption+'运行中':'等待首次备份'}}</h2>
      <p>{{state.beat?'最近检查 '+state.beat:'等待首次心跳'}} · {{frequency}} 全量备份</p>
     </div>
     <button class="btn primary" :disabled="busy||!state.stream||state.running" @click="choose('full')"><DatabaseBackup/>立即全量备份</button>
    </div>
    <div class="route">
     <div><Server/><div><small>数据库服务器</small><b>{{form.host}}:{{form.port}}</b></div></div>
     <div class="to"><ArrowRight/></div>
     <div><HardDrive/><div><small>本机备份目录</small><b>{{form.drive}}:\{{folder}}</b></div></div>
     <div class="free"><small>磁盘可用</small><b>{{size(state.free)}}</b></div>
    </div>
    <div class="issue" v-if="state.warning">{{state.warning}}</div>
    <div class="issue" v-if="state.problem">{{state.problem}}</div>
   </article>
   <article>
    <h3><DatabaseBackup/>每周全量<span class="pill" :class="latest?'good':'gold'">{{state.running?'进行中':latest?'已有校验记录':'等待首份'}}</span></h3>
    <div class="vlineup" v-for="(copy,i) of (state.copies||[]).slice(0,3)" :key="copy.id">
     <span>{{copy.time}}</span><span>{{size(copy.bytes)}}</span><span>gzip 压缩</span><span><CheckCircle2/>{{i?'已校验':'最新全量'}}</span>
    </div>
    <p class="vnote">{{state.running?'正在接收压缩全量并核验清单':state.problem?'请核实上次全量操作':latest?'最近全量已校验':'等待首份全量'}} · {{keepText}}<template v-if="state.next"> · 下次 {{state.next}}</template></p>
   </article>
   <article>
    <h3><RadioTower/>持续日志归档 <small>WAL</small><span class="pill" :class="state.stream&&state.covered?'good':'gold'">{{state.stream?(state.covered?'接收中':'待核实连续性'):'未确认接收'}}</span></h3>
    <div class="wal">
     <div><b>{{state.segments||0}} 个已完成日志段</b><p>接收全量之后的更改。已完成的连续日志段可用于恢复，最后一个未写完的日志段不计入。</p></div>
     <div><small>接收延迟量</small><b>{{state.stream?(state.lag?Math.ceil(state.lag/1024)+' KiB':'0 字节'):'待核实'}}</b></div>
    </div>
   </article>
   <div class="vfoot"><button v-if="!live" class="btn" @click="choose(state.stream?'gap':'resume')">{{state.stream?'模拟中断':'模拟重连'}}</button><p>更改计划需先停用。旧组会保留，不会继续轮换。</p><button class="btn" @click="choose('disable')">停用计划</button></div>
  </template>
  <template v-else>
   <article v-if="local&&!state.attached" class="connectLocal">
    <h3><ShieldCheck/>接入已有 MRR 数据库</h3>
    <div class="formArea"><p>先检查正在使用的数据库并配置专用账号。无需重新安装，不改动现有数据。</p>
    <button class="btn primary" @click="emit('go','single')">数据库管理<ArrowRight/></button></div>
   </article>
   <template v-else>
   <article>
    <h3><HardDrive/>{{local?'本机数据库与备份位置':'在独立备份机上设置'}}<span class="pill dim">未启用</span></h3>
    <div class="formArea">
     <p v-if="local">当前 MRR · <b>{{form.database}}</b> · {{form.host}}:{{form.port}}　使用已保存的本机连接</p>
     <p v-else>用另一台常开的 Windows 电脑接收整个 PostgreSQL 16 集群。首次立即全量，以后每周全量，同时持续接收日志。</p>
     <div v-if="!local" class="grid">
      <label>数据库服务器 IP<input id="vaultHost" autocomplete="off" placeholder="例如 192.168.20.15" v-model.trim="form.host"/></label>
      <label>端口<input id="vaultPort" inputmode="numeric" v-model.trim="form.port"/></label>
      <label>MRR 数据库名<input id="vaultDB" v-model.trim="form.database"/></label>
     </div>
     <div class="policy">
      <b>本机备份盘</b>
      <input id="vaultDrive" aria-label="盘符" maxlength="1" :value="form.drive" @input="form.drive=$event.target.value.toUpperCase()"/>
      <span>:\{{folder}}</span>
      <button v-if="!local" class="btn" :disabled="!validDrive" @click="choose('prepare')"><FolderPlus/>准备目录</button>
     </div>
     <p v-if="local">{{verified&&state.storageNote?state.storageNote:'请使用独立加密盘，检查时会自动准备目录。不同盘符也可能属于同一块硬盘。'}}</p>
     <p v-else>请用已加密的固定盘。首次准备目录后，由 DBA 放入 replica.pgpass 与 root.crt。无需在界面填写口令。</p>
    </div>
   </article>
   <article>
    <h3><DatabaseBackup/>备份计划</h3>
    <div class="formArea">
     <div class="weekday"><button v-for="(day,i) of days.slice(1)" :key="day" :aria-pressed="form.weekday===i+1" @click="form.weekday=i+1">{{day}}</button>
      <input id="vaultTime" v-model="form.clock" maxlength="5" aria-label="全量时间"/></div>
     <div class="policy">
      <label><input type="checkbox" v-model="retain" id="vaultRetain"/>滚动保留</label>
      <template v-if="retain"><input id="vaultCount" v-model="quantity" inputmode="numeric" maxlength="1" aria-label="全量份数"/><span>份全量及配套日志（2 至 8 份）</span></template>
      <span v-else>保留全部备份及日志</span>
     </div>
     <p>全量和日志均压缩保存。建议保留 2 份。仅在核实剩余全量和日志连续后清理过期备份。</p>
     <p v-if="!valid" class="invalid">{{local?'请核对盘符、时间和保留份数。':'请核对内网 IP、端口、库名、盘符、时间和保留份数。'}}</p>
     <div class="buttons">
      <div><strong>{{verified?'连接与权限检查通过':'先检查连接，再确认启用'}}</strong><p>{{verified?'本机可用 '+size(state.free)+' · 数据库约 '+size(state.databaseBytes):'仅用于已授权的 MRR 专用集群。'}}</p></div>
      <button class="btn" :class="{primary:!verified}" :disabled="!valid" @click="choose('check')">检查连接</button>
      <button class="btn primary" v-if="verified" @click="choose('enable')"><Play/>启用{{caption}}</button>
     </div>
    </div>
   </article>
   </template>
  </template>
 </template>
 <dialog ref="modal" aria-labelledby="vaultQuestion"><h2 id="vaultQuestion">{{names[pending]}}演练</h2>
  <p>{{pending==='disable'?'演练停止接收，保留旧组。':frequency+' · '+keepText+'。模拟整库接收和日志归档，不修改真实文件。'}}</p>
  <div class="row end"><button class="btn" @click="modal.close()">取消</button><button class="btn primary" @click="execute(pending)">确认演练</button></div>
 </dialog>
</section>
</template>
<style scoped>
article{margin-bottom:14px}
h3 .pill,.vtop button,.free,.buttons div,.vfoot .btn:last-child{margin-left:auto}
h3 small,small,.policy span{color:var(--muted)}
.vtop,.route,.route>div,.vlineup span,.wal,.policy,.policy label,.weekday,.buttons,.vfoot{display:flex;align-items:center;gap:12px}
.vtop{padding:20px 22px}
.vtop p,.wal p,.buttons p{margin-top:4px}
.statusIcon{background:#e5f7ef;color:#08785f;width:42px;height:42px;display:grid;place-items:center;border-radius:12px}
.statusIcon.pending{background:#edf3ff;color:var(--blue)}
.statusIcon.warn,.issue{color:#a55b10;background:#fff5e4}
.statusIcon svg{width:23px;height:23px}
.route{padding:14px 22px;flex-wrap:wrap;background:#f5f8fe;gap:20px}
.route svg{color:var(--blue);width:21px;height:21px}
.route .free{display:block}.route .to svg{color:#8fa4c4}
.route b,.wal b{display:block;margin-top:3px;font-size:14px;font-variant-numeric:tabular-nums}
.issue{padding:11px 22px;font-size:14px}
.vlineup{display:grid;grid-template-columns:1.35fr .82fr .82fr .85fr;padding:12px 22px;font-size:14px;border-bottom:1px solid var(--line);font-variant-numeric:tabular-nums}
.vlineup span:last-child{color:#08785f;gap:6px;justify-content:end}
.vnote{padding:11px 22px}.wal{justify-content:space-between;padding:12px 22px 16px}
.wal>div:last-child{text-align:right;min-width:95px}
.formArea{padding:16px 22px}
.grid{display:grid;grid-template-columns:2fr 1fr 1.6fr;gap:16px;margin:14px 0}
label,.policy b{font-size:14px;font-weight:550}
input:not([type=checkbox]){width:100%;height:37px;min-width:0;font-size:15px;color:#1b3352}
.grid input{display:block;margin-top:6px}
.policy{margin:13px 0 6px}
.policy input:not([type=checkbox]){width:55px;text-align:center}
.policy label{gap:8px;cursor:pointer}
.policy input[type=checkbox]{width:16px;height:16px;accent-color:var(--blue)}
.policy span{font-size:13px}
.weekday{gap:6px}
.weekday button{flex:1;height:36px;border:1px solid var(--line);font-size:14px;color:#425979}
.weekday button[aria-pressed=true]{background:#edf3ff;color:#184bcc;border-color:#255fe4}
.weekday input:not([type=checkbox]){width:84px;text-align:center;margin-left:9px}
.buttons{border-top:1px solid var(--line);margin-top:15px;padding-top:14px}
.buttons div{margin:0 auto 0 0}
.invalid{color:#a55b10;margin-top:8px}
@media(max-width:980px){.formArea,.vtop,.route{padding:14px 16px}.route{gap:12px}.vtop h2{font-size:18px}.weekday button{padding:0 5px}}
</style>
