<script setup>
import {inject,computed} from 'vue'
import {ChevronRight,ShieldCheck,Activity,ClipboardList,History,BellRing} from 'lucide-vue-next'
const {data:d,props,open,stateOf,tone,show,go,filter}=inject('duty')
const scan=computed(()=>props.page==='scan')
const probes=computed(()=>(d.value.probes||[]).filter(x=>x.group!=='容量保障'))
const pending=p=>p.state!=='通过'||d.value.stale
const count=computed(()=>probes.value.filter(pending).length)
const filters=computed(()=>scan.value?['全部','需核实','基础服务','影像调阅','识别与导出']:['全部','待认领','已认领','待验收','已恢复'])
function rows(f){
 if(scan.value)return probes.value.filter(p=>f==='全部'||f==='需核实'&&pending(p)||p.group===f)
 return (d.value.alarms||[]).filter(a=>f==='全部'||stateOf(a)===f)
}
</script>
<template>
 <template v-if="props.page==='shift'">
  <article><h3><ClipboardList/>交班未结事项<span class="counter">{{open.length}}</span><span class="grow"/><button class="link" @click="go('alerts')">告警中心<ChevronRight/></button></h3>
   <button class="handover" v-for="a in open" :key="a.id" @click="show('alarm',a.id)">
    <div><b>{{a.name}}</b><p>{{a.id===d.silenced?'维护至 '+d.until:a.evidence}} · {{a.owner===d.current?'本人跟进':a.owner?'其他管理员跟进':'等待认领'}}</p></div>
    <span class="grow"/><span class="tag" :class="tone(a)">{{stateOf(a)}}</span><ChevronRight/>
   </button>
   <div class="empty" v-if="!open.length">暂无未结告警，请核对上次采集时间和授权范围。</div>
  </article>
  <article><h3><History/>最近值守记录<span class="grow"/><small>本机保留 · 最近 100 条</small></h3>
   <div class="timeline"><div v-for="(x,i) in d.events" :key="i">
    <time>{{x.time.slice(5,16)}}</time><div><i/><b>{{x.title}}</b><p>{{x.previous?x.previous+' → ':''}}{{x.operator||'系统'}}</p></div>
   </div><p v-if="!d.events?.length">暂无记录</p></div>
  </article>
 </template>
 <template v-else>
  <article><div class="heroTop">
   <b class="heroicon" :class="d.stale||!d.last?'warn':(scan?count:open.length)?'bad':'ok'"><Activity v-if="scan"/><BellRing v-else/></b>
   <div class="grow" v-if="scan"><h2>{{d.stale?'请先核实后台心跳':!d.last?'尚未采集':count?count+' 项依赖需核实':'本次依赖检查通过'}}</h2><p>仅检查本机及已授权的保存目标。请在配置管理中单独验收变更。</p></div>
   <div v-else class="grow"><h2>{{open.length}} 条未结告警</h2><p>已收到后停止重复提醒。复查通过后，由认领人核对实际效果并验收。</p></div>
   <button class="btn" @click="go(scan?'storage':'shift')">{{scan?'容量与备份':'值班交接'}}</button>
  </div></article>
  <article>
   <div class="filters"><button v-for="f in filters" :key="f" class="chip" :aria-pressed="filter===f" @click="filter=f">{{f}} <small>{{rows(f).length}}</small></button></div>
   <div class="tableWrap" v-if="rows(filter).length">
    <table v-if="scan" aria-label="依赖检查"><thead><tr><th>检查对象</th><th>状态</th><th>检查范围</th><th>最近证据</th><th>采集时间</th><th>操作</th></tr></thead>
     <tbody><tr v-for="p in rows(filter)" :key="p.id">
      <td><b>{{p.name}}</b></td><td><span class="tag" :class="d.stale?'warn':p.state==='异常'?'bad':pending(p)?'warn':'ok'">{{d.stale?'过期':p.state}}</span></td>
      <td>{{p.group}}</td><td>{{p.note}}</td><td>{{d.last.slice(-8)}}</td>
      <td><button class="link" @click="show('probe',p.id)">{{p.state==='异常'?'定位异常':'详情'}}<ChevronRight/></button></td>
     </tr></tbody></table>
    <table v-else aria-label="告警列表"><thead><tr><th>告警对象</th><th>级别</th><th>状态</th><th>提醒</th><th>最近异常</th><th>操作</th></tr></thead>
     <tbody><tr v-for="a in rows(filter)" :key="a.id">
      <td><b>{{a.name}}</b><small>{{a.evidence}} · 累计 {{a.hits}} 次</small></td>
      <td>{{a.priority}}</td><td><span class="tag" :class="tone(a)">{{stateOf(a)}}</span></td>
      <td>{{a.closed?'已结束':a.ack?'已收到':d.silenced===a.id?'维护中':a.shown?'已展示':'未确认'}}</td><td>{{a.last.slice(5,16)}}</td>
      <td><button class="link" @click="show('alarm',a.id)">查看告警<ChevronRight/></button></td>
     </tr></tbody></table>
   </div>
   <div v-else class="empty">暂无符合条件的记录</div>
   <div class="foot"><ShieldCheck/>{{scan?'影像只测 TCP 连接，OCR 只读队列汇总，导出只核对本机目录。':'影像节点连续 3 次异常合并提醒，核心服务停止立即告警。已结记录仅展示近期条目。'}}</div>
  </article>
 </template>
</template>
