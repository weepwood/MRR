<script setup>
import {computed,inject} from 'vue'
import {RadioTower,Monitor,BellRing,Clock3,ChevronRight,CalendarClock,UserRoundCheck,FileClock,TriangleAlert,ArrowRight} from 'lucide-vue-next'
const {data:s,show,go,open}=inject('duty')
const live=!!__LIVE__
const stale=computed(()=>s.value.stale)
const confirmed=computed(()=>s.value.test==='管理员已确认')
const flow=computed(()=>[
 [CalendarClock,'后台巡检任务',!s.value.enabled?'未注册':stale.value?'心跳过期':!s.value.heart?'等待心跳':'每 '+s.value.rules.minutes+' 分钟',stale.value?'bad':s.value.heart&&s.value.enabled?'ok':'warn'],
 [FileClock,'本机事件记录',s.value.last?'本地留存':'尚未采集',s.value.last?'ok':'warn'],
 [BellRing,'桌面提醒',!s.value.enabled?'未启用':s.value.signal.includes('过期')?'任务中断':s.value.test||'未测试',s.value.signal.includes('过期')?'bad':confirmed.value?'ok':'warn'],
 [UserRoundCheck,'管理员确认',confirmed.value?'测试已确认':'尚未确认',confirmed.value?'ok':'warn']
])
function session(id){show(!s.value.enabled?'enable':live?'test':'exercise',id)}
</script>
<template><article class="watch">
  <div class="heroTop">
   <b class="heroicon" :class="!s.enabled||!s.heart?'warn':stale?'bad':'ok'"><RadioTower/></b>
   <div class="grow"><h2>{{!s.enabled?'关闭主窗口后将停止采集':stale?'后台任务缺少新心跳':!s.heart?'等待后台任务首次巡检':'关掉主窗口后，巡检仍会继续'}}</h2><p>{{s.signal}} · 仅向已解锁的本机管理员会话显示通用提示。</p></div>
   <button class="btn" @click="show('rules')">授权与规则</button>
  </div>
  <div class="flow">
   <div v-for="([icon,name,sub,tone],i) of flow" :key="name">
    <component :is="icon"/><b>{{name}}</b><span :class="['tag',tone]">{{sub}}</span><ArrowRight class="arr" v-if="i<3"/>
   </div>
  </div>
 </article>
 <div class="middle watchcols">
  <article>
   <h3><Monitor/>不同登录状态下如何提醒</h3>
   <div class="modes">
    <button v-for="[id,name,info] of [['online','管理员已登录且已解锁','显示通用提示，打开管理器后认领。'],['locked','锁屏或远程会话断开','继续巡检，解锁或重连后汇总未读。'],['out','无人登录','只写入本机记录，下次授权登录时补看。']]" :key="id" @click="session(id)">
     <div><b>{{name}}</b><p>{{info}}</p></div><ChevronRight/>
    </button>
   </div>
  </article>
  <article><h3><Clock3/>值守状态</h3>
   <dl class="detail"><dt>最近心跳</dt><dd>{{s.enabled&&s.heart||'—'}}</dd><dt>巡检间隔</dt><dd>{{s.rules.minutes}} 分钟</dd><dt>提醒心跳</dt><dd>{{s.enabled&&(live?s.sender:s.heart)||'—'}}</dd><dt>上次提醒测试</dt><dd>{{s.test||'未测试'}}</dd><dt>未确认收到</dt><dd>{{open.filter(a=>!a.ack).length}} 条</dd></dl>
   <div class="foot"><button v-if="s.enabled" class="link" @click="show('disable')">停用值守</button><span class="grow"/><button class="link" @click="go('shift')">查看值班交接<ChevronRight/></button></div>
  </article>
 </div>
 <div class="banner"><TriangleAlert/>无人在服务器前、系统关机或任务停摆时，本机提醒无法保证实时送达。建议保留交班检查和人工巡查。</div>
</template>
