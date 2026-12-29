// Mac fixtures never call the server or register tasks. The native report
// receives bounded counts only. It supplies the same TXT preview and bytes.
export function demoDuty(state,scenario){
 let data,sequence=0
 const stamp=(mins=0)=>{const t=new Date(Date.now()-mins*60000);return new Date(t.getTime()-t.getTimezoneOffset()*60000).toISOString().slice(0,19).replace('T',' ')}
 function event(title){data.events.unshift({time:stamp(),title,operator:data.current})}
 function alert(code,name,evidence,priority='紧急',before=5){
  const a={id:'D'+ ++sequence,code,name,evidence,priority,first:stamp(before),last:stamp(),hits:code==='ba01'?3:1}
  data.alarms.push(a);data.events.push({time:a.first,title:'新告警 · '+name,operator:''})
 }
 const active=code=>data.alarms.find(x=>x.code===code&&!x.closed)
 function reset(){
  const mode=scenario.value,offline=mode==='offline',sample=mode==='duty'||mode==='watching',late=mode==='overdue'
  const initial=['fresh','ports'].includes(mode),enabled=mode!=='setup'&&!initial,limits=mode!=='noRules'&&enabled
  data={enabled,current:'演练管理员',last:stamp(offline?17:0),stale:offline,heart:enabled?stamp(offline?17:0):'',signal:enabled?'提醒任务运行中':'未启用关窗值守',test:'未测试',
   rules:{minutes:5,images:enabled,database:enabled,limits},alarms:[],disks:[],events:[],probes:[],
   proof:{external:1,unverified:0,generated:stamp(late?1860:450),checked:stamp(late?1845:435),drill:stamp((late||sample?36:10)*1440),same:false}}
  if(initial){
   data.proof={external:0,unverified:0,generated:'',checked:'',drill:'',same:false}
   data.last=''
  }
  if(sample){
   alert('ba01','影像节点 01','连接超时 · 3 秒')
   alert('disk-D','D 盘可用空间','剩余 12%','预警',70)
  }
  if(late){alert('backup','备份时效','最近可信备份已超过 24 小时');data.alarms[0].owner=data.alarms[0].ack='上班管理员'}
  if(late||sample)alert('drill','隔离演练','距最近成功演练 36 天','预警',160)
  if(offline)alert('monitor','后台巡检心跳','超过两个巡检周期没有新心跳')
  refresh()
  data.events.unshift({time:data.last,title:offline?'最后一次巡检结果':'本轮巡检完成',operator:''})
 }
 function refresh(){
  const d=data
  const slow=!!active('ba01')&&!active('ba01').fixed
  const probe=(id,name,group,note,key='',state='通过')=>{d.probes.push({id,name,group,note,key,state})}
  d.probes=[];d.disks=[]
  const stopped=!state.running
  for(const [id,name] of [['entry','入口网关'],['backend','MRR 后端']]){
   const down=stopped||state.fault&&id==='backend'||state.single&&id==='backend'
   probe(id,name,'基础服务',down?'服务未运行':id==='entry'?(state.paused?'维护响应 503':'入口可用'):'健康与版本一致','',down?'异常':'通过')
   if(down&&!active(id))alert(id,name,'服务未运行')
  }
  const db=d.rules.database
  probe('db','PostgreSQL 16','基础服务',db?'主库 · 版本与表通过':'需批准只读目标','spring.datasource.url',db?'通过':'未授权')
  for(const k of ['01','02','03']){
   const bad=slow&&k==='01'
   probe('ba'+k,'影像节点 '+k,'影像调阅',!d.rules.images?'目标未经授权':bad?'连接超时 · 3 秒':'连接可达 · 42 ms','image.server-url-ba'+k,!d.rules.images?'未授权':bad?'异常':'通过')
  }
  probe('ocr','OCR 任务','识别与导出',db?'队列可查 · 活动 0，暂停 0':'无只读队列证据','ocr.runtime.max-workers',db?'通过':'未检查')
  probe('export','导出暂存','识别与导出','仅确认本机目录存在','archive.export.temp-directory')
  for(const [id,name,total,points] of [['C','安装与日志',256,[119,119,118,116,114,114,112]],['D','导出暂存',500,[149,132,135,108,96,73,active('disk-D')&&!active('disk-D').fixed?60:162]],['E','数据库备份',1000,[605,590,586,568,544,532,510]]]){
   const free=points.at(-1)
   d.disks.push({id,name,total,free,points:points.map((free,i)=>({day:stamp((6-i)*1440).slice(0,10),free}))})
   probe('disk-'+id,id+' 盘可用空间','容量保障','剩余 '+Math.round(free/total*100)+'%','',!d.rules.limits?'未设规则':free/total<.15?'异常':'通过')
  }
  for(const [id,name,key] of [['backup','备份时效','generated'],['drill','隔离演练','drill']]){
   const a=active(id)
   if(a?.fixed){d.proof[key]=stamp();if(id==='backup'){d.proof.checked=stamp();d.proof.same=false}else d.proof.same=true}
   probe(id,name,'容量保障',a&&!a.fixed?a.evidence:d.proof[key],'',!d.rules.limits?'未设规则':a&&!a.fixed?'异常':'通过')
  }
 }
 async function read(){refresh();return structuredClone(data)}
 async function act(root,op,id,options){
  const a=data.alarms.find(x=>x.id===id.split('|')[0]),who=data.current
  if(op==='takeover'&&a&&a.owner===id.split('|')[1]){
   event('已确认接手，须由接班人复查 · '+a.name);data.events[0].previous=a.owner
   a.owner=who;a.verified='';a.needsCheck=true
  }else if(op==='enable'||op==='rules'){
   data.rules={...options}
   if(op==='enable'){data.enabled=true;data.heart=stamp();data.signal='提醒任务运行中';data.test='未测试'}
   for(const x of data.alarms)x.verified=''
   event(op==='enable'?'已模拟启用关窗值守':'已更新巡检授权和时效规则')
  }else if(op==='disable'){data.enabled=false;data.signal='未启用关窗值守';data.heart='';data.stale=false;data.test='已停用';data.silenced='';event('已停用值守，保留记录')}
  else if(op==='scan'){
   await new Promise(resolve=>setTimeout(resolve,320))
   data.last=stamp()
   if(active('monitor')?.fixed){data.heart=stamp();data.stale=false}
   refresh()
   for(const x of data.alarms.filter(a=>!a.closed)){
    if(x.owner===who)x.needsCheck=false
    const result=data.probes.find(p=>p.id===x.code)
    if(!data.stale&&(result?.state==='通过'||x.code==='monitor'&&x.fixed))x.verified=stamp()
    else{x.verified='';if(result?.state==='异常')x.hits++}
   }
   event('已复查依赖、容量和备份')
  }else if(op==='test'||op==='present'||op==='confirmTest'){
   data.test={test:'等待接收',present:'已展示，未确认',confirmTest:'管理员已确认'}[op]
   event('本机提醒测试 · '+data.test)
  }else if(a){
   if(op==='ack'||op==='claim')a.ack=who
   if(op==='claim')a.owner=who
   if(op==='repair')a.fixed=true
   if(op==='resolve'&&a.verified&&a.owner===who)a.closed=stamp()
   if(op==='mute'){data.silenced=id;data.until=stamp(-30)}
   if(op==='unmute'||a.closed&&data.silenced===id){data.silenced='';data.until=''}
   event(({claim:'已认领',ack:'已收到',repair:'已模拟处置，待复查',resolve:'人工验收完成',mute:'已维护 30 分钟',unmute:'结束维护'})[op]+' · '+a.name)
  }
  return read()
 }
 const preview=()=>{
  const rows=data.alarms.filter(x=>!x.closed)
  return window.go.main.Desktop.DemoDutyReport(rows.length,rows.filter(x=>!x.verified&&x.owner).length,rows.filter(x=>x.verified).length,data.enabled,data.stale)
 }
 return {read,reset,act,preview}
}
