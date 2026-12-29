import {ref, reactive, computed, onUnmounted} from 'vue'

export const scenarios = {}, actions = {}
const labels = {start:'启动 MRR',stop:'停止 MRR',restart:'重启 MRR',pause:'暂停访问',resume:'恢复访问',save:'保存配置',deploy:'部署新版本',install:'全新安装'}
const now = () => new Date().toTimeString().slice(0,8)
const backend = () => window.go.main.Live
const message = e => typeof e === 'string' ? e : '无法读取操作结果，请检查本机状态后再继续。'

export function useSession(){
 const page=ref('home'),stamp=ref('—'),history=ref([]),pkg=ref(null),error=ref(''),busy=ref(''),notice=ref('')
 const status=ref({denied:{}}),rootInput=ref(''),base=ref({}),progress=ref(''),fault=ref(''),pending=ref(false)
 let timer,unlisten,token='',checking=false
 const readOnly=computed(()=>!status.value.admin)
 const dirty=computed(()=>rootInput.value!==status.value.root)
 const denied=id=>fault.value || (dirty.value?'请先载入更改后的目录':status.value.denied[id])
 const blocked=computed(()=>!!denied('save'))
 const badge=computed(()=>fault.value?'状态未更新':status.value.summary)
 const state=reactive({
  installed:computed(()=>!!status.value.root&&!status.value.fresh),
  running:computed(()=>status.value.running),
  paused:computed(()=>status.value.maintenance==='开启'),
  version:computed(()=>status.value.version),
  commit:computed(()=>status.value.commit?.slice(0,8))
 })
 const hint=computed(()=>{
  const s=status.value
  if(fault.value)return fault.value
  if(dirty.value)return '目录尚未载入。当前页面仍显示 '+s.root+' 的数据。'
  if(!s.admin)return '当前仅可查看和校验离线包。如需操作，请以管理员身份重新打开。'
  if(s.fresh)return s.denied.install && !s.denied.install.includes('ZIP') ? s.denied.install : ''
  if(page.value==='config' && s.issues?.length)return s.issues.join(' · ')
  return denied(s.stopped?'start':'stop') || (pending.value?'配置已保存，请在获批窗口重启。':'')
 })
 function record(task,note,ok=true){
  history.value.unshift({time:now(),task,note,ok})
  history.value.length=Math.min(100,history.value.length)
 }
 function go(id){page.value=id;base.value={};token='';notice.value=''}
 async function read(root){
  try{
   const s=root===undefined?await backend().Status():await backend().LoadRoot(root)
   if(root!==undefined||!status.value.root)rootInput.value=s.root
   status.value=s;stamp.value=now();fault.value=''
   return true
  }catch(e){fault.value=message(e);return false}
 }
 async function task(label,fn){
  if(busy.value)return false
  if(checking){notice.value='正在刷新状态，请稍后再试。';return false}
  busy.value=label;progress.value='';notice.value=''
  try{return await fn()}
  catch(e){notice.value=message(e);record(label,notice.value,false);return false}
  finally{busy.value=''}
 }
 async function refresh(){return task('读取本机状态',()=>read())}
 async function init(){
  unlisten=window.runtime.EventsOn('progress',s=>{progress.value=s})
  await refresh()
  timer=setInterval(async()=>{
   if(page.value!=='home'||busy.value||checking||dirty.value||document.hidden)return
   checking=true
   try{await read()}finally{checking=false}
  },15000)
 }
 onUnmounted(()=>{clearInterval(timer);unlisten?.()})
 function load(){
  return task('载入安装目录',async()=>{
   if(!await read(rootInput.value))return false
   pkg.value=null;error.value='';pending.value=false;go('home')
   return true
  })
 }
 function elevate(){
  return task('请求管理员权限',async()=>{await backend().Elevate();window.runtime.Quit()})
 }
 async function begin(id){
  if(denied(id))return false
  if(id==='install'){base.value={};return !!pkg.value}
  return task('读取可编辑配置',async()=>{
   const data=await backend().Edit()
   token=data.token;base.value=data.base
   return true
  })
 }
 function checkZIP(){
  return task('校验离线包',async()=>{
   const p=await window.go.main.Desktop.PickZIP()
   if(p.cancelled)return
   pkg.value=p.error?null:{...p,real:true};error.value=p.error
   record('校验离线包',p.error||p.name,!p.error)
   await read()
  })
 }
 async function verifyDatabase(input){
  if(denied('install')||!pkg.value){notice.value=denied('install')||'请重新选择 ZIP';return}
  return task('验证数据库',async()=>{
   const row=await backend().ValidateDatabase(status.value.root,pkg.value.hash,input)
   if(!row.code)return
   record('验证数据库',row.detail,row.level==='ok')
   return row
  })
 }
 function canDeploy(p){return !!p?.real&&!denied(state.installed?'deploy':'install')}
 function perform(id,changes={}){
  if(denied(id)){notice.value=denied(id);return false}
  return task(labels[id],async()=>{
   const useZip=id==='deploy'||id==='install'
   try{
    const result=await backend().Run(id,status.value.root,useZip?pkg.value.hash:'',id==='save'?token:'',changes)
    if(result==='cancelled')return false
    record(labels[id],result)
    if(useZip)pkg.value=null
    if(['restart','start','deploy','install','save'].includes(id))pending.value=id==='save'
    go(id==='save'?'config':'home');notice.value=result
    return true
   }finally{await read()}
  })
 }
 return {record,verifyDatabase,page,history,stamp,state,pkg,error,busy,notice,readOnly,blocked,badge,go,refresh,canDeploy,perform,checkZIP,
  status,base,rootInput,progress,init,load,elevate,begin,denied,hint}
}
