<script setup>
import {computed,inject} from 'vue'
import {ArrowRight,ChevronRight,ChevronDown,TriangleAlert,ShieldCheck,HardDrive,Activity,DatabaseBackup,CircleCheck,RadioTower,Globe,Server,Database,Images,ScanLine} from 'lucide-vue-next'
import Chart from './Chart.vue'
const {data:d,open:openItems,problem:mainIssue,volume:choice,stateOf:status,show,go,props}=inject('duty')
const stale=computed(()=>d.value.stale)
const hasRule=computed(()=>d.value.rules.limits)
const probes=computed(()=>d.value.probes||[])
const lead=computed(()=>{
 const x=mainIssue.value
 if(stale.value)return ['后台任务缺少新心跳','上次采集的结果已经过期。请核对任务和本机时间。','bad']
 if(x?.verified)return ['复查通过，等待验收','请认领人核实实际效果，再确认恢复。','blue']
 if(x)return [x.name+' · '+x.evidence,x.id===d.value.silenced?'节点维护中，仍会采集。':x.code.startsWith('ba0')?'请核实 '+x.code.toUpperCase()+' 来源的影像调阅。其他节点独立检查。':'请核对影响范围并复查。',x.priority==='紧急'?'bad':'warn']
 if(!d.value.last)return ['等待首次有效巡检','可以立即巡检，或等待后台任务执行。','blue']
 const pending=probes.value.filter(p=>p.state!=='通过')
 if(pending.length)return ['还有 '+pending.length+' 项需要核实','请检查授权、异常及未启用的规则。','warn']
 return ['本轮巡检未发现异常','业务效果仍需现场抽查。','ok']
})
const fmt=n=>Number(n.toFixed(1))
const disks=computed(()=>!d.value.last?[]:d.value.disks?.filter(v=>v.total>0).map(v=>({...v,percent:Math.round(v.free*1000/v.total)/10}))||[])
const volume=computed({get:()=>disks.value.find(v=>v.id===choice.value)||disks.value.slice().sort((a,b)=>a.percent-b.percent)[0],set:v=>choice.value=v.id})
const selected=computed({get:()=>volume.value?.id,set:id=>choice.value=id})
const detail=id=>show('alarm',id)
const mini=computed(()=>probes.value.filter(p=>['entry','backend','db','ba01','ocr'].includes(p.id)).map(x=>({...x,icon:({entry:Globe,backend:Server,db:Database,ba01:Images,ocr:ScanLine})[x.id],tone:stale.value?'warn':x.state==='通过'?'ok':x.state==='异常'?'bad':'warn'})))
const proof=computed(()=>[['可信备份生成','generated','backup'],['归档校验通过','checked','check'],['隔离演练通过','drill','drill']].map(([name,key,id])=>{
 const time=d.value.proof[key],p=probes.value.find(x=>x.id===id)
 const label=stale.value?'历史记录':!d.value.last?'未采集':!time?'缺少证据':id==='check'?'校验通过':!hasRule.value?'未设规则':p?.state==='异常'?'已超期':p?.state==='通过'?'期内':'待核实'
 return [name,d.value.last&&time?.slice(5,16)||'—',label,id]
}))
</script>
<template>
 <template v-if="props.page==='duty'">

 <article class="hero">
  <div class="heroTop">
   <b class="heroicon" :class="lead[2]"><CircleCheck v-if="lead[2]==='ok'"/><RadioTower v-else-if="stale"/><TriangleAlert v-else/></b>
   <div class="grow"><h2>{{lead[0]}}</h2><p>{{lead[1]}}</p></div>
   <button class="btn" v-if="stale" @click="go('watch')">后台值守<ArrowRight/></button>
   <button class="btn" v-else-if="mainIssue" @click="detail(mainIssue.id)">{{mainIssue.verified?'核实验收':'定位异常'}}<ArrowRight/></button>
   <button v-else class="btn" @click="go('scan')">查看巡检<ArrowRight/></button>
  </div>
  <div class="nodes">
   <button v-for="x in mini" :key="x.id" @click="show('probe',x.id)">
    <component :is="x.icon"/><div><strong>{{x.name}}</strong><small :class="x.tone"><i/>{{stale?'上次采样':x.state}}</small></div>
   </button>
  </div>
 </article>
 <div class="middle">
  <article class="todos"><h3><Activity/>值班待办<span class="counter">{{openItems.length}}</span><span class="grow"/><button class="link" @click="go('alerts')">全部告警<ChevronRight/></button></h3>
   <button v-for="x in openItems.slice(0,4)" :key="x.id" class="todo" @click="detail(x.id)">
    <span :class="['tag',x.verified?'blue':x.priority==='紧急'?'bad':'warn']">{{x.verified?'验收':x.priority}}</span>
    <div class="grow"><strong>{{x.verified?'复查通过 · ':''}}{{x.name}}</strong><p>{{d.silenced===x.id?'维护中':status(x)}}<span class="sep">·</span>{{x.code.startsWith('ba0')?'累计 '+x.hits+' 次失败':x.evidence}}</p></div>
    <time>{{x.last.slice(11,16)}}</time><ChevronRight/>
   </button>
   <div class="empty" v-if="!openItems.length"><ShieldCheck/><strong>{{!d.enabled?'后台值守尚未启用':hasRule?'本班暂无未结告警':'暂未启用容量与时效提醒'}}</strong><button class="link" @click="go('shift')">查看交接记录</button></div>
  </article>
  <article class="trend">
   <h3>可用空间趋势<span class="grow"/><div v-if="volume" class="select plain"><select aria-label="切换磁盘" v-model="selected"><option v-for="v of disks" :key="v.id" :value="v.id">{{v.id}} 盘</option></select><ChevronDown/></div></h3>
   <template v-if="volume"><div class="charttop"><strong>{{fmt(volume.free)}} <small>GiB</small></strong><span>剩余 {{volume.percent}}%</span><span class="grow"/><span v-if="stale" class="tag warn">上次采样</span><span v-else-if="hasRule&&volume.free/volume.total<.15" class="tag warn">低于 15%</span></div>
   <Chart :key="volume.id" :hasRule="hasRule" :volume="volume"/>
   <button class="chartFoot" @click="go('storage')"><span>{{volume.name}}</span><b>容量详情<ChevronRight/></b></button></template><div class="empty" v-else>暂无本机磁盘采样</div>
  </article>
 </div>
 <article class="proof">
  <h3><DatabaseBackup/>数据库备份<span class="grow"/><button class="link" @click="go('storage')">查看备份<ChevronRight/></button></h3>
  <div class="proofs">
   <button v-for="[name,stamp,warn] in proof" :key="name" @click="go('storage')"><span>{{name}}</span><strong>{{stamp}}<span v-if="!['期内','校验通过'].includes(warn)" class="tag warn">{{warn}}</span></strong></button>
  </div>
 </article>
 </template>
 <template v-else>

 <div v-if="!hasRule" class="banner">没有获批的院方阈值，只显示测量结果，暂不判断是否逾期。</div>
 <article><h3><HardDrive/>磁盘与用途<span class="grow"/><small>按卷统计 · 近 7 天</small></h3>
  <div v-if="volume" class="drives">
   <div><button class="drive" v-for="v of disks" :key="v.id" @click="selected=v.id" :aria-pressed="selected===v.id"><span class="diskname">{{v.id}} 盘</span><span class="grow"><strong>{{v.name}}</strong><div class="track"><b :class="{low:hasRule&&v.free/v.total<.15}" :style="{width:(100-v.percent)+'%'}"></b></div></span><span class="amount">余 {{fmt(v.free)}} / {{fmt(v.total)}} GiB<small :class="{lowText:hasRule&&v.free/v.total<.15}">{{stale?'上次采样':'剩余'}} {{v.percent}}%</small></span></button></div>
   <div class="trendMini"><div class="line"><b>{{volume.id}} 盘 · 可用空间</b><span class="grow"/><span v-if="hasRule" class="muted">虚线为 15%</span></div><Chart :key="volume.id" :hasRule="hasRule" :volume="volume"/><button class="link" @click="show('probe','disk-'+volume.id)">查看处置建议<ChevronRight/></button></div>
  </div><div class="empty" v-else>暂无可核实的本机磁盘采样</div>
 </article>
  <article>
   <h3><DatabaseBackup/>数据库保护<span class="grow"/><button class="link" @click="go('archives')">备份与演练<ChevronRight/></button></h3>
   <div class="tableWrap"><table aria-label="恢复证据">
    <thead><tr><th>核对项</th><th>最近通过时间</th><th>依据</th><th>判断</th><th>下一步</th></tr></thead>
    <tbody><tr v-for="[name,stamp,label,id] in proof" :key="id"><td><b>{{name}}</b></td><td>{{stamp}}</td>
     <td>{{id==='check'?'本机归档校验':id==='backup'?'本机生成时间':d.proof.same?'最新归档':'未覆盖最新归档'}}</td>
     <td><span class="tag" :class="['期内','校验通过'].includes(label)?'ok':'warn'">{{label}}</span></td>
     <td><button class="link" @click="id==='check'?go('archives'):show('probe',id)">查看证据<ChevronRight/></button></td></tr></tbody>
   </table></div>
   <div class="foot"><ShieldCheck/>外部登记 {{d.proof.external}} 份，待核实 {{d.proof.unverified}} 份。外部登记不计入本机备份时效。</div>
  </article>
  <div class="banner info"><ShieldCheck/>仅读取本机采样和归档记录。请人工核实可恢复性，定期在隔离空库演练。</div>
 </template>
</template>
