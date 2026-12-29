<script setup>
import {computed,ref,watch,onMounted,onBeforeUnmount} from 'vue'
import {ArrowLeft,ArrowRight,RefreshCw,Clock3,CheckCircle2,TriangleAlert,Monitor,DatabaseBackup,BellRing,MinusCircle,Play} from 'lucide-vue-next'
import {dailyMode,peerMode,clientExample,days,scheduleLabel} from './plans'
const live=!!__LIVE__
const props=defineProps(['page','root','limited','changed','api','installed'])
const emit=defineEmits(['go','activity','record'])
const peer=computed(()=>props.page==='client')
const mode=computed(()=>peer.value?peerMode:dailyMode)
const target=computed(()=>peer.value?'':props.root)
const forbidden=computed(()=>props.limited||!peer.value&&(props.changed||!props.installed))
const plan=ref({}),clock=ref('02:00'),address=ref(live?'':clientExample),sample=ref(null)
const busy=ref(false),loaded=ref(false),error=ref(''),info=ref(''),dialog=ref(),pending=ref('')
const proof=computed(()=>sample.value||plan.value.enabled&&plan.value.sample)
const validTime=computed(()=>/^([01]\d|2[0-3]):[0-5]\d$/.test(clock.value))
const weekday=ref(7),rolling=ref(false),quantity=ref('4')
const locked=computed(()=>busy.value||!!plan.value.enabled)
const validKeep=computed(()=>!rolling.value||/^(?:[1-9]|[1-4][0-9]|5[0-2])$/.test(quantity.value))
const keep=computed(()=>rolling.value&&validKeep.value?Number(quantity.value):0)
const startable=computed(()=>loaded.value&&(peer.value?sample.value?.ok:validTime.value&&validKeep.value))
const cap=computed(()=>plan.value.capacity)
const gib=n=>(n/2**30).toFixed(1)+' GiB'
const required=computed(()=>cap.value?.database?cap.value.database+2**30:0)
const summary=computed(()=>scheduleLabel(weekday.value,clock.value)+' · '+(keep.value?'保留最近 '+keep.value+' 份':'不自动删除'))
function loadRule(next){
 if(next.clock) {
  clock.value=next.clock;weekday.value=next.weekday||0
  rolling.value=!!next.keep;quantity.value=String(next.keep||4)
 }
}
const title=computed(()=>peer.value?'客户端检测':'定时备份')
const actions={enable:peer.value?'启用异机提醒':'启用定时备份',disable:'停用计划',ack:'确认收到',accept:'确认恢复',test:'测试提醒',simulate:'模拟执行一次',outage:'模拟连续故障',recover:'模拟恢复'}
const severity=computed(()=>plan.value.warning||plan.value.enabled&&(plan.value.alarm||plan.value.status==='failed'))
let sequence=0,timer
async function sync(silent=false){
 if(forbidden.value||busy.value||dialog.value?.open)return
 const n=++sequence
 if(!silent){error.value='';info.value=''}
 try{
  const next=await props.api.read(mode.value,target.value)
  if(n!==sequence)return
  if(plan.value.revision!==next.revision)sample.value=null
  plan.value=next
  if(next.enabled&&peer.value)address.value=next.address
  if(!peer.value&&next.enabled)loadRule(next)
  loaded.value=true
 }catch(e){
  if(n===sequence){error.value=typeof e==='string'?e:'计划暂时无法读取，请刷新。';loaded.value=false}
 }
}
watch([forbidden,target],()=>{
 sequence++;loaded.value=false;plan.value={};sample.value=null;error.value='';info.value=''
 clock.value='02:00';weekday.value=7;rolling.value=false;quantity.value='4'
 sync()
},{immediate:true})
onMounted(()=>{if(live)timer=setInterval(()=>{if(!document.hidden)sync(true)},30000)})
onBeforeUnmount(()=>{sequence++;clearInterval(timer)})
async function execute(op){
 if(forbidden.value||busy.value||op==='enable'&&!startable.value)return
 sequence++;error.value='';info.value='';busy.value=true
 const label=op==='probe'?'检测院内访问':actions[op]
 emit('activity',label)
 try{
  if(op==='probe'){
   sample.value=null
   sample.value=await props.api.check(address.value.trim())
   emit('record',label,sample.value.ok?'入口与启动脚本检查通过':'访问检查未通过',sample.value.ok)
   return
  }
  const result=await props.api.change(mode.value,op,target.value,plan.value.revision||'',peer.value?address.value.trim():JSON.stringify({clock:clock.value,weekday:weekday.value,keep:keep.value}))
  plan.value={capacity:cap.value,...result};loaded.value=true;sample.value=null
  if(result.enabled&&peer.value)address.value=result.address
  if(op==='test')info.value=live?'已请求测试提醒，请在已解锁的管理员桌面确认，稍后刷新记录。':'模拟测试提醒已收到。'
  if(op==='disable')info.value='计划已停用，原有记录保留。'
  emit('record',title,label,true)
 }catch(e){
  error.value=typeof e==='string'?e:'操作未完成，请刷新核对此电脑上的计划。'
  if(op!=='probe'&&!error.value.includes('取消')){
   loaded.value=false
   sample.value=null
  }
 }finally{busy.value=false;emit('activity','');if(!loaded.value)await sync(true)}
}
function act(op){
 if(live||['simulate','outage','recover'].includes(op))return execute(op)
 pending.value=op;dialog.value.showModal()
}
function confirm(){
 dialog.value.close();execute(pending.value)
}
</script>
<template>
<section class="planPanel">
 <div class="heading">
  <button class="btn back icon" v-if="!peer" aria-label="返回备份" @click="emit('go','archives')"><ArrowLeft/></button>
  <h1>{{title}}</h1>
  <span v-if="!live">本地演练 · 无实际写入或联网</span>
  <button class="btn" :disabled="forbidden||busy" @click="sync()"><RefreshCw/>刷新</button>
 </div>
 <div v-if="forbidden" class="hint">{{limited?'请使用左下角「以管理员身份打开」后操作。':'请先载入已安装的实例。'}}</div>
 <div v-if="error" role="alert" class="problem">{{error}}</div>
 <div v-if="info" role="status" class="hint result">{{info}}</div>
 <template v-if="!forbidden">
 <article class="planSummary">
  <h3><component :is="peer?Monitor:DatabaseBackup"/>{{peer?'从这台电脑检查 MRR':'自动备份数据库'}}
   <span class="pill" :class="!loaded||!plan.enabled?'dim':severity?'gold':'good'">{{!loaded?'待核实':!plan.enabled?'未启用':severity?'需处理':'已启用'}}</span>
  </h3>
  <div class="inner">
   <p>{{peer?'在另一台常开的 Windows 电脑上输入院内首页网址。无需安装业务服务，也不用输入账号。':'按服务器本地时间执行。关窗或无人登录时仍会备份，完成后自动校验。'}}</p>
   <div class="inputs" v-if="peer">
    <label for="entryURL">院内网址</label>
    <input id="entryURL" v-model="address" :readonly="plan.enabled" :disabled="busy" autocomplete="off" spellcheck="false" placeholder="例如 http://192.168.20.15:8080" @input="sample=null;error=''" @keydown.enter.prevent="execute('probe')"/>
    <button class="btn" :class="{primary:!sample?.ok&&!plan.enabled}" :disabled="!address.trim()||busy" @click="execute('probe')"><Play/>立即检测</button>
   </div>
   <template v-if="!peer">
    <div class="ruleLine">
     <b>备份频率</b>
     <div class="dayGroup" role="group" aria-label="备份频率">
      <button v-for="(day,i) in days" :key="day" :aria-pressed="i===weekday" :disabled="locked" @click="weekday=i">{{day}}</button>
     </div>
    </div>
    <div class="ruleLine">
     <label for="backupTime">执行时间</label>
     <input id="backupTime" v-model="clock" :disabled="busy" :readonly="plan.enabled" maxlength="5" placeholder="02:00" :aria-invalid="!validTime"/>
     <span :class="{negative:!validTime}">{{validTime?'服务器本地时间':'按 24 小时制填写，例如 02:00'}}</span>
    </div>
    <div class="ruleLine policy">
     <b>保留策略</b>
     <label class="roll"><input id="rolling" type="checkbox" v-model="rolling" :disabled="locked"/>滚动保留</label>
     <template v-if="rolling">
      <span>最近</span>
      <input id="copies" aria-label="保留份数" v-model="quantity" :disabled="locked" inputmode="numeric" maxlength="3" :aria-invalid="!validKeep"/>
      <span :class="{negative:!validKeep}">{{validKeep?'份':'请填 1 至 52 份'}}</span>
     </template>
     <span v-else>不自动删除备份</span>
    </div>
    <div class="spaceBox">
     <div v-if="cap" class="spaceStats">
      <div><span>磁盘可用{{live?'':' · 示例'}}</span><strong>{{gib(cap.free)}}</strong></div>
      <div><span>下次预计需空闲</span><strong :class="{negative:required>cap.free}">{{required?gib(required):'待首次备份'}}</strong></div>
      <div v-if="keep"><span>{{keep}} 份预计占用</span><strong>{{cap.size?gib(keep*cap.size):'待首次备份'}}</strong></div>
     </div>
     <p v-if="cap?.size">按最近本机归档 {{gib(cap.size)}} 估算。下次备份需另留数据库估算大小加 1 GiB。{{required>cap.free?'预计空间不足，请先扩容。':''}}</p>
     <p>{{rolling?'新备份校验通过后，才会永久清理同一数据库超出的旧滚动备份。手动、外部和旧版备份保留。':'所有备份都会保留。请定期检查磁盘并另存异机副本。'}}</p>
     <p v-if="keep===1" class="negative">仅保留一份将无法回到更早的滚动备份，请先准备异机副本。</p>
    </div>
    <div class="links">
     <button class="text more" @click="emit('go','archives')">查看备份与恢复演练<ArrowRight/></button>
     <button v-if="!plan.enabled" class="btn primary" :disabled="!startable" @click="act('enable')"><Clock3/>启用定时备份</button>
    </div>
   </template>
   <p v-else>仅访问已确认的院内地址，不跟随跳转。检测通过后 5 分钟内可启用提醒。测试账号登录和实际调阅仍需人工验证。</p>
  </div>
  <div v-if="plan.enabled" class="bottom">
   <div><strong>{{plan.warning||plan.message}}</strong>
    <p v-if="peer">最近自动检查 {{plan.last||'等待首轮'}} · {{plan.failures||0}} 次连续失败</p>
    <p v-else>下次计划 {{plan.next}} · 最近成功 {{plan.success||'尚未成功执行'}}</p>
   </div>
   <button class="btn" :disabled="!loaded" @click="act('disable')">停用计划</button>
  </div>
 </article>
 <div class="note cadence" v-if="!peer&&weekday">仅每周备份可能损失近一周的新增数据。原有 24 小时提醒可在「容量与备份 → 授权与规则」单独调整。</div>
 <article v-if="peer&&proof" class="checklist">
  <h3><component :is="proof.ok?CheckCircle2:TriangleAlert" :class="proof.ok?'positive':'negative'"/>{{proof.ok?'网页访问检查通过':'访问检查未通过'}}<small>{{sample?'本次手动检测':'最近检测'}} · {{proof.time}} · {{proof.millis}} ms</small></h3>
  <div class="check" v-for="s of proof.steps" :key="s.name">
   <b>{{s.name}}</b><span>{{s.detail}}</span><span class="pill" :class="s.level==='ok'?'good':s.level==='fail'?'bad':'dim'">{{s.level==='ok'?'通过':s.level==='fail'?'异常':'未检查'}}</span>
  </div>
 </article>
 <article v-if="peer" class="reminders">
  <div class="inner split">
   <div><strong><BellRing/>异机故障提醒</strong><p>每 5 分钟检查一次，连续 3 次失败后在本机提醒。恢复后连续 2 次通过，再由你验收。</p></div>
   <button v-if="!plan.enabled" class="btn primary" :disabled="!startable" @click="act('enable')">启用异机提醒</button>
   <button v-else class="btn" :disabled="!loaded" @click="act('test')">测试提醒</button>
  </div>
  <div class="bottom" v-if="plan.enabled&&plan.alarm">
   <span>{{plan.ack?'已收到，已停止重复弹窗':'故障尚未确认收到'}}</span>
   <span class="spacer"/><button v-if="!plan.ack" class="btn" :disabled="!loaded" @click="act('ack')">确认收到</button>
   <button class="btn primary" v-if="plan.passes>=2" :disabled="!loaded||!!plan.warning" @click="act('accept')">确认恢复</button>
  </div>
 </article>
 <article v-if="plan.enabled&&!live">
  <div class="inner split"><span>演练快捷操作</span>
   <button v-if="!peer" class="btn" @click="act('simulate')">模拟执行一次</button>
   <template v-else><span class="spacer"/><button class="btn" :disabled="plan.alarm&&plan.passes<2" @click="act('outage')">模拟连续故障</button>
    <button class="btn" :disabled="!plan.alarm||plan.passes>=2" @click="act('recover')">模拟恢复</button></template>
  </div>
 </article>
 <article v-if="plan.history?.length">
  <h3>最近记录</h3>
  <div v-for="(h,i) in plan.history" :key="i" class="log"><time>{{h.time}}</time><span>{{h.note}}</span></div>
 </article>
 <div class="note" v-if="peer">提醒只发送给这台电脑上已解锁的管理员。请保持电脑开机、不休眠。若观察电脑也断电，将无法提醒。</div>
 <div class="note" v-else>首次启用前，请让数据库管理员准备 PostgreSQL 16 工具和专用账号，先手动备份一次。修改计划请先停用，再重新启用。</div>
 </template>
 <dialog ref="dialog" aria-labelledby="planQuestion">
  <h2 id="planQuestion">{{actions[pending]}}演练</h2>
  <p>{{peer?'模拟客户端检查与本机提醒，不访问实际网址。':pending==='disable'?'停用演练计划，已有记录保留。':'模拟'+summary+'。仅使用示例数据，不会创建或删除真实文件。'}}</p>
  <div class="row end"><button class="btn" @click="dialog.close()">取消</button><button class="btn primary" @click="confirm">确认演练</button></div>
 </dialog>
</section>
</template>
<style scoped>
article{margin-bottom:14px}
h3>svg{color:var(--blue)}
.inner{padding:18px 22px}
.split,.inputs,.check,.log,.inner strong{display:flex;align-items:center;gap:12px}
.split{justify-content:space-between}
.split p{margin-top:4px}
.inputs{margin:15px 0}
.inputs label,.check b{font-weight:550}
.inputs input{min-width:0;color:#1b3352;flex:1;height:39px;font-size:14px}
#backupTime{max-width:95px;text-align:center;font-size:17px;font-variant-numeric:tabular-nums}
.inputs span,.note,.log,.check,small{color:var(--muted);font-size:13px}
.ruleLine,.dayGroup,.roll,.links,.spaceStats{display:flex;align-items:center;gap:10px}
.ruleLine{margin-top:16px;min-height:36px}
.ruleLine>b,.ruleLine>label:first-child{min-width:80px;font-weight:550}
.ruleLine span,.spaceStats span{font-size:13px;color:var(--muted)}
.dayGroup{gap:6px;flex:1;max-width:548px}
.dayGroup button{height:35px;flex:1;border:1px solid var(--line);border-radius:7px;background:white;color:#425979;font-size:14px;white-space:nowrap}
.dayGroup button[aria-pressed="true"]{border-color:var(--blue);background:#edf3ff;color:#184bcc;font-weight:600;opacity:1}
.dayGroup button:hover:enabled{border-color:var(--blue)}
.dayGroup button:first-child{margin-right:9px}
.ruleLine input:not([type=checkbox]){height:36px;min-width:0;text-align:center;color:#1b3352}
#copies{width:64px;font-size:16px}
.ruleLine input[aria-invalid=true]{border-color:#b54234}
.ruleLine span.negative{color:#a55b10}
.roll{gap:7px;font-weight:500;cursor:pointer}
.roll input{width:16px;height:16px;accent-color:var(--blue)}
.spaceBox{margin:15px 0 13px;background:#f5f8fc;border-radius:9px;padding:12px 15px}
.spaceStats{margin-bottom:8px;gap:0}
.spaceStats div{flex:1}
.spaceStats div+div{border-left:1px solid #dbe4f1;padding-left:22px}
.spaceStats strong{font-size:19px;margin-top:2px;font-variant-numeric:tabular-nums}
.spaceBox p{font-size:13px;line-height:1.65}
.links{justify-content:space-between;min-height:28px}
.cadence{padding-bottom:12px}
.bottom{background:#f7faff}
.bottom p{margin-top:4px}
.check,.log{border-top:1px solid var(--line);padding:11px 22px}
.check:first-of-type,.log:first-of-type{border:0}
.check b{width:105px;color:#243954;flex-shrink:0}
.check .pill,small{margin-left:auto;white-space:nowrap}
.log time{min-width:155px;font-variant-numeric:tabular-nums}
.positive{color:#08785f}.negative{color:#a55b10}
.note{padding:0 4px 18px}
@media(max-width:980px){.check b{width:85px}.inner{padding:14px 16px}.bottom{padding:12px 16px}}
</style>
