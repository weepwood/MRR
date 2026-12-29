<script setup>
import {computed,ref,nextTick} from 'vue'
import {CalendarDays,ChevronLeft,ChevronRight,ChevronDown} from 'lucide-vue-next'
import {usePopup} from './usePopup'
const props=defineProps({modelValue:String,disabled:Boolean})
const emit=defineEmits(['update:modelValue'])
const {button,panel,host,expanded,position,show,hide}=usePopup(284,()=>337,()=>props.disabled)
const cursor=ref(new Date()),today=ref('')
const pad=n=>String(n).padStart(2,'0')
const stamp=d=>[d.getFullYear(),pad(d.getMonth()+1),pad(d.getDate())].join('-')
const month=computed(()=>cursor.value.getMonth()),year=computed(()=>cursor.value.getFullYear())
const cells=computed(()=>{
 const start=new Date(year.value,month.value,1)
 const first=1-(start.getDay()+6)%7
 return Array.from({length:42},(_,i)=>{
  const day=new Date(year.value,month.value,first+i)
  return {value:stamp(day),day:day.getDate(),other:day.getMonth()!==month.value}
 })
})
async function focusDay(){
 await nextTick()
 panel.value?.querySelector('[tabindex="0"]')?.focus({preventScroll:true})
}
async function open(){
 today.value=stamp(new Date())
 cursor.value=new Date((props.modelValue||today.value)+'T12:00:00')
 if(await show())focusDay()
}
function step(offset,focus=false){
 const last=new Date(year.value,month.value+offset+1,0).getDate()
 cursor.value=new Date(year.value,month.value+offset,Math.min(cursor.value.getDate(),last))
 if(focus)focusDay()
}
function choose(day){hide(true);emit('update:modelValue',day)}
function key(e){
 if(e.key==='Escape'){e.preventDefault();e.stopPropagation();hide(true);return}
 if(e.key==='Tab'){
  const controls=panel.value.querySelectorAll('button:not([tabindex="-1"])')
  if(e.target===controls[e.shiftKey?0:controls.length-1])hide(true)
  return
 }
 if(e.key==='PageUp'||e.key==='PageDown'){e.preventDefault();step(e.key==='PageUp'?-1:1,true);return}
 const delta={ArrowLeft:-1,ArrowRight:1,ArrowUp:-7,ArrowDown:7}[e.key]
 if(delta){
  e.preventDefault()
  cursor.value=new Date(year.value,month.value,cursor.value.getDate()+delta)
  focusDay()
 }
}
</script>
<template>
 <button ref="button" type="button" class="menuTrigger dateTrigger" aria-haspopup="dialog" :aria-expanded="expanded"
  :disabled="disabled" :aria-label="'操作日期，'+(modelValue||'全部日期')" @click="expanded?hide(true):open()" @keydown.down.prevent="open">
  <CalendarDays aria-hidden="true"/><span>{{modelValue||'全部日期'}}</span><ChevronDown aria-hidden="true"/>
 </button>
 <Teleport v-if="expanded" :to="host">
  <div class="menuPopup calendar" ref="panel" :style="position" role="dialog" aria-label="选择操作日期" @keydown="key">
   <div class="month">
    <button aria-label="上个月" type="button" @click="step(-1)"><ChevronLeft/></button>
    <strong aria-live="polite">{{year}} 年 {{month+1}} 月</strong>
    <button aria-label="下个月" type="button" @click="step(1)"><ChevronRight/></button>
   </div>
   <div class="dates">
    <span v-for="day of '一二三四五六日'" :key="day">{{day}}</span>
    <button v-for="d of cells" :key="d.value" type="button" :aria-label="d.value"
     :aria-current="today===d.value?'date':undefined" :aria-pressed="modelValue===d.value"
     :tabindex="d.value===stamp(cursor)?0:-1" :class="{other:d.other}" @click="choose(d.value)">{{d.day}}</button>
   </div>
   <div class="month last">
    <button class="text" type="button" @click="choose('')">全部日期</button>
    <button class="text" type="button" @click="choose(today)">今天</button>
   </div>
  </div>
 </Teleport>
</template>
<style scoped>
.dateTrigger{width:161px}
.calendar{padding:10px 13px 6px;overflow:auto;font-variant-numeric:tabular-nums;overscroll-behavior:contain}
.month,.dates{display:flex;align-items:center;justify-content:space-between}
.month button{padding:6px}
.month button:hover,.dates button:hover{background:#f1f5fa}
.dates{display:grid;grid-template-columns:repeat(7,1fr);text-align:center;gap:2px;margin:4px 0 8px}
.dates span{padding:5px 0;color:var(--muted);font-size:12px}
.dates button{height:31px;border-radius:7px;font-size:13px}
.dates .other{color:#77869c}
.dates [aria-current=date]{color:var(--blue);font-weight:700}
.dates [aria-pressed=true]{background:var(--blue);color:white}
.dates button:focus-visible{outline:2px solid #9abbfb;outline-offset:-1px}
.last{border-top:1px solid var(--line);padding-top:4px}
</style>
