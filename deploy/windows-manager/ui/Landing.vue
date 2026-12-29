<script setup>
import {computed,ref,onMounted} from 'vue'
import {ChevronDown,ChevronRight,Clock3,ArrowRight,History} from 'lucide-vue-next'
import {route,rootName} from './routes'
const props=defineProps(['page','state','ports','portBlock','local','limited','scene','root','changed'])
const emit=defineEmits(['go'])
const extra=ref(false),snapshot=ref(),warning=ref('')
const block=computed(()=>props.limited||props.changed)
function go(id){emit('go',id)}
onMounted(async()=>{
 if(props.page!=='protect'||block.value)return
 try{snapshot.value=await props.local.read()}catch{warning.value='备份状态未核实，请检查计划和本机权限'}
})
const backupText=computed(()=>snapshot.value?.warning||snapshot.value?.problem||(!snapshot.value?.stream?'日志未核实':!snapshot.value?.covered?'连续性待核实':'日志接收中'))
const directory=computed(()=>({
 trouble:props.state.installed?[['遇到了什么问题？',['client','health','incident','scan']],['检查与告警',['diagnostics','alerts']]]:[['安装与访问',['diagnostics','client','vault','logs']]],
 protect:[['本机数据保护',['localVault','storage','archives']]],
 settings:[['系统配置',['config','ports','single','copies']],['日常管理',['watch','deploy']]]
})[props.page])
const other=computed(()=>props.page==='trouble'?['duty','shift']:['daily','vault'])
const info=id=>id==='localVault'&&(warning.value||block.value)?warning.value||'只读或目录未核实'
 :id==='localVault'&&snapshot.value&&!snapshot.value.enabled?'尚未启用 · 设置每周全量、持续日志和保留份数'
 :id==='ports'?(props.portBlock||'检查占用，修改入口、业务和管理端口')
 :id==='deploy'?'当前版本 v'+props.state.version+'，校验离线包后升级'
 :id==='localVault'&&snapshot.value?.enabled?'每周'+('日一二三四五六日'[snapshot.value.spec.weekday])+' '+snapshot.value.spec.clock+' 全量　·　'+(snapshot.value.spec.keep?'保留 '+snapshot.value.spec.keep+' 份':'保留全部')+'　·　'+backupText.value
 :id==='config'&&props.state.pending?'有配置变更等待确认'

 :id==='single'?'管理本机 PostgreSQL、连接和专用账号'
 :id==='diagnostics'&&!props.state.installed?'检查首装环境、依赖与端口'
 :route(id).detail
</script>
<template>
<section class="landing">
 <div class="heading"><h1 tabindex="-1">{{page==='run'&&!state.installed?'安装引导':rootName(page)}}</h1>
  <button v-if="page==='trouble'&&state.installed" class="btn" @click="go('logs')"><History/>操作记录</button>
 </div>
  <article v-if="page==='protect'" class="summaryBox recovery" :class="{warning:block}">
   <b><Clock3/></b>
   <div><h2>误删了数据？</h2><p>{{block?'请以管理员身份载入已安装的本机实例。':'先恢复到临时库核对，正式库保持原样。'}}</p></div>
   <button class="btn primary" :disabled="block" @click="go('pick')">按时间恢复<ArrowRight/></button>
  </article>
  <article v-for="[caption,ids] in directory" :key="caption">
   <h3>{{caption}}</h3>
   <button class="routeRow" v-for="id in ids" :key="id" :data-to="id" @click="go(id)" :disabled="(id==='ports'&&!!portBlock)||(id==='single'&&block)">
    <component :is="route(id).icon"/><b>{{route(id).name}}</b><span>{{info(id)}}</span><ChevronRight/>
   </button>
  </article>
  <article class="extra" v-if="page!=='settings'&&state.installed">
   <button :aria-expanded="extra" @click="extra=!extra"><ChevronDown :class="{open:extra}"/>{{page==='protect'?'其他备份方式':'巡检与交接'}}<small>{{page==='protect'?'定时导出单库、异机备份':'巡检概览、值班交接'}}</small></button>
   <template v-if="extra"><button class="routeRow" v-for="id in other" :key="id" :data-to="id" @click="go(id)"><component :is="route(id).icon"/><b>{{route(id).name}}</b><span>{{info(id)}}</span><ChevronRight/></button></template>
  </article>
</section>
</template>
