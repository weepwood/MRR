<script setup>
import {ref,onMounted} from 'vue'
import {ArrowLeft,Archive,ShieldCheck,RefreshCw,History,RotateCcw} from 'lucide-vue-next'
import Changes from './Changes.vue'
const live=!!__LIVE__
const props=defineProps({api:Object,disabled:Boolean,focusId:String})
const emit=defineEmits(['back','done'])
const rows=ref([]),selected=ref(null),include=ref(false),view=ref(null),error=ref(''),loading=ref(false),modal=ref(),questions=ref(0)
async function run(fn){
 if(loading.value||props.disabled)return
 loading.value=true;error.value=''
 try{await fn()}catch(e){error.value=typeof e==='string'?e:'无法读取备份，请重新核对状态。'}
 finally{loading.value=false}
}
function reload(){
 selected.value=view.value=null;rows.value=[]
 return run(async()=>{rows.value=await props.api.list()})
}
async function preview(item,credentials=false){
 selected.value=item;include.value=credentials;view.value=null
 await run(async()=>{view.value=await props.api.preview(item.id,credentials)})
}
function confirmBackup(){
 if(live)return execute(true)
 questions.value=0;modal.value.showModal()
}
function confirmRestore(){
 if(live)return execute(false)
 questions.value=1;modal.value.showModal()
}
function answer(){
 if(questions.value===1&&include.value){questions.value=2;return}
 modal.value.close();execute(!questions.value)
}
async function execute(create){
 await run(async()=>{
  const result=await (create?props.api.create():props.api.restore(view.value.token))
  if(!result)return
  if(!create){emit('done');return}
  selected.value=view.value=null
  rows.value=await props.api.list()
 })
}
onMounted(async()=>{
 await reload()
 if(!props.focusId||error.value)return
 const item=rows.value.find(x=>x.id===props.focusId)
 if(item?.valid)await preview(item)
 else error.value='关联备份不在可用列表中，请核对校验记录。'
})
</script>
<template>
 <div class="heading">
  <button class="btn icon back" aria-label="返回配置" @click="emit('back')"><ArrowLeft/></button><h1>配置备份与恢复</h1>
  <button class="btn" @click="reload" :disabled="loading||disabled"><RefreshCw/>刷新</button>
  <button class="btn primary" @click="confirmBackup" :disabled="loading||disabled"><Archive/>立即备份</button>
 </div>
 <div v-if="error" role="alert" class="hint danger">{{error}}</div>
 <div class="recovery">
  <article>
   <h3><History/>备份记录<span class="spacer"></span><small>最近 50 条</small></h3>
   <div class="backup-list">
    <button v-for="item of rows" :key="item.id" :aria-pressed="selected?.id===item.id" :disabled="!item.valid||loading||disabled" @click="preview(item)">
     <strong>{{item.time}}</strong>
     <span><code>#{{item.id.slice(-8)}}</code><span class="pill" :class="item.valid?'good':item.state==='无校验记录'?'gold':'bad'">{{item.state}}</span></span>
    </button>
    <p v-if="!rows.length" class="empty">{{loading?'核验中…':'暂无备份'}}</p>
   </div>
  </article>
  <article>
   <h3><RotateCcw/>恢复预览<span class="spacer"></span><small v-if="selected">{{selected.time}}</small></h3>
   <div v-if="!selected" class="placeholder"><ShieldCheck/><h2>选择一份完整备份</h2>
    <p>先查看差异，再决定是否恢复。<br/>旧版无校验记录或损坏的备份无法直接恢复。</p></div>
   <template v-else>
    <div class="scope">
     <label><input type="radio" name="scope" :checked="!include" :disabled="loading||disabled" @change="preview(selected,false)"/>保留当前凭据</label>
     <label><input type="radio" name="scope" :checked="include" :disabled="loading||disabled" @change="preview(selected,true)"/>含可编辑凭据</label>
    </div>
    <p class="explain">{{include?'可能恢复旧的数据库密码、影像账号及口令、OSS 凭据，需再次确认。':'恢复普通可编辑项，包括连接地址和数据库账号。请核实目标后再使用当前密码。'}}应用密钥、未知项及备份未提供的值均保留。</p>
    <Changes v-if="view?.rows?.length" :rows="view.rows"/>
    <p class="empty" v-else>{{loading?'正在核对差异…':error?'请重新选择备份':'该范围与当前配置一致'}}</p>
    <div class="bottom">
     <p>先备份当前配置，恢复后择时重启。</p>
     <button class="btn primary" :disabled="loading||disabled||!view?.token" @click="confirmRestore">恢复 {{view?.rows?.length||0}} 项</button>
    </div>
   </template>
  </article>
 </div>
 <div class="footnote">{{live?'备份保存在本机 secrets 受限目录。请按院内制度保管。':'演练备份仅保存在当前窗口中，切换场景后重置。'}}</div>
 <dialog ref="modal" aria-labelledby="backup-confirm">
  <h2 id="backup-confirm">{{['创建演练备份','确认恢复配置','再次确认恢复凭据'][questions]}}</h2>
  <p>{{['仅在内存中保留一份当前配置。','会自动保留恢复前的配置，不会重启服务。','旧凭据可能已失效。请核对各服务的访问授权。'][questions]}}</p>
  <div class="row end"><button class="btn" @click="modal.close()">取消</button><button class="btn primary" @click="answer">{{questions===2?'确认恢复凭据':'确认'}}</button></div>
 </dialog>
</template>
<style scoped>
.recovery{display:grid;grid-template-columns:clamp(200px,24%,276px) minmax(0,1fr);gap:16px;align-items:start}
h3 svg{color:var(--blue)}
small,code{color:var(--muted)}
.backup-list{overflow:auto;max-height:60vh}
.backup-list button{display:grid;justify-content:stretch;gap:7px;width:100%;text-align:left;padding:15px 18px;border-radius:0;border-bottom:1px solid var(--line);border-left:3px solid transparent;font-size:13px}
.backup-list button>span{display:flex;justify-content:space-between;align-items:center}
.backup-list button:hover:enabled,.backup-list button[aria-pressed=true]{background:#f0f6ff;color:var(--blue);border-left-color:var(--blue)}
.backup-list button:disabled{opacity:.8}
.placeholder{display:grid;min-height:315px;text-align:center;align-content:center;gap:12px}
.placeholder svg{height:36px;width:36px;color:var(--blue);margin:auto}
.placeholder h2{font-size:17px}
.scope,.scope label{display:flex;align-items:center;gap:8px}
.scope{padding:16px 19px 8px;gap:18px;flex-wrap:wrap}
input{height:16px;width:16px;margin:0;accent-color:var(--blue)}
.explain{margin:0 19px 18px}
@media(max-width:1040px){h3{padding:0 14px}.recovery{gap:10px}.scope{font-size:13px;gap:10px}}
</style>
