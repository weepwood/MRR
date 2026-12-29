<script setup>
import {computed} from 'vue'
import {Server,Link2,Activity,HardDrive,DatabaseBackup,RadioTower,TriangleAlert,ShieldCheck,ChevronRight,History} from 'lucide-vue-next'
import {gb} from './recovery'
const props=defineProps(['h','backup','scenario'])
defineEmits(['go'])
const rows=computed(()=>{
 const h=props.h,b=props.backup,c=b?.copies?.[0]
 const risk=h.waiting||h.long||h.sessions>=h.max*.85
 const label=ok=>ok?'正常':'待核实'
 return [
  [Server,'数据库服务',h.listener?'端口 '+h.port+' 已匹配 PostgreSQL 服务':'未核实监听进程和服务归属',label(h.listener),'single'],
  [Link2,'身份与连接',h.connected?'PostgreSQL '+h.version+' · 主库和业务表已核实':'未确认同一实例和专用账号',label(h.connected),'single'],
  [Activity,'连接与阻塞',h.connected?h.sessions+' / '+h.max+' 连接 · 等锁 '+h.waiting+' · 超过 5 分钟的事务 '+h.long:'无法读取会话统计',h.connected&&risk?'注意':label(h.connected),'tasks'],
  [HardDrive,'数据盘空间',h.capacity?'可用 '+gb(h.free)+' / '+gb(h.capacity):'未核实数据盘',h.capacity&&h.free/h.capacity<.15?'注意':label(h.capacity),'storage'],
  [DatabaseBackup,'本机物理全量',c?c.time+' · '+gb(c.bytes):b&&!b.enabled?'尚未启用本机计划':'未发现已核实全量',c?'有记录':'待核实','localVault'],
  [RadioTower,'持续日志',b?.problem||b?.warning||(b?.covered?'已完成段连续，实际回放需另行验证':'缺少连续性证据'),label(b?.covered&&b?.stream&&!b.problem&&!b.warning),'protect']
 ]
})
const ok=computed(()=>!props.h.problem&&rows.value.every(r=>['正常','有记录'].includes(r[3])))
</script>
<template>
 <article class="summaryBox" :class="ok?'fine':'warning'">
  <b><ShieldCheck v-if="ok"/><TriangleAlert v-else/></b>
  <div><h2>{{ok?'数据库检查通过':h.connected?'数据库可连接，仍有项目待核实':'数据库状态需检查'}}</h2>
  <p>{{h.problem||(ok?'本机只读检查已完成。':'先核对标记项及备份计划，不要重装或清空日志。')}}</p></div>
  <button class="btn primary" v-if="scenario!=='damage'" @click="$emit('go','pick')"><History/>按时间恢复</button>
 </article>
 <article><h3>本机检查 <small>仅读取状态和汇总</small></h3>
  <button v-for="[icon,key,value,state,id] in rows" :key="key" class="routeRow healthItem" @click="$emit('go',id)">
   <component :is="icon"/><b>{{key}}</b><span>{{value}}</span><strong :class="{attention:!['正常','有记录'].includes(state)}">{{state}}</strong><ChevronRight/>
  </button>
 </article>
 <p class="explain" style="margin-top:14px">连接达到上限的 85%、有锁等待、长事务或数据盘余量低于 15% 时提示关注。未核实不代表损坏。</p>
</template>
