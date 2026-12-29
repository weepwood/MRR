<script setup>
import {ref,computed,onMounted,onBeforeUnmount,nextTick,watch} from 'vue'
import {Search,ChevronRight,X} from 'lucide-vue-next'
import {rootName,selectParent,available} from './routes'
const props=defineProps({fresh:Boolean,locked:Boolean})
const emit=defineEmits(['go'])
const modal=ref(),query=ref(''),field=ref(),index=ref(0),list=ref()
const key=s=>s.toLowerCase().replace(/\s/g,'')
const hits=computed(()=>{
 const word=key(query.value)
 const rows=available(props.fresh)
 if(!word)return props.fresh?rows:['home','pick','ports','client','logs','deploy'].map(id=>rows.find(x=>x.id===id))
 return rows.filter(x=>key(x.name+' '+x.alias+' '+x.detail).includes(word)).sort((a,b)=>Number(key(b.name).includes(word))-Number(key(a.name).includes(word)))
})
watch(query,()=>{index.value=0;if(list.value)list.value.scrollTop=0})
function reveal(){
 if(props.locked||document.querySelector('dialog[open]'))return
 query.value='';index.value=0;modal.value.showModal()
 nextTick(()=>{field.value.focus();if(list.value)list.value.scrollTop=0})
}
function pick(item){if(item){modal.value.close();emit('go',item.id)}}
function move(by){
 const n=hits.value.length
 if(!n)return
 index.value=(index.value+by+n)%n;list.value.children[index.value]?.scrollIntoView({block:'nearest'})
}
function shortcut(e){if((e.metaKey||e.ctrlKey)&&e.key.toLowerCase()==='k'){e.preventDefault();reveal()}}
onMounted(()=>window.addEventListener('keydown',shortcut))
onBeforeUnmount(()=>window.removeEventListener('keydown',shortcut))
const mac=/Mac/.test(navigator.platform)
</script>
<template>
<button class="findTask" aria-label="查找功能" @click="reveal"><Search/>查找功能 <kbd>{{mac?'⌘ K':'Ctrl K'}}</kbd></button>
<dialog class="finder" ref="modal" aria-label="查找功能" @click.self="modal.close()">
 <div><div class="searchRow"><Search/><input ref="field" v-model="query" aria-label="要找的功能" placeholder="输入要做的事，如「误删」「端口」「日志」" role="combobox" autocomplete="off" aria-controls="found" aria-expanded="true" :aria-activedescendant="hits.length?'choice'+index:undefined" @keydown.down.prevent="move(1)" @keydown.up.prevent="move(-1)" @keydown.enter.prevent="!$event.isComposing&&pick(hits[index])"><button class="icon" aria-label="关闭搜索" @click="modal.close()"><X/></button></div>
 <h4>{{query?'匹配的功能':'常用功能'}}</h4>
 <div id="found" role="listbox" aria-label="功能入口" ref="list" class="choices">
  <button v-for="(item,i) in hits" :key="item.id" :id="'choice'+i" :data-route="item.id" tabindex="-1" role="option" :aria-selected="index===i" @pointermove="index=i" @click="pick(item)"><component :is="item.icon"/>{{item.name}}<span class="spacer"/><small>{{rootName(selectParent(item.id,fresh))}}</small><ChevronRight/></button>
 </div>
 <p v-if="!hits.length" role="status">没有找到匹配项。试试「备份」「配置」或「网页」。</p>
 <footer>↑ ↓ 选择　　 Enter 打开　　 Esc 关闭</footer></div>
</dialog>
</template>
<style scoped>
.findTask{height:34px;padding:0 9px 0 11px;border:1px solid #d9e3ef;border-radius:8px;font-size:13px;background:#f9fbfe;color:#546780;gap:8px;min-width:166px}
.findTask:hover{background:#eef4ff;border-color:#a8bdea}
kbd{font-family:inherit;line-height:18px;font-size:11px;background:#fff;border:1px solid #dfe6f1;padding:0 5px;color:#526982;border-radius:4px;margin-left:auto}
dialog.finder{padding:0;width:min(536px,92vw);border:0;margin-top:14vh}
.searchRow,.choices button{display:flex;align-items:center;gap:11px}
.searchRow{padding:11px 16px;border-bottom:1px solid var(--line);color:var(--blue)}
input{border:0;background:none;flex:1;font-size:15px;padding:0}input:focus{outline:none}
h4{margin:12px 21px 6px;color:#607590;font-weight:500;font-size:12px}
.choices{padding:0 9px;max-height:46vh;overflow:auto}
.choices button{width:100%;height:44px;padding:0 12px;font-size:14px}
small,.choices svg{color:var(--muted)}
.choices [aria-selected=true]{background:#edf4ff;color:var(--blue)}
.choices [aria-selected=true] svg{color:var(--blue)}
footer{margin-top:10px;border-top:1px solid var(--line);padding:11px 20px;font-size:12px;color:var(--muted)}
p{padding:12px 20px 16px}
@media(max-width:1020px){.findTask{min-width:108px}kbd{display:none}}
</style>
