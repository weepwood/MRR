<script setup>
import {computed,ref,watch} from 'vue'
import {ClipboardCheck,X} from 'lucide-vue-next'
const props=defineProps({api:Object,state:Object,catalog:Object,disabled:Boolean})
const review=computed(()=>props.state.review||{})
const mode=computed(()=>review.value.state)
const keys=computed(()=>review.value.keys||[])
const modal=ref(),checked=ref([])
const ready=computed(()=>mode.value==='review'&&props.state.running&&!props.disabled&&keys.value.length&&keys.value.every(k=>checked.value.includes(k)))
watch(()=>[review.value.id,mode.value,props.state.running],()=>{checked.value=[];modal.value?.close()})
function show(){checked.value=[];modal.value.showModal()}
async function accept(){
 if(!ready.value)return
 modal.value.close();await props.api.accept([...checked.value])
}
</script>
<template>
 <div class="audit" v-if="mode" :class="{accepted:mode==='accepted'}">
  <ClipboardCheck/>
  <span v-if="mode==='review'"><strong>待验收 · {{keys.length}} 项</strong>重启检查已通过，逐项确认后才能升级。</span>
  <span v-else-if="mode==='accepted'"><strong>已人工验收 · {{keys.length}} 项</strong>{{review.time||'本次演练'}} · 运行值未直接读取</span>
  <span v-else-if="mode==='restart'"><strong>待重启 · {{keys.length}} 项</strong>重启后核实健康和版本，再确认实际效果。</span>
  <span v-else-if="mode==='drift'">文件与验收记录不一致。请核实外部修改，再从服务控制重启并重新验收。</span>
  <span v-else>验收记录异常，升级已锁定。请核对受限文件与备份。</span>
  <button v-if="keys.length" class="text" @click="show">{{mode==='review'?'逐项验收':'查看清单'}}</button>
 </div>
 <dialog ref="modal" aria-labelledby="verify-title">
  <button class="close icon" aria-label="关闭" @click="modal.close()"><X/></button>
  <h2 id="verify-title">配置{{mode==='review'?'效果验收':'核验清单'}}</h2>
  <p>健康检查和版本一致仅代表服务可用。请按下列方法独立核实各项效果，存在疑问时保留待验收状态。</p>
  <label v-for="k in keys" :key="k"><input v-if="mode==='review'" type="checkbox" :value="k" v-model="checked" :disabled="disabled||!state.running"/>
    <span><strong>{{catalog[k]?.name||k}}</strong><code>{{k}}</code>{{catalog[k]?.check}}</span>
  </label>
  <div class="row end"><span v-if="mode==='review'">已核实 {{checked.length}} / {{keys.length}} 项</span><span class="spacer"/>
   <button class="btn" @click="modal.close()">{{mode==='review'?'稍后验收':'关闭'}}</button>
   <button v-if="mode==='review'" class="btn primary" :disabled="!ready" @click="accept">确认验收</button>
  </div>
 </dialog>
</template>
<style scoped>
.audit{padding:12px 15px;border-radius:10px;background:#fff5e5;color:#8f5013;font-size:13px;display:flex;align-items:center;gap:9px;margin-bottom:14px}
.audit strong{margin-right:12px}
.audit span{flex:1}
.audit .text{background:transparent}
.accepted{background:#e6f7f0;color:#096e56}
dialog{width:min(620px,88vw);max-height:88vh}
p,label,.end{font-size:13px;color:#485e79;line-height:1.65}
p{margin-bottom:15px}
label{display:flex;align-items:flex-start;gap:11px;padding:12px 0;border-top:1px solid var(--line);cursor:pointer}
strong{color:inherit}
label strong{color:#18314e;font-size:14px}
label input{margin-top:4px;flex-shrink:0}
code{display:block;font-size:12px;margin:2px 0;color:var(--muted)}
.end{position:sticky;bottom:-26px;padding:14px 26px;margin:0 -26px -26px;background:white;border-top:1px solid var(--line)}
</style>
