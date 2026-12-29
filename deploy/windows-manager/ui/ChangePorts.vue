<script setup>
import {ref,computed,onMounted} from 'vue'
import {X,ArrowRight,ShieldCheck} from 'lucide-vue-next'
import InstallPorts from './InstallPorts.vue'
import {address,definition} from './installPorts'
const props=defineProps({current:Object,root:String,previous:Object,running:Boolean})
const emit=defineEmits(['close','apply'])
const modal=ref(),check=ref(),busy=ref(false),step=ref(!!props.previous)
const base={...props.current}, next=ref({...props.previous||base}),live=!!__LIVE__
const modified=computed(()=>definition.some(d=>base[d.key]!==next.value[d.key]))
onMounted(()=>modal.value.showModal())
async function proceed(){
 if(busy.value||!props.previous&&!modified.value)return
 busy.value=true
 try{
 if(!step.value){if(await check.value.beforeSubmit())step.value=true;return}
 modal.value.close()
 emit('apply',base,{...next.value})
 }finally{busy.value=false}
}
</script>
<template>
<dialog ref="modal" class="portsChange" aria-labelledby="portTitle" @cancel.prevent="emit('close')">
 <div class="row"><h2 id="portTitle">{{previous?'还原原端口':step?'确认更换端口':'更换端口'}}</h2><span class="spacer"/><button class="icon" aria-label="关闭" @click="emit('close')"><X/></button></div>
 <template v-if="!step">
  <p>本机当前访问地址　<code>{{address(base['@webPort'])}}</code></p>
  <InstallPorts ref="check" v-model="next" :root="root" :current="base"/>
 </template>
 <template v-else>
  <p>{{previous?'将使用上次切换前的受限备份。只还原本次涉及的文件。':'请核对新旧端口，未修改的项目保持原值。'}}</p>
  <div class="diff" v-for="d of definition" :key="d.key"><b>{{d.title}}</b><code>{{base[d.key]}}</code><ArrowRight/><strong>{{next[d.key]}}</strong></div>
  <div class="diff"><b>本机网址</b><code>{{address(base['@webPort'])}}</code><ArrowRight/><strong>{{address(next['@webPort'])}}</strong></div>
  <p v-if="base['@webPort']!==next['@webPort']">请通知使用者更新网址，并核对院内访问策略。不会自动修改防火墙。</p>
 </template>
 <div class="explain"><ShieldCheck/><div>{{running?'执行时将进入维护并短暂停服。':'当前服务已停，执行后将启动两项服务。'}}{{previous?'不会回滚数据库。':'自动备份关联文件并同步网关和后台配置。'}}健康和版本通过后，仍需手动恢复访问。</div></div>
 <div class="row foot"><button class="text" v-if="step&&!previous" @click="step=false">返回修改</button><span class="spacer"/><button class="btn" @click="emit('close')">取消</button><button class="btn primary" :disabled="busy||!previous&&!modified" @click="proceed">{{!step?'核对变更':previous?'确认还原':live?'进入维护并更换':'模拟更换端口'}}</button></div>
</dialog>
</template>
<style scoped>
.portsChange{width:min(850px,95vw);padding:22px 24px}.portsChange p{margin:14px 0;color:var(--muted)}.portsChange .diff{padding:13px 8px;display:grid;grid-template-columns:120px 1fr 35px 1fr;align-items:center;border-top:1px solid var(--line)}.diff strong{color:var(--blue)}.diff svg{color:var(--muted)}.explain{display:flex;gap:9px;align-items:flex-start;background:#f1f6ff;padding:13px;border-radius:8px;color:#385575;font-size:13px}.explain svg{margin-top:2px}.foot{margin-top:21px}.portsChange :deep(.portLine){grid-template-columns:92px minmax(140px,1.15fr) 86px 196px;padding:9px 16px}.portsChange :deep(.portHelp){font-size:12px}.portsChange :deep(.portBox p){margin:0}
</style>
