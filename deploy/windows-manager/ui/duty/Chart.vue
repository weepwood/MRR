<script setup>
import {computed,ref} from 'vue'

const props=defineProps({volume:Object,hasRule:Boolean})
const hover=ref(null)
const top=computed(()=>Math.ceil(Math.max(1,...props.volume.points.map(p=>p.free),props.hasRule?props.volume.total*.15:0)/50)*50)
const y=v=>97-v*82/top.value
const points=computed(()=>props.volume.points.map((v,i)=>[(i*312/(props.volume.points.length-1)+8),y(v.free)]))
const path=computed(()=>'M'+points.value.map(p=>p.join(',')).join(' L'))
const limit=computed(()=>y(props.volume.total*.15))
</script>
<template>
 <div class="empty" v-if="(volume.points?.length||0)<2">需两日以上采样才显示趋势</div>
  <div v-else class="chart">
  <svg viewBox="0 0 328 100" preserveAspectRatio="none" role="img" :aria-label="volume.id+'盘近七天剩余 GiB，'+volume.points.map(p=>p.free).join('、')">
   <defs><linearGradient id="area" x1="0" x2="0" y1="0" y2="1"><stop stop-color="#3977ef" stop-opacity=".18"/><stop offset="1" stop-color="#3977ef" stop-opacity=".02"/></linearGradient></defs>
   <path v-for="u in [15,56,97]" :key="u" :d="'M8,'+u+'H320'" stroke="#e6edf6"/>
   <path :d="path+' V97 H8 Z'" fill="url(#area)"/>
   <path v-if="hasRule" :d="'M8,'+limit+'H320'" stroke="#c68120" stroke-width="1.3" stroke-dasharray="4 4"/>
   <path :d="path" fill="none" stroke="#2b67e8" stroke-width="2.5" stroke-linejoin="round" vector-effect="non-scaling-stroke"/>
   <circle v-for="([x,y],i) in points" :key="i" :cx="x" :cy="y" :r="hover===i||i===points.length-1?4:2.7" fill="white" stroke-width="2" stroke="#2b67e8"/>
  </svg>
  <div class="ticks"><button v-for="(v,i) of volume.points" :key="i" @focus="hover=i" @blur="hover=null" @mouseenter="hover=i" @mouseleave="hover=null" @click="hover=i" :aria-label="v.day+'，剩余'+v.free+' GiB'"><span>{{v.day.slice(i===0?5:8)}}</span></button></div>
  <span v-if="volume.points[hover]" class="tip">{{volume.points[hover].day}}　{{Number(volume.points[hover].free.toFixed(1))}} GiB</span>
 </div>
</template>
