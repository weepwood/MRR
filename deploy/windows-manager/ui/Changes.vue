<script setup>
import {LockKeyhole} from 'lucide-vue-next'
defineProps({rows:Array})
</script>
<template>
 <table class="diff"><thead><tr><th>配置项</th><th>当前值</th><th>变更后</th></tr></thead>
 <tbody><tr v-for="row in rows" :key="row.title">
  <td><LockKeyhole v-if="row.private"/>{{row.title}}</td><td>{{row.before}}</td><td>{{row.after}}</td>
 </tr></tbody></table>
</template>
<style scoped>
.diff{table-layout:fixed}
th,td{padding:12px 16px;text-align:left}
th:first-child{width:29%}
td:first-child{font-weight:550}
td:nth-child(2){color:var(--muted)}
td:last-child{color:#215bd2;background:#f5f9ff}
svg{vertical-align:-2px;width:14px;height:14px;margin-right:4px}
</style>
