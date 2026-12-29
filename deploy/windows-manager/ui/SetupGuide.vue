<script setup>
import {computed,ref,watch,onBeforeUnmount,nextTick} from 'vue'
import {ArrowRight,FileArchive,FileCheck2,RefreshCw,CheckCircle2,TriangleAlert} from 'lucide-vue-next'
import InstallPorts from './InstallPorts.vue'
const live=!!__LIVE__
const props=defineProps(['pkg','error','reason','allowed','changed','limited','request','ports','choose','sample'])
const emit=defineEmits(['update:ports','edit','java','record','activity'])
const panel=ref(),scan=ref(null),problem=ref(''),working=ref(false)
const blocked=computed(()=>props.changed||props.limited)
const rows=computed(()=>scan.value?.items.filter(i=>i.code!=='DB-01')||[])
const faults=computed(()=>rows.value.filter(i=>i.level==='fail'||i.level==='warn'))
const checked=computed(()=>!!props.pkg&&!!scan.value&&panel.value?.success&&!blocked.value&&!rows.value.some(i=>i.level==='fail')&&props.allowed)
const step=computed(()=>!props.pkg?0:!checked.value?1:2)
const steps=['选择离线包','检查服务器','填写配置','安装与验收']
let revision=0
function clear(){revision++;scan.value=null;problem.value=''}
watch(()=>[props.pkg,props.request,props.changed,props.limited],clear,{flush:'sync'})
onBeforeUnmount(clear)
async function pick(demo){
 await (demo?props.sample():props.choose())
 await nextTick()
 if(props.pkg&&panel.value&&!blocked.value)await inspect()
}
async function inspect(){
 if(working.value||blocked.value||!props.pkg)return
 clear()
 const id=revision
 working.value=true
 emit('activity','核对安装包与本机环境')
 try{
  if(!await panel.value.beforeSubmit()){
   if(id===revision)problem.value='请调整下方标记的端口，再重新预检。'
   return
  }
  if(id!==revision)return
  const r=await window.go.main.Desktop.Diagnose({...props.request})
  if(id!==revision)return
  if(!r?.fresh||!r.items?.some(i=>i.code==='PKG-01'&&['ok','fail'].includes(i.level))||
     !['ENV-02','ENV-03','ENV-04','ENV-05','ENV-06','SVC-01','NET-01','NET-02','NET-03'].every(c=>r.items.some(i=>i.code===c&&['ok','warn','fail'].includes(i.level))))throw Error()
  scan.value=r
  emit('record','首装预检',faults.value.length+' 项需处理或确认',!rows.value.some(i=>i.level==='fail'))
 }catch{
  if(id===revision)problem.value='预检未完成。请核对安装目录和离线包，重新载入后再试。'
 }finally{working.value=false;emit('activity','')}
}
</script>
<template>
 <article class="deploy setup">
  <h3>安装到全新服务器<span class="pill blue">{{live?'全新安装':'首装演练'}}</span></h3>
  <ol aria-label="首装进度">
   <li v-for="(s,i) in steps" :key="s" :class="{done:i<step}" :aria-current="i===step?'step':undefined">
    <CheckCircle2 v-if="i<step"/><b v-else>{{i+1}}</b>{{s}}
   </li>
  </ol>
  <div class="picker">
   <div class="file"><component :is="pkg?FileCheck2:FileArchive"/><div>
    <strong>{{pkg?pkg.name:'选择 Windows 完整离线包'}}</strong>
    <p v-if="pkg">v{{pkg.version}} · {{pkg.real?'文件校验通过':'模拟包 · 未校验'}} · 配置结构 v{{pkg.schema}}</p>
    <p v-else>选择 MRR-v版本号.zip，随后自动检查这台服务器。</p>
   </div></div>
   <div class="row"><button class="btn" :class="{primary:!pkg}" @click="pick(false)">选择 ZIP 并校验</button><button v-if="!live" class="btn" @click="pick(true)">使用演练包</button></div>
  </div>
  <div class="problem" role="alert" v-if="error">{{error}}</div>
  <details v-if="pkg?.real"><summary>核对安装包来源与 SHA-256</summary>
   <dl><dt>管理器</dt><dd>{{pkg.manager}}</dd><dt v-if="pkg.database">迁移范围</dt><dd v-if="pkg.database">{{pkg.database}}</dd>
    <dt>解压内容</dt><dd>{{pkg.files}} 个文件 · {{(pkg.size/1048576).toFixed(1)}} MiB</dd>
    <dt>提交</dt><dd><code>{{pkg.commit}}</code></dd><dt>SHA-256</dt><dd><code>{{pkg.hash}}</code></dd></dl>
  </details>
  <div class="checks">
   <div class="row"><strong>服务器准备</strong><span class="spacer"/>
    <button v-if="pkg" class="text" :disabled="blocked||working" @click="inspect"><RefreshCw/>重新预检</button>
   </div>
   <p v-if="!pkg">准备 JDK 21 和影像账号。可选择离线新建 PostgreSQL 16，或连接专用空库。安装目录由程序创建。</p>
   <p v-if="blocked||reason&&!allowed&&pkg" class="warn">{{changed?'请先在顶部载入正确的安装目录。':limited?'请先以管理员身份打开。':reason}}</p>
   <p role="alert" v-else-if="problem" class="warn">{{problem}}</p>
   <p v-else-if="pkg&&!scan" class="warn">当前设置尚未核实，请重新预检。</p>
   <div v-if="scan" role="status">
    <p :class="faults.length?'warn':'pass'">{{live?'本机':'模拟'}}预检 · {{rows.filter(i=>i.level==='ok').length}} 项通过{{faults.length?'，'+faults.length+' 项需处理或确认':'，下一步填写数据库和影像信息'}}</p>
    <div v-for="f in faults" :key="f.code" class="finding"><TriangleAlert/><div><strong>{{f.name}} · {{f.detail}}</strong><p>{{f.advice}}</p></div></div>
   </div>
   <label v-if="live&&pkg" class="row">JDK 21 目录<input class="root" :value="request.java" :disabled="blocked" @input="emit('java',$event.target.value)"/></label>
   <p v-if="pkg">本次未连接数据库。{{live?'下一步可单独授权验证，安装时会复查。':'只使用演练数据，不要填真实密码。'}}</p>
  </div>
  <div v-if="pkg" class="bottom">
   <p>{{checked?(pkg.real?'先与可信发布记录核对安装包摘要。':'演练不会写入服务器。'):'请先处理异常，必要时打开「环境预检」查看明细。'}}</p>
   <button class="btn primary" :disabled="!checked||working" @click="emit('edit')">填写首装配置<ArrowRight/></button>
  </div>
 </article>
 <InstallPorts ref="panel" :model-value="ports" @update:model-value="emit('update:ports',$event)" :scenario="request.scenario" :root="request.root||''" :disabled="blocked"/>
</template>
<style scoped>
.setup{margin-bottom:14px}
h3{justify-content:space-between}
ol,li,.file,.finding{display:flex;align-items:center}
ol{padding:0 21px;margin:17px 0;list-style:none}
li{font-size:13px;gap:8px;flex:1;color:var(--muted);white-space:nowrap}
li:last-child{flex:0}
li:not(:last-child)::after{content:"";height:1px;background:var(--line);flex:1;margin:0 14px 0 5px}
li b{display:grid;place-items:center;font-size:12px;background:#eef3fa;border-radius:50%;width:22px;height:22px}
[aria-current]{color:var(--blue);font-weight:600}
[aria-current] b{background:var(--blue);color:white}
.done,.pass{color:#08705a}
.picker{margin:0 20px;padding:16px;text-align:left;justify-content:space-between;flex-direction:row;flex-wrap:wrap}
.picker .row{margin:0}
.file{gap:13px;overflow-wrap:anywhere}
.file svg{width:24px;height:24px;color:var(--blue)}
.checks{padding:15px 22px}
.checks p{margin-top:4px}
.warn,.finding{color:#a45311}
.finding{gap:9px;align-items:baseline;padding:6px 0;font-size:13px}
.finding svg{align-self:flex-start;margin-top:1px}
label{margin-top:9px;font-size:13px}
label input{min-width:0;flex:1}
details{padding:10px 22px 0}
summary{cursor:pointer;font-size:13px;color:var(--blue)}
.problem{margin:12px 20px 0}
.bottom{padding-block:13px}
</style>
