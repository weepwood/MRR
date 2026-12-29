import { ref, reactive, computed } from 'vue'

export const now = () => new Date().toTimeString().slice(0, 8)
export const scenarios = {running:"正常运行",fresh:"全新服务器",stopped:"服务已停止",maintenance:"维护中",busy:"任务未排空",readonly:"只读模式",conflict:"首装冲突",fault:"运行异常"}
export const actions = {
 start:["启动 MRR","依次模拟后端启动、版本核对和网关启动。","启动"],
 stop:["停止 MRR","先阻断入口并等待任务排空，再模拟关闭后端和网关。PostgreSQL 保持运行。","停止"],
 restart:["重启 MRR","模拟网关维护、任务排空、后端重启及健康检查。","重启"],
 pause:["暂停访问","模拟开启网关维护。后端及 PostgreSQL 仍然运行。","暂停访问"],
 resume:["恢复访问","模拟复核版本和健康状态，重新开放入口。","恢复访问"],
 deploy:["部署新版本","模拟进入维护、切换版本和健康核验。不会执行包内文件。","模拟部署"],
 install:["全新安装","模拟检查空库、生成配置、注册服务及首次部署。不会连接数据库或写入配置。","模拟安装"],
 save:["保存演练配置","变更仅保留在当前演练中。重置场景或退出 App 会清除变更。","确认保存"]
}
export function useSession(){
 const page=ref('home'),scenario=ref('running'),history=ref([]),stamp=ref(now())
 const state=reactive({installed:true,running:true,paused:false,version:'1.2.17',commit:'e7f041bc',pending:false})
 const config=ref({}), pkg=ref(null), error=ref(''),busy=ref(''),zipBusy=ref(false),notice=ref('')
 const readOnly=computed(()=>scenario.value==='readonly'), blocked=computed(()=>readOnly.value||['busy','fault','conflict'].includes(scenario.value))
 const badge=computed(()=>!state.installed?'尚未安装':!state.running?'服务已停止':state.paused?'维护中':'运行正常')
 let timer
 function toast(s){notice.value=s;clearTimeout(timer);timer=setTimeout(()=>notice.value='',3600)}
 function log(task,note,ok=true){
  stamp.value=now()
  history.value.unshift({time:stamp.value,task,note,ok})
  if(history.value.length>100)history.value.length=100
 }
 function go(where){page.value=where;document.querySelector('main')?.scrollTo(0,0)}
 function reset(fields){
  const scene=scenario.value,fresh=scene==='fresh'||scene==='conflict'
  Object.assign(state,{installed:!fresh,running:!fresh&&scene!=='stopped',paused:scene==='maintenance',version:fresh?'':'1.2.17',commit:fresh?'':'e7f041bc',pending:false,fault:scene==='fault',conflict:scene==='conflict'})
  pkg.value=null;error.value='';notice.value='';config.value={}
  for(const f of fields)if(f.key!=='@jdk')config.value[f.key]=f.masked?!f.key.startsWith('oss.'):f.initial
  const ago=mins=>new Date(Date.now()-mins*60000).toTimeString().slice(0,8)
  history.value=fresh?[]:[
   {time:ago(8),task:"校验网关配置",note:"Nginx 配置检查通过",ok:true},
   {time:ago(35),task:"部署 v1.2.17",note:"运行版本与发布清单一致",ok:true}
  ]
  log(fresh?'首次检查':'刷新服务状态',fresh?'未发现已有 MRR 服务':badge.value+' · 已核对两项服务')
  go(['fault','conflict'].includes(scene)?'diagnostics':fresh?'deploy':'home')
 }
 function refresh(){log('刷新服务状态',badge.value+' · 演练数据已更新');toast('已刷新演练状态')}
 function canDeploy(p){
  if(!p||blocked.value)return false
  if(!state.installed)return true
  let a=p.version.split('.').map(Number),b=state.version.split('.').map(Number)
  for(let i=0;i<3;i++)if(a[i]!==b[i])return a[i]>b[i]
  return false
 }
 async function perform(op,edits={}){
  if(blocked.value||busy.value||zipBusy.value)return
  if((op==='install'||op==='deploy')&&!canDeploy(pkg.value))return
  let title=actions[op][0]
  const stages=op==='install'?['检查演练环境','生成模拟配置','模拟注册服务','模拟启动与健康检查']:op==='deploy'?['模拟进入维护','模拟切换版本','核对模拟运行身份']:op==='save'?['校验配置']:['核对演练状态','模拟'+title]
  for(const step of stages){busy.value=step;await new Promise(r=>setTimeout(r,320))}
  if(op==='stop')state.running=false
  if(['start','restart','deploy','install'].includes(op)){state.running=true;state.pending=false}
  if(op==='pause'||op==='resume')state.paused=op==='pause'
  if(op==='save'||op==='install')Object.assign(config.value,edits)
  if(op==='save'){state.pending=true;go('config')}
  if(op==='deploy'||op==='install'){
    state.installed=true;state.version=pkg.value.version;state.commit=pkg.value.commit.slice(0,8);pkg.value=null
    title+=' v'+state.version
  }
  if(op!=='save')go('home')
  log(title,op==='save'?'模拟保存 '+Object.keys(edits).length+' 项，重启演练后生效':badge.value+' · 本机演练')
  busy.value=''
  toast(op==='save'?'已更新演练配置，未写入磁盘':'演练完成 · '+title)
 }
 async function checkZIP(){
  if(zipBusy.value||busy.value)return
  zipBusy.value=true;busy.value='等待选择 Windows ZIP'
  let off
  try{
   off=window.runtime?.EventsOn('progress',s=>busy.value=s)
   const data=await window.go.main.Desktop.PickZIP()
   if(data.cancelled)return
   pkg.value=null;error.value=''
   if(data.error){error.value=data.error;log('本地 ZIP 校验',data.error,false)}
   else {pkg.value={...data,real:true};log('本地 ZIP 校验','v'+data.version+' · 文件完整性通过')}
  }catch{error.value='文件校验未完成。请从桌面程序选择本机 ZIP。';log('本地 ZIP 校验',error.value,false)}
  finally{off?.();zipBusy.value=false;busy.value=''}
 }
 function sample(){
  error.value=''
  pkg.value={name:'MRR-v1.2.18.zip',version:'1.2.18',commit:'a182c730',real:false,manager:'含 Windows x64 管理器',schema:2}
  log('选择演练包','内置示例，不代表真实 ZIP 校验结果')
 }
 return {record:log,page,scenario,history,stamp,state,config,pkg,error,busy,zipBusy,notice,readOnly,blocked,badge,toast,go,reset,refresh,canDeploy,perform,checkZIP,sample}
}
