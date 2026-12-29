<script setup>
import {computed,nextTick,ref,useId,watch} from 'vue'
import {Check,ChevronDown,Search} from 'lucide-vue-next'
import {usePopup} from './usePopup'
defineOptions({inheritAttrs:false})
const props=defineProps({
 modelValue:String, options:{type:Array,required:true}, label:{type:String,required:true},
 disabled:Boolean, width:{type:Number,default:156}
})
const emit=defineEmits(['update:modelValue'])
const items=computed(()=>props.options.map(o=>typeof o==='string'?{value:o,label:o}:o))
const choice=computed(()=>items.value.find(o=>o.value===props.modelValue))
const searchable=computed(()=>items.value.length>10)
const query=ref(''),search=ref(),index=ref(-1),list=ref()
const uid='choices-'+useId()
const shown=computed(()=>{
 const q=query.value.trim().toLocaleLowerCase()
 return q?items.value.filter(o=>o.label.toLocaleLowerCase().includes(q)):items.value
})
const currentID=computed(()=>expanded.value&&index.value>=0?uid+'-'+index.value:undefined)
const height=()=>12+(searchable.value?46+7*35:items.value.length*35)
const {button,panel,host,expanded,position,show,hide}=usePopup(props.width,height,()=>props.disabled)
async function reveal(){
 await nextTick()
 const box=list.value, el=box?.children[index.value]
 if(!el)return
 const item=el.getBoundingClientRect(), frame=box.getBoundingClientRect()
 if(item.top<frame.top)box.scrollTop-=frame.top-item.top
 if(item.bottom>frame.bottom)box.scrollTop+=item.bottom-frame.bottom
}
async function open(){
 query.value=''
 index.value=Math.max(0,items.value.findIndex(x=>x.value===props.modelValue))
 if(!await show())return
 if(searchable.value)search.value?.focus({preventScroll:true})
 else button.value.focus({preventScroll:true})
 reveal()
}
watch(query,()=>{
 if(!expanded.value||!query.value&&search.value!==document.activeElement)return
 index.value=shown.value.length?0:-1
 if(list.value)list.value.scrollTop=0
})
function choose(item){
 if(!item||props.disabled||!expanded.value)return
 hide(true)
 if(item.value!==props.modelValue)emit('update:modelValue',item.value)
}
function key(e){
 if(e.isComposing||e.keyCode===229)return
 const k=e.key, editing=e.target===search.value
 if(k==='Tab'&&expanded.value){hide(true);return}
 if(!expanded.value){
  if(!['ArrowDown','ArrowUp','Enter',' '].includes(k))return
  e.preventDefault();e.stopPropagation();open();return
 }
 if(editing&&[' ','Home','End'].includes(k))return
 if(!['Escape','ArrowDown','ArrowUp','Home','End','Enter',' '].includes(k))return
 e.preventDefault();e.stopPropagation()
 if(k==='Escape')return hide(true)
 if(k==='Enter'||k===' ')return choose(shown.value[index.value])
 const n=shown.value.length
 if(!n)return
 index.value=k==='Home'?0:k==='End'?n-1:(index.value+(k==='ArrowDown'?1:-1)+n)%n
 reveal()
}
</script>
<template>
 <button ref="button" v-bind="$attrs" type="button" class="menuTrigger" :disabled="disabled"
  :aria-label="label" aria-haspopup="listbox" :aria-expanded="expanded" :aria-controls="expanded?uid:undefined"
  :role="searchable?'button':'combobox'" :aria-activedescendant="!searchable?currentID:undefined"
  @keydown="key" @click="expanded?hide(true):open()">
  <span>{{choice?.label||modelValue||'请选择'}}</span><ChevronDown aria-hidden="true"/>
 </button>
 <Teleport v-if="expanded" :to="host">
  <div ref="panel" class="menuPopup" :style="position" @keydown="key">
   <div v-if="searchable" class="menuQuery"><Search aria-hidden="true"/>
    <input ref="search" v-model="query" role="combobox" aria-expanded="true" :aria-controls="uid"
     :aria-activedescendant="currentID" aria-autocomplete="list" :aria-label="'搜索'+label"
     :placeholder="'搜索'+label" spellcheck="false" autocomplete="off"/>
   </div>
   <div ref="list" role="listbox" :aria-label="label" :id="uid" class="menuList">
    <div v-for="(item,i) of shown" :key="item.value" :id="uid+'-'+i" role="option"
     :data-value="item.value" :aria-selected="item.value===modelValue" :class="{pointed:i===index}"
     @mousedown.prevent @pointermove="index=i" @click="choose(item)">
     <span>{{item.label}}</span><Check v-if="item.value===modelValue" aria-hidden="true"/>
    </div>
   </div>
   <div v-if="!shown.length" class="noChoices" role="status">没有匹配项</div>
  </div>
 </Teleport>
</template>
<style scoped>
.menuPopup{display:flex;flex-direction:column;padding:5px;overflow:hidden}
.menuList{overflow-y:auto;overscroll-behavior:contain;scrollbar-width:thin;scrollbar-color:#ced9e8 transparent}
.menuQuery + .menuList{max-height:245px}
.menuList::-webkit-scrollbar{width:6px}
.menuList::-webkit-scrollbar-thumb{background:#d6e0ed;border-radius:5px}
.menuList [role=option]{height:35px;display:flex;align-items:center;justify-content:space-between;gap:10px;padding:0 10px;border-radius:6px;cursor:pointer}
.menuList [role=option][aria-selected=true]{font-weight:600;color:var(--blue)}
.menuList .pointed{background:#f1f5fa}
.menuList .pointed[aria-selected=true]{background:#ebf2ff}
.menuList svg{width:16px;height:16px;stroke-width:2.4}
.menuQuery{display:flex;align-items:center;gap:7px;flex:none;margin:3px 3px 7px;padding:0 10px;background:#f5f8fc;border:1px solid var(--line);border-radius:6px;color:var(--muted)}
.menuQuery input{outline:none;border:none;background:transparent;padding:0;flex:1;color:#243952;height:34px}
.menuQuery:focus-within{border-color:#96b8f5;background:#fff}
.noChoices{padding:17px 10px;text-align:center;color:var(--muted)}
</style>
