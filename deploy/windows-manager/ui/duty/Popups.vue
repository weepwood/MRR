<script setup>
import {inject,computed,watch,ref,nextTick} from 'vue'
import {X,ChevronRight,RadioTower,LockKeyhole,Monitor,BellRing} from 'lucide-vue-next'
const {data:d,props,open,mode,target,locked,loading,message,go,show,execute,stateOf,tone}=inject('duty')
const live=!!__LIVE__
const dlg=ref(),rules=ref({}),confirm=ref(false),report=ref(null),viewer=ref('online'),saved=ref(false)
const a=computed(()=>d.value.alarms?.find(x=>x.id===target.value))
const code=computed(()=>a.value?.code||target.value)
const p=computed(()=>d.value.probes?.find(x=>x.id===code.value))
const related=computed(()=>open.value.find(x=>x.code===code.value))
const image=computed(()=>code.value.startsWith('ba0'))
const next=computed(()=>{
 if(image.value)return ['核实节点服务、路由和端口。连通后请业务人员抽查该来源的影像调阅。','scan','业务巡检']
 if(code.value.startsWith('disk-'))return ['请核实卷用途、留存责任和扩容方案。不要直接清理日志、影像或归档。','storage','容量与备份']
 return ({
  monitor:['检查计划任务、受限目录和系统时间，等待新心跳。手动巡检不能替代后台心跳。','watch','后台值守'],
  db:['请 DBA 核对已保存目标、专用只读角色和授权，再复核主库、版本及业务表。','config','配置管理'],
  ocr:['核实队列暂停原因，另行抽检识别效果。','tasks','业务任务'],
  export:['核实暂存目录和运行账号权限。目录存在不代表可写。','config','配置管理'],
  backup:['请 DBA 核实归档时间，完成本机备份和校验。','archives','数据库备份'],
  drill:['在隔离空库演练并核实结果。不得覆盖生产库。','archives','数据库备份']
 })[code.value]||['核实服务归属、端口、版本与维护状态，保留维护直至人工验收。','incident','故障恢复']
})
function close(){if(!loading.value)mode.value=''}
async function takeOver(){
 const id=a.value.id
 if(await execute('takeover',id+'|'+a.value.owner))show('alarm',id)
}
async function action(op,finish=false){
 if(await execute(op,target.value,rules.value)&&finish)close()
}
watch(mode,async m=>{
 if(!m){dlg.value?.close();return}
 confirm.value=false;rules.value={...d.value.rules};report.value=null;saved.value=false
 viewer.value=target.value||'online'
 await nextTick()
 if(!dlg.value.open)dlg.value.showModal()
 dlg.value.scrollTop=0
 if(m==='report'){
  loading.value=true
  try{report.value=await props.api.preview(props.root)}
  catch{message.value='交接预览失败，请核实实例、权限并重试。'}
  finally{loading.value=false}
 }
})
async function save(){
 loading.value=true
 try{saved.value=await window.go.main.Desktop.SaveReport(report.value.id);message.value=saved.value?'已另存为 TXT。':'已取消保存。'}
 catch{message.value='保存失败，请重新预览并选择未占用的本机文件名。'}
 finally{loading.value=false}
}
</script>
<template>
 <dialog ref="dlg" aria-labelledby="duty-title" :class="{wide:mode==='alarm'}" @cancel.prevent="close">
  <button aria-label="关闭窗口" class="icon close" :disabled="loading" @click="close"><X/></button>
  <template v-if="mode==='rules'||mode==='enable'">
   <h2 id="duty-title">{{mode==='enable'?'启用后台值守':'授权与规则'}}</h2>
   <p v-if="mode==='enable'">固定当前 EXE 到 Program Files 受保护目录。以 SYSTEM 注册巡检和提醒两个可见任务，关窗或无人登录时继续巡检。</p>
   <p v-else>同一授权用于立即巡检和后台采集。目标变更后需重新授权。保存后请重新巡检。</p>
   <div class="rule"><b>巡检间隔 · 超过两个周期标记过期</b><div class="choices"><button class="chip" v-for="n in [5,10,15]" :key="n" :aria-pressed="rules.minutes===n" @click="rules.minutes=n">{{n}} 分钟</button></div></div>
   <label class="related"><input type="checkbox" v-model="rules.images"/><div><b>授权已保存的影像节点</b><p>仅检查 BA01 至 BA03 的 TCP 连接，不发起调阅。</p></div></label>
   <label class="related"><input type="checkbox" v-model="rules.database"/><div><b>授权已保存的数据库</b><p>仅用 mrr_ops_read 核实主库、版本、业务表和任务汇总。</p></div></label>
   <label class="confirm"><input type="checkbox" v-model="rules.limits"/><div><b>院方确认启用以下三项提醒</b><p>磁盘余量低于 15%，可信备份超过 {{rules.weekly?'7 天 2 小时':'24 小时'}}，隔离演练超过 30 天。未勾选时只显示数据。</p></div></label>
   <label v-if="rules.limits" class="related"><input type="checkbox" v-model="rules.weekly"/><div><b>按周备份提醒</b><p>改为 7 天 2 小时，留出补跑时间。改回每日备份时请取消勾选。</p></div></label>
   <p v-if="!live" class="caption">Mac 演练不会登记任务、读取医院配置或连接网络。</p>
  </template>
  <template v-else-if="mode==='takeover'&&a">
   <h2 id="duty-title">确认接手告警</h2>
   <p>接手后将保留交接双方身份。原复查结果作废，接班人须重新检查并确认实际效果。</p>
   <dl class="detail"><dt>告警对象</dt><dd>{{a.name}}</dd><dt>原认领人</dt><dd>{{a.owner}}</dd><dt>接班人</dt><dd>{{d.current}}</dd></dl>
   <label class="confirm"><input type="checkbox" v-model="confirm"/>我已核对交接对象，确认接手此项告警。</label>
  </template>
  <template v-else-if="mode==='disable'">
   <h2 id="duty-title">停用后台值守</h2><p>移除本实例的两项计划任务，保留本机记录和未结告警。关闭窗口后将没有巡检和提醒，请先安排人工值守。</p>
  </template>
  <template v-else-if="mode==='report'">
   <h2 id="duty-title">交接预览</h2><p>只导出脱敏摘要。操作人和证据详情仅供本机管理员查阅。</p>
   <pre v-if="report">{{report.text}}</pre>
  </template>
  <template v-else-if="mode==='test'">
   <h2 id="duty-title">测试本机提醒</h2><p>任务将向已解锁的本机管理员会话发送通用提示。锁屏、断开或无人登录时保留待接收状态。再次登录后请确认收到并查看测试结果。</p>
   <dl class="detail"><dt>提醒任务</dt><dd>{{d.signal}}</dd><dt>上次测试</dt><dd>{{d.test}}</dd></dl>
  </template>
  <template v-else-if="!live&&mode==='exercise'">
   <h2 id="duty-title">关窗演练</h2><p>模拟管理器关闭后，后台任务如何在不同会话状态下送达提醒。</p>
   <div class="choices"><button v-for="[id,name] in [['online','已解锁'],['locked','锁屏或断开'],['out','无人登录']]" class="chip" :key="id" :aria-pressed="viewer===id" @click="viewer=id">{{name}}</button></div>
   <div class="desk">
    <div class="deskhead"><RadioTower/>主窗口已关闭 · 每 {{d.rules.minutes}} 分钟采集<span class="grow"/><i/>模拟</div>
    <div v-if="d.test==='已展示，未确认'&&viewer==='online'" class="popup">
     <div class="line"><BellRing/>MRR · 本机提醒</div><b>有待确认的运维提醒</b><p>请打开管理器核对。</p>
     <button class="btn primary" :disabled="locked" @click="action('confirmTest')">确认收到</button>
    </div>
    <div v-else class="centered">
     <Monitor v-if="viewer==='online'"/><LockKeyhole v-else/>
     <b>{{d.test}}</b>
     <span>{{viewer==='online'?'会话已解锁且具备管理员权限':'继续采集，保留未读，当前不弹窗'}}</span>
     <button v-if="!['等待接收','已展示，未确认'].includes(d.test)" class="btn primary" :disabled="locked" @click="action('test')">模拟产生提醒</button>
     <button v-else-if="viewer!=='online'" class="btn primary" @click="viewer='online'">模拟管理员登录并解锁</button>
     <button v-else class="btn primary" :disabled="locked" @click="action('present')">展示本机提醒</button>
    </div>
   </div>
  </template>
  <template v-else-if="mode==='alarm'&&a||mode==='probe'">
   <h2 id="duty-title">{{mode==='alarm'?a.name:p?.name||'检查详情'}} <span v-if="a" class="tag" :class="tone(a)">{{stateOf(a)}}</span></h2>
   <div class="steps" v-if="a"><span v-for="([name,done],i) in [['收到',a.ack],['认领',a.owner],['复查',a.verified],['验收',a.closed]]" :key="i" :class="{done:done}"><b>{{done?'✓':i+1}}</b>{{name}}</span></div>
   <dl class="detail">
    <template v-if="a">
     <dt>告警依据</dt><dd>{{a.evidence}} · 累计 {{a.hits}} 次</dd>
     <dt>首次告警</dt><dd>{{a.first}}</dd><dt>最近异常</dt><dd>{{a.last}}</dd>
     <dt>收到提醒</dt><dd>{{a.ack||'尚未确认'}}</dd><dt>认领人</dt><dd>{{a.owner||'待认领'}}</dd>
     <dt v-if="a.verified">复查通过</dt><dd v-if="a.verified">{{a.verified}}</dd>
     <dt v-if="a.closed">验收时间</dt><dd v-if="a.closed">{{a.closed}}</dd>
    </template>
    <template v-if="p"><dt>{{d.stale?'历史证据':'最近采集'}}</dt><dd>{{p.state}} · {{p.note}}</dd>
     <dt>采集时间</dt><dd>{{d.last}}</dd></template>
   </dl>
   <h4>现场核对方法</h4><p>{{next[0]}}</p>
   <div class="related line">
    <button class="link" @click="go(next[1],next[1]==='config'?p?.key:'')">{{next[2]}}<ChevronRight/></button>
    <button v-if="p?.key&&next[1]!=='config'" class="link" @click="go('config',p.key)">查看关联配置<ChevronRight/></button>
    <button class="link" v-if="mode==='probe'&&related" @click="show('alarm',related.id)">查看告警<ChevronRight/></button>
    <button class="link" v-if="p&&['未授权','未设规则'].includes(p.state)" @click="show('rules')">授权与规则<ChevronRight/></button>
    <template v-if="a&&!a.closed">
     <button class="link" v-if="image&&!d.silenced" :disabled="locked" @click="action('mute')">节点维护 30 分钟</button>
     <button class="link" v-if="d.silenced===a.id" :disabled="locked" @click="action('unmute')">结束维护 · {{d.until.slice(-8)}}</button>
     <button class="link" v-if="!live&&!a.fixed&&!a.verified" :disabled="locked" @click="action('repair')">模拟处置完成</button>
    </template>
   </div>
   <label class="confirm" v-if="a&&!a.closed&&a.verified&&a.owner===d.current&&!d.stale"><input type="checkbox" v-model="confirm"/>已核实业务恢复效果，本次只关闭该告警，不会恢复网关访问或代替配置验收。</label>
   <p v-else-if="a&&!a.closed" class="caption">{{a.needsCheck?'接手前的证据已失效，请接班人重新检查。':'收到或认领会停止重复弹窗，复查通过后请认领人确认恢复。'}}</p>
  </template>
  <div class="banner" v-if="message" role="status">{{message}}</div>
  <div class="end">
   <button class="btn" :disabled="loading" @click="close">关闭</button>
   <button v-if="['test','enable','disable','rules'].includes(mode)" class="btn primary" :disabled="locked" @click="action(mode,true)">{{({test:'发送测试提醒',enable:'确认启用',disable:'确认停用',rules:'保存授权与规则'})[mode]}}</button>
   <button class="btn primary" v-if="mode==='takeover'" :disabled="locked||!confirm" @click="takeOver">确认接手</button>
   <button v-if="mode==='report'" class="btn primary" :disabled="locked||!report||saved" @click="save">另存为 TXT</button>
   <template v-if="mode==='alarm'&&a&&!a.closed">
    <button class="btn" v-if="!a.ack" :disabled="locked" @click="action('ack')">已收到</button>
    <button class="btn primary" v-if="!a.owner" :disabled="locked" @click="action('claim')">认领告警</button>
    <button v-if="a.owner&&a.owner!==d.current" class="btn primary" :disabled="locked" @click="show('takeover',a.id)">接手告警</button>
    <button class="btn" :disabled="locked" @click="confirm=false;action('scan')">重新检查</button>
    <button class="btn primary" v-if="a.owner===d.current&&a.verified&&!d.stale" :disabled="locked||!confirm" @click="action('resolve',true)">确认恢复</button>
   </template>
  </div>
 </dialog>
</template>
