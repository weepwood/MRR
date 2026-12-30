import {demoDuty} from './duty/demo'
import { demoField } from './demoField'
import { ref, reactive, computed } from 'vue'

export const now = () => new Date().toTimeString().slice(0, 8)
export const scenarios = {blank:'网页白屏',duty:'影像调阅异常',ports:'入口端口占用',setup:'值守启用',offline:'巡检中断',overdue:'备份超期',watching:'后台值守',noRules:'未设规则',dutyOK:'巡检通过',configuration:'配置管理',verifyConfig:'配置验收',handover:'运维交接',running:"正常运行",fresh:"全新服务器",stopped:"服务已停止",maintenance:"维护中",busy:"任务未排空",readonly:"只读模式",conflict:"首装冲突",fault:"运行异常",recovery:'配置恢复',upgrade:'升级核对',upgradeFail:'升级失败',single:'单项恢复',interrupted:'首装中断',unknownTasks:'任务未知',dbdemo:'数据库备份'}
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
 const duty=demoDuty(state,scenario)
 const field=demoField(state,scenario)
 const events=ref([])
 const copies=ref([]), releases=ref([])
 let sequence=0,preview=null,fields=[]
 const config=ref({}), pkg=ref(null), error=ref(''),busy=ref(''),zipBusy=ref(false),notice=ref('')
 const readOnly=computed(()=>scenario.value==='readonly'), blocked=computed(()=>readOnly.value||state.fault||['busy','fault','conflict'].includes(scenario.value))
 const badge=computed(()=>!state.installed?'尚未安装':!state.running?'服务已停止':state.fault?'运行异常':state.paused?'维护中':'运行正常')
 let timer
 function toast(s){notice.value=s;clearTimeout(timer);timer=setTimeout(()=>notice.value='',3600)}
 function log(task,note,ok=true){
  stamp.value=now()
  const action={'立即备份':['手动备份数据库','手动备份'],'登记外部备份':['登记院方备份','归档核验'],'重新校验':['重新校验归档','归档核验'],'恢复演练':['隔离恢复演练','临时还原'],'单项恢复':['单项恢复','启动后端']}[task]
  if(action)track(...action,[],'','',0,ok?'ok':'failed')
  history.value.unshift({time:stamp.value,task,note,ok})
  if(history.value.length>100)history.value.length=100
 }
 function go(where){page.value=where;document.querySelector('main')?.scrollTo(0,0)}
 function reset(list){
  fields=list;sequence=0;copies.value=[];releases.value=[];preview=null
  events.value=[];state.review={};state.portChange='';state.previousPorts=null
  const scene=scenario.value,fresh=['fresh','conflict','ports'].includes(scene)
  Object.assign(state,{session:(state.session||0)+1,exceptions:[],single:scene==='single',interrupted:scene==='interrupted',installed:!fresh,running:!fresh&&scene!=='stopped',paused:['maintenance','single'].includes(scene),version:fresh?'':'1.2.17',commit:fresh?'':'e7f041bc',pending:false,upgradeFault:false,fault:['fault','single','interrupted'].includes(scene),conflict:scene==='conflict'})
  field.reset();pkg.value=null;error.value='';notice.value='';config.value={}
  state.schema=2;state.database='20260715113552 – 20261230151000';state.fullCommit=state.commit
  for(const f of fields)if(f.key!=='@jdk')config.value[f.key]=f.masked?!f.key.startsWith('oss.'):f.initial
  if(!fresh){
   const previous={...config.value,'spring.datasource.password':'old-demo','logging.level.root':'WARN','spring.datasource.hikari.maximum-pool-size':'32','app.status.retention-days':'180'}
   addCopy(previous,85)
   addCopy({...previous,'spring.datasource.hikari.minimum-idle':'8'},1510)
   addCopy({},3500,'无校验记录')
  }
  const ago=mins=>new Date(Date.now()-mins*60000).toTimeString().slice(0,8)
  history.value=fresh?[]:[
   {time:ago(8),task:"校验网关配置",note:"Nginx 配置检查通过",ok:true},
   {time:ago(35),task:"部署 v1.2.17",note:"运行版本与发布清单一致",ok:true}
  ]
  log(fresh?'首次检查':'刷新服务状态',fresh?'未发现已有 MRR 服务':badge.value+' · 已核对两项服务')
  if(!fresh&&!readOnly.value){
   track('备份配置','备份与写入',[],copies.value[0].id,'',85)
   track('部署版本','核实入口',[],'','',130)
  }
  duty.reset()
  if(['verifyConfig','handover'].includes(scene)){
   const keys=['spring.datasource.hikari.maximum-pool-size','image.server-url-ba01','logging.level.root']
   track('保存配置','备份与写入',keys,copies.value[0].id,'计划维护',24)
   track('重启 MRR','核实入口',[],'','',10)
   state.review={state:'review',id:'demo',keys}
   return go(scene==='handover'?'logs':'config')
  }
  if(['setup','watching','offline'].includes(scene))return go('watch')
  if(['overdue','noRules'].includes(scene))return go('storage')
  if(scene==='dutyOK')return go('duty')
  if(scene==='configuration')return go('config')
  if(scene==='upgrade'||scene==='upgradeFail'){sample();go('deploy');return}
  if(['single','interrupted'].includes(scene))return go('incident')
  if(scene==='dbdemo')return go('archives')
  if(scene==='unknownTasks')return go('tasks')
  go(['fault','conflict'].includes(scene)?'diagnostics':fresh?'deploy':'run')
 }
 function refresh(){log('刷新服务状态',badge.value+' · 演练数据已更新');toast('已刷新演练状态')}
 function addCopy(data,minutes=0,label='完整'){
  const d=new Date(Date.now()-minutes*60000)
  const time=d.toLocaleString('sv-SE',{hour12:false}).replace(',','')
  const item={id:'DEMO'+String(++sequence).padStart(4,'0'),time,state:label,valid:label==='完整',data:{...data}}
  if(minutes)copies.value.push(item)
  else copies.value.unshift(item)
 }
 function track(task,phase,keys=[],backup='',reason='',mins=0,result='ok'){
  const d=new Date(Date.now()-mins*60000)
  const time=new Date(d.getTime()-d.getTimezoneOffset()*60000).toISOString().slice(0,19).replace('T',' ')
  events.value.unshift({id:'DEMO-'+String(++sequence).padStart(5,'0'),task,phase,time,result,keys,backup,operator:'演练管理员',reason})
 }
 function markReview(changes,reason){
  const keys=Object.keys(changes),last=state.review
  state.review={keys:[...new Set([...(['review','restart'].includes(last.state)?last.keys:[]),...keys])],id:String(++sequence),state:'restart'}
  track(reason==='恢复配置'?'恢复配置':'保存配置','备份与写入',keys,copies.value[0].id,reason)
  state.pending=true
 }
 const backups={
  list:async()=>copies.value.slice(0,50),
  create:async()=>{addCopy(config.value);track('备份配置','备份与写入',[],copies.value[0].id);log('备份配置','已创建演练备份');toast('已创建演练备份');return true},
  preview:async(id,include)=>{
   const copy=copies.value.find(c=>c.id===id&&c.valid)
   if(!copy)throw '备份无效'
   const rows=[],changes={}
   for(const f of fields){
    const val=copy.data[f.key],before=config.value[f.key]
    if(!val||f.key==='@jdk'||(f.masked&&!include)||before===val)continue
    changes[f.key]=val
    rows.push({title:f.title.split(' · ')[0],before:f.masked?'已隐藏':before,after:f.masked?'将更新':val,private:f.masked})
   }
   const token=rows.length?id+':'+include:''
   preview={changes,token}
   return {rows,token}
  },
  restore:async token=>{
   if(!token||preview?.token!==token||blocked.value)return false
   addCopy(config.value);Object.assign(config.value,preview.changes);markReview(preview.changes,'恢复配置');preview=null
   state.pending=true;log('恢复配置','已创建恢复前备份，等待重启');toast('恢复完成，请择时重启');return true
  }
 }
 const upgrades=async()=>releases.value.slice(0,30)
 function canDeploy(p){
  if(!p||blocked.value||state.pending||state.review.state==='review')return false
  if(state.installed&&p.real){
   const range=p.database?.split(' – '),current=state.database?.split(' – ')?.[1]
   if(!range||!current||p.schema!==state.schema||current<range[0]||current>range[1])return false
  }
  if(!state.installed)return true
  let a=p.version.split('.').map(Number),b=state.version.split('.').map(Number)
  for(let i=0;i<3;i++)if(a[i]!==b[i])return a[i]>b[i]
  return false
 }
 async function perform(op,edits={},reason='计划维护'){
  if(blocked.value||busy.value||zipBusy.value)return
  if((op==='install'||op==='deploy')&&!canDeploy(pkg.value))return
  let title=actions[op][0]
  if(op==='deploy'){
   const release={id:++sequence,time:new Date().toLocaleString('sv-SE',{hour12:false}),from:state.version,target:pkg.value.version,step:1,result:'running',manual:edits.manual==='yes'}
   releases.value.unshift(release)
   for(const [i,step] of ['复核环境','校验并解包','进入维护','排空与停服','切换版本','启动与健康检查','核实入口'].entries()){
    release.step=i+1;busy.value='第 '+(i+1)+'/7 步 · '+step
    await new Promise(r=>setTimeout(r,380))
    if(i===2)state.paused=true
    if(i===4){state.version=pkg.value.version;state.commit=pkg.value.commit.slice(0,8);state.fullCommit=pkg.value.commit;state.database=pkg.value.database;state.schema=pkg.value.schema}
    if(i===5&&scenario.value==='upgradeFail'){
     track('部署版本','启动与健康检查',[],'','',0,'failed');release.result='failed';state.fault=true;state.upgradeFault=true;state.running=true
     log('部署 v'+state.version,'健康检查失败，保持维护',false)
     pkg.value=null;busy.value='';toast('健康检查失败，已保留维护');return false
    }
   }
   state.running=true;track('部署版本','核实入口');release.result='ok';log('部署 v'+state.version,'已核验版本，待手动恢复访问')
   pkg.value=null;busy.value='';toast('升级演练完成，保持维护');return true
  }
  const stages=op==='install'?['检查演练环境','生成模拟配置','模拟注册服务','模拟启动与健康检查']:op==='save'?['校验配置']:['核对演练状态','模拟'+title]
  for(const step of stages){busy.value=step;await new Promise(r=>setTimeout(r,320))}
  if(op==='stop')state.running=false
  if(op==='resume'){state.portChange='';state.previousPorts=null}
  if(['start','restart','deploy','install'].includes(op)){state.running=true;state.pending=false}
  if(op==='pause'||op==='resume')state.paused=op==='pause'
  if(op==='save')addCopy(config.value)
  if(op==='save'||op==='install')for(const [key,v] of Object.entries(edits))config.value[key]=v===true?'masked-'+(++sequence):v
  if(op==='save'){markReview(edits,reason);go('config')}
  else{
   if(['restart','start'].includes(op)&&state.review.state==='restart')state.review.state='review'
   track(({start:'启动 MRR',stop:'停止 MRR',restart:'重启 MRR',install:'一键安装',pause:'暂停访问',resume:'恢复访问'})[op],({pause:'开启维护',resume:'恢复入口',stop:'排空与停服',install:'首次部署'})[op]||'核实入口')
  }
  if(op==='install'){
    config.value['server.port']=edits['@appPort']
    config.value['management.server.port']=edits['@managementPort']
    config.value['app.status.frontend-health-url']='http://127.0.0.1'+(edits['@webPort']==='80'?'':':'+edits['@webPort'])+'/healthz.txt'
    for(const key of ['@webPort','@appPort','@managementPort'])delete config.value[key]
    state.installed=true;state.version=pkg.value.version;state.commit=pkg.value.commit.slice(0,8);state.fullCommit=pkg.value.commit;state.database=pkg.value.database;pkg.value=null
    duty.reset();title+=' v'+state.version
  }
  if(op!=='save')go(page.value==='home'?'home':'run')
  log(title,op==='save'?'模拟保存 '+Object.keys(edits).length+' 项，重启演练后生效':badge.value+' · 本机演练')
  busy.value=''
  toast(op==='save'?'已更新演练配置，未写入磁盘':'演练完成 · '+title)
  return true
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
  pkg.value={name:'MRR-v1.2.18.zip',version:'1.2.18',commit:'a182c730',database:'20260715113552 – 20261225142500',hash:'4d6c40b0'.repeat(8),real:false,manager:'含 Windows x64 管理器',schema:2}
  log('选择演练包','内置示例，不代表真实 ZIP 校验结果')
 }
 const center={
  begin:async()=>blocked.value?null:Object.fromEntries(fields.filter(r=>!r.masked).map(r=>[r.key,config.value[r.key]])),
  submit:(changes,reason)=>perform('save',Object.fromEntries(Object.entries(changes).map(([key,value])=>[key,fields.find(x=>x.key===key)?.masked?true:value])),reason),
  accept:async keys=>{
   if(blocked.value||!state.running||state.review.state!=='review'||!state.review.keys.every(k=>keys.includes(k)))return false
   track('配置验收','核实验收',keys);state.review={...state.review,state:'accepted'}
   log('配置验收','逐项人工核实验收完成');toast('已模拟确认配置效果');return true
  },
  probe:async()=>{track('复核数据库','读取主库',['spring.datasource.url']);return true},
  history:async(day,kind,result,page)=>{
   const rows=events.value.filter(x=>(!day||x.time.startsWith(day))&&(!kind||kind===x.task)&&(!result||x.result===result))
   return {count:rows.length,bad:0,rows:rows.slice(page*30,page*30+30)}
  },
  report:x=>window.go.main.Desktop.DemoOperationReport(x.task,x.phase,x.result,x.time)
 }
 return {track,duty,center,field,backups,upgrades,record:log,page,scenario,history,stamp,state,config,pkg,error,busy,zipBusy,notice,readOnly,blocked,badge,toast,go,reset,refresh,canDeploy,perform,checkZIP,sample}
}
