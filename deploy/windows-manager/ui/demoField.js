// Bundled only into the local Mac preview.
export function demoField(s,scene){
 const stamp=(mins=0)=>new Date(Date.now()-mins*60000).toLocaleString('sv-SE',{hour12:false}).replace(',','')
 const sample=(id,external,age)=>({id,external,time:stamp(age),size:external?251658240:263192576,hash:external?'ad9ce143'.repeat(8):'82f1254d'.repeat(8),checked:stamp(age),independent:external,independentAt:external?stamp(age):'',drill:''})
 let archives=[],seq=0
 return {
  reset(){
   seq=0
   archives=scene.value==='dbdemo'?[sample('a',false,15),{...sample('b',false,1500),drill:stamp(1470)},sample('c',true,3000)]:[]
  },
  incident(){
   const x={time:stamp(),title:'服务与入口一致',level:'ok',action:'',route:'home',advice:'无需修复。',items:[]}
   const add=(name,detail,ok=true)=>x.items.push({name,detail,level:ok?'ok':'warn'})
   const up=s.running&&!s.interrupted,ready=up&&!s.fault
   add('入口网关',s.interrupted?'未注册':up?'运行中 · 注册目录一致':'未运行',up)
   add('业务后端',ready?'运行中 · 注册目录一致':s.single?'已停止 · 注册目录一致':'运行状态待核实',ready)
   add('首装记录',s.interrupted?'注册网关':s.installed?'完成':'暂无',s.installed&&!s.interrupted)
   add('当前版本',s.version?'v'+s.version+' · '+(ready?'运行身份一致':'磁盘清单已核实'):'尚未安装',!!s.version)
   add('上一版本',s.installed&&!s.interrupted?'v1.2.16':'未保留')
   add('配置与维护',s.paused?'关键项通过 · 维护开启':'维护关闭')
   add('后端健康',ready?'UP':s.single?'服务已停止':'未核实',ready)
   add('入口响应',!up?'未核实':s.paused?'维护响应 503':'首页及探针可达',up)
   if(s.single)add('业务与管理端口','空闲')
   if(s.interrupted)return {...x,title:'首装中断 · 网关注册未完成',level:'fail',route:'diagnostics',advice:'先保留目录与密钥。核查服务注册、计划任务和数据库迁移，禁止重复首装。'}
   if(s.single)return {...x,title:'后端已停止，网关保持维护',level:'warn',action:'MRR-Backend',advice:'已核对服务归属、端口与版本。请先确认迁移和备份，再单独启动后端。'}
   if(s.fault)return {...x,title:'运行状态异常，需人工核实',level:'fail',route:s.upgradeFault?'deploy':'diagnostics',advice:'请核实健康、版本与数据库迁移，保留现场。'}
   if(!s.installed||!s.running)return {...x,title:s.installed?'两项服务均已停止':'尚未安装',level:'warn',advice:s.installed?'确认停机是否在计划内，再从概览启动。':'请先执行环境预检。',route:s.installed?'home':'diagnostics'}
   if(s.paused)return {...x,title:'维护中，等待验收',advice:'请核实业务、迁移与备份，再从概览手动恢复访问。'}
   return x
  },
  recover(){
   if(!s.single)throw '现场已变化'
   s.fault=false;s.single=false;s.paused=true
   return '后端启动完成，入口仍在维护。'
  },
  exceptions:()=>s.exceptions,
  tasks(){
   if(scene.value==='unknownTasks')return {state:'unknown',time:stamp(),reason:'无法取得汇总，请 DBA 核对只读账号和连接权限。',items:[]}
   const busy=scene.value==='busy'
   const items=['病案导出','OCR 批次','迁移任务','迁移中的影像','智能分类','病案清单','数据质控','迁移执行锁','盘点与一键检查执行锁'].map((name,i)=>({name,queued:busy&&i===1?2:0,inFlight:busy&&i===0?1:0,oldest:busy&&i<2?stamp(i?26:9):''}))
   return {state:busy?'busy':'clear',databaseCheck:'IDLE',items,time:stamp()}
  },
  archives:()=>archives.slice(0,50),
  action(root,op,id,sha){
   let a=archives.find(r=>r.id===id)
   if(op==='create'||op==='register')a=sample('demo'+(++seq),op==='register',0)
   if(sha&&sha.toLowerCase()!==a.hash)throw '独立摘要与演练归档不符。'
   if(op==='register')a.independent=!!sha
   if(op==='register'||op==='create')archives.unshift(a)
   if(op==='drill'&&!a.external)a.drill=stamp()
   if(sha)a.independent=true
   a.independentAt=a.independent?stamp():''
   a.checked=stamp()
   return '操作演练完成，未连接数据库或读写备份文件。'
  }
 }
}
