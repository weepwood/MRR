// Only the test window receives a simulated desktop bridge.
const {webkit,chromium}=require('playwright')
const assert=require('node:assert/strict')
const path=require('node:path'), fs=require('node:fs')
const schema=JSON.parse(fs.readFileSync(process.env.MRR_TEST_SCHEMA))
async function check(engine,name,live=false) {
 const b=await engine.launch({headless:true})
 try {
 const p=await b.newPage({viewport:{width:1152,height:792},locale:'zh-CN'})
 const errors=[]
 p.on('pageerror',e=>errors.push(e.message))
 await p.route('**/*',r=>{
   const u=new URL(r.request().url())
   if(u.origin!=='http://preview.local'){errors.push(u.origin);return r.abort()}
   const file=path.resolve(__dirname,'web',live?'windows':'mac',u.pathname==='/'?'index.html':u.pathname.slice(1))
   if(!file.startsWith(path.resolve(__dirname,'web')+path.sep))return r.abort()
   return r.fulfill({path:file})
 })
 p.setDefaultTimeout(5000)
 if(live)await p.addInitScript(s=>{
  window.calls=[]
  const current={root:'C:/Site',host:'LOCAL-TEST',admin:false,version:'2.0.1',commit:'abcdef012345',
   backend:'运行中',gateway:'运行中',running:true,health:'UP',identity:'一致',maintenance:'关闭',entry:'首页及探针可达',
   summary:'服务已核实',business:'18045',web:'80',management:'18046',free:'55 GiB',settings:{'spring.datasource.password':'已隐藏'}}
  let picked=false
  const read=async()=>({...current,denied:!current.admin?{save:'只读',stop:'只读'}:picked?{}:{install:'选择 ZIP',deploy:'选择 ZIP'}})
  window.runtime={EventsOn:()=>()=>{},Quit:()=>{}}
  window.go={main:{Desktop:{Schema:async()=>({...s,live:true}),Check:async()=>'',PickZIP:async()=>{
    picked=true;return {version:'2.0.2',hash:'a'.repeat(64),commit:'b'.repeat(40),schema:2,database:'20260715113552 – 20261225142500',name:'fixture.zip',size:1048576,files:12}
  }},Live:{
    DatabaseHealth:async root=>{window.dbRead=root;return {port:'5432',listener:true,connected:true,version:'16.16',sessions:5,max:100,waiting:1,long:0}},
    RecoveryTimes:async root=>({drives:['C','D'],source:'D',recommended:'D',windows:[{id:'copy',from:1000000000,until:1000020000,size:2**32}]}),
    CheckRecovery:async(...args)=>{window.pre=args;return {token:'proof',free:2**37,need:2**34,segments:2}},
    RecoverIsolated:async(...args)=>{window.trial=args;return {drive:'D',id:'result',verified:true,stopped:true,target:'target',last:'last'}},
    AcceptRecovery:async(...args)=>{window.checked=args},
    LocalDatabase:async(root,op,token)=>({database:'imgapi',port:'5432',checked:op!=='identify',token:op==='check'?'ok':'',ready:op==='authorize'&&token==='ok',version:'16.16',sessions:5,max:100,bytes:10000}),
    ReadLocalVault:async()=>({attached:true,spec:{host:'127.0.0.1',database:'imgapi',port:'5432',drive:'D',clock:'02:00',weekday:7,keep:0}}),
    LocalVaultAction:async(root,op,id,spec)=>({id:'sample',spec,attached:true,ready:op==='check',enabled:op==='enable',stream:true,covered:true,copies:[{time:'12:00',bytes:32000}]}),
    ReadVault:async()=>window.vaultState||{},
    VaultAction:async(op,id,spec)=>{
     window.vaultCalls??=[]
     window.vaultCalls.push(op)
     if(op==='enable')return window.vaultState={id:'demo',spec,enabled:true,stream:true,covered:true,copies:[{time:'12:00',id:'1',bytes:325444}]}
     return window.vaultState={spec,enabled:false,prepared:true,ready:op==='check'}
    },
    ReadPlan:async mode=>window.planStore?.[mode]||{},
    ClientAccess:async address=>({ok:true,address,time:'10:00',millis:45,steps:[{name:'院内地址',detail:'入口通过',level:'ok'}]}),
    ChangePlan:async(mode,op,root,revision,value)=>{
     window.planStore??={}
     window.planCalls??=[]
     window.planCalls.push([mode,op,root,revision,value])
     return window.planStore[mode]={enabled:op==='enable',...(mode==='--backup-daily'?JSON.parse(value):{address:value}),revision:'test'}
    },
    History:async()=>({rows:[{id:'test',operator:'S-1-5-18',keys:['logging.level.root'],task:'保存配置',phase:'备份与写入',result:'ok'}],count:1,bad:0}),
    ProbeConfiguredDB:async(...a)=>{window.checked=a;return '已复核主库'},
    AcceptConfig:async(...a)=>{window.accepted=a;current.review={state:'accepted',keys:a[2]};return '验收通过'},
    Workload:async()=>({state:'clear',time:'11:18',items:[]}),Exceptions:async()=>[],
    Incident:async()=>({title:'网关已停止',action:'MRR-Gateway',items:[]}),
    RecoverService:async(r,id)=>{window.recovered=[r,id];return '单项恢复完成'},
    Archives:async()=>[],ArchiveAction:async(r,op,id,digest)=>{window.archive=[r,op,id,digest];return '整库备份成功'},
    Upgrades:async()=>[],Backups:async()=>[{id:'fake',time:'11:12',valid:true,state:'完整'}],PreviewRestore:async()=>({token:'checked',rows:[{title:'全局日志',before:'WARN',after:'INFO'}]}),Restore:async(r,t)=>{window.restore=[r,t];return '恢复完成'},Status:read,LoadRoot:async path=>{
   current.root=path;current.admin=true;current.fresh=path.endsWith('New');picked=false
   return read()
  },CheckPortChange:async(root,orig,input)=>['@webPort','@appPort','@managementPort'].map(k=>({port:input[k],state:orig[k]===input[k]?'保持不变':'可用'})),
   ChangePorts:async(root,base,input,id)=>{
    window.portArgs=[root,base,input,id]
    if(!id){current.previousPorts=base;current.portChange='sample';current.web=input['@webPort']}
    else{current.web='80';current.previousPorts=null;current.portChange=''}
    current.maintenance='开启';current.entry='维护响应 503'
    return '切换验证完成'
   },CheckInstallPorts:async(root,ports)=>{
    window.portCheck=[root,Object.keys(ports).sort()]
    return ['@webPort','@appPort','@managementPort'].map(k=>ports[k]==='80'?{port:'80',state:'已占用',suggestion:'8080'}:{port:ports[k],state:'可用'})
  },Edit:async()=>({token:'session',base:{'spring.datasource.username':'fixture'}}),
  Run:async(id,root,hash,token,inputs)=>{
   if(id==='install')window.installedPorts=[inputs['@webPort'],inputs['@appPort'],inputs['@managementPort']]
   window.calls.push([id,root,hash,token,inputs['spring.datasource.password']==='secret-fixture'])
   if(id==='save')current.review={state:'review',id:'review',keys:['spring.datasource.password']}
   return '操作已确认'
  }}}}
 },schema)
 else await p.addInitScript(s=>{
  window.go={main:{Desktop:{Schema:async()=>s,Check:async(v,b,fresh)=>fresh&&!v['image.password']?'缺少演练口令':'',
  PickZIP:async()=>({error:'摘要不匹配'})}}}
 },schema)
 await p.addInitScript(()=>{
  window.addEventListener('DOMContentLoaded',()=>{
   Object.assign(window.go.main.Desktop,{
    Diagnose:async q=>{if(window.stopCheck)throw Error();return ({scenario:window.scanScene=q.scenario,id:'safe',time:'10:11',demo:!q.root,fresh:!q.installed,text:'脱敏报告正文',items:!q.installed?
     ['SVC-01','NET-01','NET-02','NET-03','ENV-01','ENV-02','ENV-03','ENV-04','ENV-05','ENV-06','PKG-01'].map(code=>({
      code,level:code==='ENV-05'&&q.java==='missing'?'fail':'ok',name:code,detail:'JDK 检查',advice:'请重填 JDK'
     })):q.scenario==='blank'||!q.root&&window.mockHealthy?
     [{code:'WEB-01',name:'网页启动资源',level:q.scenario==='blank'?'fail':'ok',detail:'启动脚本检查'},
      ...['SVC-01','SVC-02','SVC-03','APP-01','APP-02','VER-01','VER-02','CFG-01','ENV-04'].map(code=>({code,name:code,level:'ok'}))]:[
     {level:'ok',code:'ENV-01',name:'运行权限',detail:'核实成功'},
     {level:'fail',code:'NET-01',name:'入口端口',detail:'端口被占用',advice:'排查冲突',page:'deploy'}
    ]})},
    SetDraft:v=>{window.dirty=v},
    DemoDutyReport:async()=>({id:'duty',text:'脱敏交接演练'}),
    DutyReport:async()=>({id:'duty',text:'脱敏值守摘要'}),
    DemoOperationReport:async()=>({id:'demo',text:'演练摘要'}),
    OperationReport:async()=>({id:'op',text:'交接摘要'}),
    SaveReport:async id=>{window.saved=id;return true}
   })
   if(window.go.main.Live){
    const watch={enabled:false,proof:{},rules:{minutes:5,images:false,database:false,limits:false},last:'',heart:'',signal:'未启用关窗值守'}
    Object.assign(window.go.main.Live,{
     Watch:async()=>({...watch}),
     WatchAction:async(root,op,id,rules)=>{
      window.watchArgs=[root,op,id,rules]
      if(op==='enable')Object.assign(watch,{enabled:true,rules})
      if(op==='test')watch.test='等待接收'
      return {...watch}
     }
    })
   }
   if(window.go.main.Live)window.go.main.Live.ValidateDatabase=async(root,hash,input)=>{
    window.probed=[root,hash,Object.keys(input).sort()]
    return {level:'ok',code:'DB-01',detail:'只读验证已完成'}
   }
  })
 })
 await p.goto('http://preview.local/')
 const seen=async text=>p.getByText(text,{exact:false}).first().waitFor({state:'visible'})
 const button=s=>p.getByRole('button',{name:s,exact:true}).first()
 const click=async s=>{
  const root={运行:'run',备份:'protect',排查:'trouble',设置:'settings'}[s]
  if(root)return p.locator('nav [data-page='+root+']').click()
  const id={配置:'config',配置管理:'config',数据库备份:'archives',安装与部署:'deploy',部署新版本:'deploy',服务控制:'home',操作记录:'logs',检查与诊断:'diagnostics',故障恢复:'incident',运维概览:'duty',业务巡检:'scan',告警中心:'alerts',后台值守:'watch',容量与备份:'storage',值班交接:'shift',业务任务:'tasks',客户端检测:'client',数据库管理:'single',本机物理备份:'localVault',异机备份:'vault',定时备份:'daily',备份与恢复:'copies',更换端口:'ports',数据库健康诊断:'health',误删:'pick'}[s]
  if(id){
   await p.locator('.findTask').click()
   await p.locator('.finder input').fill(({部署新版本:'部署',备份与恢复:'配置历史'})[s]||s)
   await p.locator('#found [data-route='+id+']').click()
   if(s==='配置管理'&&await button('全部配置').count())await button('全部配置').click()
   return
  }
  await button(s).click()
 }
 const menuBox=p.locator('.menuPopup')
 async function inBounds(){
  await menuBox.waitFor()
  const fits=await menuBox.evaluate(el=>{
   const r=el.getBoundingClientRect()
   return r.left>=0&&r.right<=innerWidth+1&&r.top>=0&&r.bottom<=innerHeight+1&&el.clientWidth>=el.scrollWidth-1&&el.contains(document.elementFromPoint(r.left+10,r.top+10))
  })
  if(!fits)console.log(name,await menuBox.evaluate(el=>{
   const r=el.getBoundingClientRect()
   return [r.toJSON(),el.clientWidth,el.scrollWidth,document.elementFromPoint(r.left+10,r.top+10)?.tagName,getComputedStyle(el).position]
  }))
  assert.ok(fits)
 }
 const option=s=>p.getByRole('option',{name:s,exact:true})
 const scene=async s=>{
  await p.locator('#scene').click()
  const option=p.locator('[role=option][data-value="'+s+'"]')
  const same=await option.getAttribute('aria-selected')==='true'
  await option.click()
  if(same)await button('重置当前场景').click()
 }
 const action=async(s,q)=>{await click(s);await p.locator('dialog[open]').getByRole('button',{name:q,exact:true}).click();await p.locator('.overlay').waitFor({state:'detached'})}
 const row=k=>p.locator('tr[data-key="'+k+'"]')
 const form=p.locator('dialog[open]')
 async function edit(k,v){
  await row(k).locator('.edit').click()
  const input=form.locator('.entry').first()
  if(k.endsWith('password'))assert.equal(await input.inputValue(),'')
  await input.fill(v);await click('暂存修改')
  await form.waitFor({state:'hidden'})
 }
 async function save(){
  await p.locator('.heading .primary').click();await seen('核对配置变更')
  const risk=form.locator('input[type="checkbox"]')
  if(await risk.count()){
   assert.ok(await form.locator('.primary').isDisabled());await risk.check()
  }
  await click('确认保存');await p.locator('.overlay').waitFor({state:'detached'})
 }
 await seen(live?'LOCAL-TEST':'服务运行正常')
 assert.deepEqual(await p.locator('nav button').allTextContents(),['运行概览','故障排查','备份与恢复','设置与升级'])
 const styles=await p.locator('nav button').evaluateAll(rows=>rows.map(row=>{
  const r=row.getBoundingClientRect(),icon=row.querySelector('svg').getBoundingClientRect()
  const s=getComputedStyle(row)
  return [r.x,r.width,r.height,icon.x,icon.width,s.fontSize,s.gap,s.borderTopWidth,s.borderRadius].join('/')
 }))
 assert.equal(new Set(styles).size,1)
 async function recoveryWalk(){
  await click('排查');await p.locator('[data-to=health]').click()
  await seen('身份与连接')
  assert.equal(await p.locator('.healthItem').count(),6)
  if(live)assert.equal(await p.evaluate(()=>window.dbRead),'C:/Existing')
  await click('备份');await click('按时间恢复')
  const time=p.getByLabel('目标时间',{exact:true})
  await time.waitFor()
  const was=await time.inputValue()
  await time.fill('25:00:05')
  assert(await button('检查恢复条件').isDisabled())
  await time.fill(was)
  await click('检查恢复条件');await seen('恢复前检查')
  if(live)await seen('恢复盘与正式数据库共用分区')
  if(live)assert.deepEqual(await p.evaluate(()=>window.pre),['C:/Existing','copy',1000020000,'D'])
  await click('一键恢复到临时库');await click('取消')
  assert.equal(await p.evaluate(()=>window.trial),undefined)
  await click('一键恢复到临时库');await click(live?'确认隔离恢复':'开始演练')
  await seen('临时库已只读核实并停止')
  if(live)assert.deepEqual(await p.evaluate(()=>window.trial),['C:/Existing','proof'])
  assert(await button('登记人工验收').isDisabled())
  for (const box of await p.locator('.restoreFlow .pad label input').all())await box.check()
  await click('登记人工验收');await seen('已登记人工验收')
  if(live)assert.deepEqual(await p.evaluate(()=>window.checked),['C:/Existing','result',[true,true,true]])
  await click('运行')
 }
 if(!live){
  await recoveryWalk()
  await scene('lost');await seen('误删前 1 分钟')
  await click('选用此备份')
  assert.equal(await p.locator('.copyList .picked p').innerText().then(s=>s.slice(0,10)),'2026-12-20')
  for(const width of [908,1152]){
   await p.setViewportSize({width,height:width<1000?634:792})
   assert.ok(await p.evaluate(()=>[...document.querySelectorAll('main,.restoreFlow,article,.foot,.fields')].every(el=>el.scrollWidth<=el.clientWidth+2)))
  }
  await p.keyboard.press('Control+k');await p.locator('.finder input').fill('误删');await p.keyboard.press('Enter');await seen('希望回到什么时候')
  await click('最近候选时间');await seen('此时误删已发生')
  await scene('gap');await click('按时间恢复');await seen('后续缺段')
  await p.getByLabel('目标时间',{exact:true}).fill('14:25:00')
  assert(await button('检查恢复条件').isDisabled())
  await scene('damage');await click('误删');await seen('禁止在故障盘')
  assert(await button('检查恢复条件').isDisabled())
  await scene('space');await click('按时间恢复');await click('检查恢复条件');await seen('空间不足，请返回')
  assert(await button('一键恢复到临时库').isDisabled())
  await scene('dump');await click('按时间恢复');await seen('单库导出不能按时间回放')
  await scene('short');await click('按时间恢复');await click('检查恢复条件');await click('一键恢复到临时库');await click('开始演练');await seen('未能到达目标时间')
  await scene('running')
  await click('操作记录')
  await p.setViewportSize({width:908,height:634})
  assert.equal(await p.locator('select,input[type=date]').count(),0)
  const first=p.getByRole('tab',{name:'演练记录'}),second=p.getByRole('tab',{name:'本次会话'})
  await first.press('ArrowRight');await seen('本次会话最多显示')
  assert.equal(await second.getAttribute('aria-selected'),'true')
  await second.press('Home');await p.locator('.kindPicker').waitFor()
  await p.locator('.kindPicker').click();await inBounds()
  const input=p.getByRole('combobox',{name:'搜索操作类型'})
  assert.ok(await p.getByRole('listbox').evaluate(el=>el.clientHeight<=245&&el.scrollHeight>el.clientHeight))
  await input.fill('不存在的筛选项');await seen('没有匹配项')
  await input.fill('更换');await input.press('Enter')
  await seen('没有匹配的记录')
  await click('重置')
  const result=p.locator('.resultPicker')
  await result.press('Enter');await inBounds();await p.keyboard.press('End');await p.keyboard.press('Enter')
  assert.equal(await result.innerText(),'已取消')
  await result.click();await p.keyboard.press('ArrowUp');await p.keyboard.press('Escape')
  assert.equal(await result.innerText(),'已取消')
  await p.locator('.dateTrigger').click();await inBounds()
  const day=await p.locator('.calendar [aria-current=date]').getAttribute('aria-label')
  await p.keyboard.press('ArrowLeft');await p.keyboard.press('ArrowRight');await p.keyboard.press('Enter')
  assert.equal(await p.locator('.dateTrigger').innerText(),day)
  await click('重置')
  await result.click();await p.locator('main h1').click();await menuBox.waitFor({state:'detached'})
  await p.locator('#scene').click();await inBounds();await p.keyboard.press('Escape')
  await click('配置');assert.equal(await p.locator('.cfg tbody tr').count(),7)
  const group=p.locator('[aria-label=配置分组]')
  await group.click();await inBounds();await p.getByRole('option').nth(1).click()
  assert.ok((await p.locator('.cfg tbody tr').count())>0)
  await group.click();await option('全部分组').click()
  await p.locator('[aria-label=配置状态]').click();await option('可编辑').click()
  assert.equal(await p.locator('.cfg tbody tr').count(),19)
  const log=row('logging.level.root')
  await log.locator('.quickedit').click();await log.locator('.entry').click();await inBounds()
  await p.keyboard.press('Escape');assert.equal(await log.locator('.entry').count(),1)
  await log.locator('.entry').press('Escape')
  await log.locator('.edit').click();await form.locator('.entry').click();await inBounds()
  await p.keyboard.press('Escape');assert.ok(await form.isVisible())
  await form.locator('.entry').click();await option('WARN').click();await click('暂存修改')
  await p.locator('.heading .primary').click();await form.locator('[aria-label=变更原因]').click();await inBounds()
  await option('故障处理').click();assert.equal(await form.locator('[aria-label=变更原因]').innerText(),'故障处理')
  await form.locator('.close').click();await click('撤销全部草稿')
  await click('只看常用')
  await p.setViewportSize({width:1152,height:792})
  await click('配置')
  await row('server.port').locator('.portAction').click();await seen('保持不变');await click('取消')
  await p.getByLabel('搜索配置').fill('spring.datasource.password')
  assert.equal(await p.locator('.cfg tbody tr').count(),1)
  await click('更换端口');await seen('保持不变');await p.fill('#p0','5432');await click('改用 8080')
  await p.fill('#p1','28045');await click('核对变更');await seen('确认更换端口')
  await click('模拟更换端口');await seen('端口变更待核实');await seen('http://127.0.0.1:8080/')
  await click('还原原端口');await click('确认还原');await seen('维护中，暂未开放访问')
  await action('恢复访问','恢复访问');await seen('服务运行正常');await seen('http://127.0.0.1/')
 }
 await click('检查与诊断')
 await seen('排查冲突')
 await click('异常 1')
 assert.equal(await p.locator('.findings li').count(),1)
 await click('预览脱敏报告')
 await seen('脱敏报告正文')
 assert.equal(await p.evaluate(()=>window.saved),undefined)
 await p.keyboard.press('Escape')
 await click('预览脱敏报告');await click('另存为 TXT')
 await seen('脱敏报告已保存')
 assert.equal(await p.evaluate(()=>window.saved),'safe')
 await click('服务控制')
 if(live){
  await seen('LOCAL-TEST')
  assert.equal(await p.locator('#scene').count(),0)
  assert.ok(!/演练|模拟|MRR-DEMO/.test(await p.locator('body').innerText()))
  assert.ok(await p.getByRole('button',{name:'停止 MRR'}).isDisabled())
  await click('配置管理');await seen('已隐藏')
  await p.getByLabel('搜索配置').fill('spring.datasource.password')
  assert.equal(await p.locator('.cfg tbody tr').count(),1)
  await p.getByLabel('搜索配置').fill('')
  assert.equal(await p.locator('.cfg .edit').count(),0)
  await click('客户端检测');await seen('以管理员身份打开')
  assert.equal(await p.locator('#entryURL').count(),0)
  await click('运行')
  await click('数据库健康诊断');await seen('请用管理员身份载入');assert.equal(await p.evaluate(()=>window.dbRead),undefined)
  await click('运行');await p.fill('#root','C:/Existing');await click('载入');await seen('管理员模式')
  await recoveryWalk()
  await click('配置');await click('数据库管理');await seen('imgapi');await click('检查现有数据库');await click('配置专用账号')
  await p.locator('.single input[type=password]').fill('test-fixture');await click('核对并授权')
  await click('本机物理备份');await seen('本机数据库与备份位置')
  assert.equal(await p.locator('#vaultHost').count(),0)
  await click('检查连接');await click('启用本机物理备份');await seen('本机物理备份运行中')
  await click('备份');await click('异机备份')
  await p.fill('#vaultHost','192.168.1.18');await click('准备目录');await click('检查连接');await click('启用异机备份')
  await seen('异机备份运行中');await click('停用计划');await seen('已撤销授权')
  assert.deepEqual(await p.evaluate(()=>window.vaultCalls),['prepare','check','enable','disable'])
  await click('备份');await click('定时备份');await click('周三');await p.check('#rolling');await p.fill('#copies','6');await click('启用定时备份');await seen('下次计划')
  await click('停用计划');await seen('计划已停用')
  await click('客户端检测');await p.fill('#entryURL','http://10.0.0.2:8080');await click('立即检测')
  await click('启用异机提醒');await seen('最近自动检查')
  assert.deepEqual(await p.evaluate(()=>window.planCalls),[
   ['--backup-daily','enable','C:/Existing','','{"clock":"02:00","weekday":3,"keep":6}'],
   ['--backup-daily','disable','C:/Existing','test','{"clock":"02:00","weekday":3,"keep":6}'],
   ['--client-watch','enable','','','http://10.0.0.2:8080']
  ])
  await click('运行')
  await p.fill('#root','C:/Other');await seen('状态待核实')
  assert.ok(await button('一键体检').isDisabled())
  await p.fill('#root','C:/Existing');await click('载入')
  await click('配置');await click('更换端口');await p.fill('#p0','8090')
  await click('核对变更');await click('进入维护并更换');await seen('端口变更待核实')
  assert.equal(await p.evaluate(()=>window.portArgs[2]['@webPort']),'8090')
  await click('还原原端口');await click('确认还原');await seen('切换验证完成')
  assert.deepEqual(await p.evaluate(()=>window.portArgs),['C:/Existing',{},{},'sample'])
  await click('后台值守');await click('启用后台值守')
  assert.equal(await form.locator('input:checked').count(),0)
  await form.locator('input').last().check()
  await click('确认启用');await seen('等待后台任务首次巡检')
  assert.deepEqual(await p.evaluate(()=>window.watchArgs),['C:/Existing','enable','',{minutes:5,images:false,database:false,limits:true}])
  await click('测试本机提醒');await click('发送测试提醒');await seen('等待接收')
  await click('运维概览');await click('交接预览');await seen('脱敏值守摘要');await p.keyboard.press('Escape')
  await click('业务任务');await click('检查任务');await seen('已核对的任务均空闲')
  await click('故障恢复');await click('仅启动网关');await seen('单项恢复完成')
  assert.deepEqual(await p.evaluate(()=>window.recovered),['C:/Existing','MRR-Gateway'])
  await click('数据库备份');await click('立即备份');await seen('整库备份成功')
  assert.deepEqual(await p.evaluate(()=>window.archive),['C:/Existing','create','',''])
  await click('服务控制');await click('停止 MRR');await seen('操作已确认')
  await click('配置管理')
  assert.equal(await p.locator('.cfg .edit').count(),19)
  await click('复核已保存数据库');await seen('已复核主库')
  assert.deepEqual(await p.evaluate(()=>window.checked),['C:/Existing'])
  await edit('spring.datasource.password','secret-fixture')
  assert.ok(await p.locator('#root').isDisabled())
  await save();await seen('逐项验收')
  assert.ok(!(await p.locator('body').innerText()).includes('secret-fixture'))
  await click('逐项验收');await form.locator('input').check();await click('确认验收');await seen('验收通过')
  assert.deepEqual(await p.evaluate(()=>window.accepted),['C:/Existing','review',['spring.datasource.password']])
  await click('操作记录');await click('详情');await click('预览脱敏摘要');await seen('交接摘要')
  await click('另存为 TXT');await seen('已另存脱敏 TXT')
  assert.equal(await p.evaluate(()=>window.saved),'op')
  await form.locator('.close').click();await click('配置管理')
  await click('备份与恢复');await p.locator('.backup-list button').first().click();await click('恢复 1 项');await seen('恢复完成')
  assert.deepEqual(await p.evaluate(()=>window.restore),['C:/Existing','checked'])
  await click('安装与部署');await click('选择 ZIP 并校验')
  await p.fill('#expected','e'.repeat(64));await seen('禁止升级')
  await p.fill('#expected','a'.repeat(64))
  for(const box of await p.locator('.prechecks input').all())await box.check()
  await click('一键部署')
  await seen('操作已确认')
  await p.fill('#root','C:/New');await click('载入');await seen('安装到全新服务器')
  await click('改用 8080');await seen('全部可用')
  assert.deepEqual(await p.evaluate(()=>window.portCheck),['C:/New',['@appPort','@managementPort','@webPort']])
  await p.fill('#p1','28045');await p.fill('#p2','28046');await seen('全部可用')
  await click('选择 ZIP 并校验');await seen('11 项通过')
  const jdk=p.locator('.setup input'),oldJDK=await jdk.inputValue()
  await jdk.fill('missing');await seen('当前设置尚未核实')
  assert.ok(await button('填写首装配置').isDisabled())
  await click('重新预检');await seen('请重填 JDK')
  assert.ok(await button('填写首装配置').isDisabled())
  await jdk.fill(oldJDK);await click('重新预检');await click('填写首装配置')
  await click('离线新建 PostgreSQL 16')
  assert.equal(await p.locator('input[id="field-spring.datasource.password"]').count(),0)
  await click('连接已有空库')
  await p.locator('input[id="field-spring.datasource.password"]').fill('dummy-only')
  await click('验证数据库')
  await seen('只读验证已完成')
  assert.deepEqual(await p.evaluate(()=>window.probed),['C:/New','a'.repeat(64),['@jdk','spring.datasource.password','spring.datasource.url','spring.datasource.username']])
  await click('一键安装')
  await seen('操作已确认')
  assert.deepEqual(await p.evaluate(()=>window.installedPorts),['8080','28045','28046'])
  assert.deepEqual(await p.evaluate(()=>window.calls),[
   ['stop','C:/Existing','','',false],['save','C:/Existing','','session',true],
   ['deploy','C:/Existing','a'.repeat(64),'',false],['install','C:/New','a'.repeat(64),'',false]
  ])
  assert.deepEqual(errors,[])
  console.log(name,'Windows view passed with isolated bridge, read-only, root, stop, edit, deploy, first install')
  return
 }
 await seen('服务运行正常')
 await click('备份');await click('本机物理备份');await click('数据库管理');await click('检查现有数据库')
 await click('配置专用账号');await click('模拟授权');await click('本机物理备份')
 assert.equal(await p.locator('#vaultHost').count(),0)
 await p.check('#vaultRetain');await click('检查连接');await action('启用本机物理备份','确认演练');await seen('本机物理备份运行中')
 await click('模拟中断');await seen('备份需要检查');await click('模拟重连');await seen('本机物理备份运行中')
 await click('备份');await click('异机备份');await seen('在独立备份机上设置')
 await p.fill('#vaultHost','127.0.0.1');assert.ok(await button('检查连接').isDisabled())
 await p.fill('#vaultHost','192.0.2.15');assert.ok(await button('检查连接').isDisabled())
 await p.fill('#vaultHost','10.0.0.2')
 await p.check('#vaultRetain');await p.fill('#vaultCount','1');assert.ok(await button('检查连接').isDisabled())
 await p.fill('#vaultCount','2');await click('检查连接');await seen('连接与权限检查通过')
 await p.fill('#vaultTime','04:00');assert.equal(await button('启用异机备份').count(),0)
 await click('检查连接');await click('启用异机备份');await click('取消')
 await action('启用异机备份','确认演练');await seen('异机备份运行中')
 const beforeVault=p.viewportSize()
 for(const [width,height] of [[908,634],[1152,792],[1340,790]]){
  await p.setViewportSize({width,height})
  assert.ok(await p.locator('.vault article').evaluateAll(rows=>rows.every(el=>el.scrollWidth<=el.clientWidth+1)))
 }
 await p.setViewportSize(beforeVault)
 await click('模拟中断');await seen('日志接收中断');assert.ok(await button('立即全量备份').isDisabled())
 await click('模拟重连');await action('立即全量备份','确认演练');await seen('补做全量已完成')
 await action('停用计划','确认演练');await seen('已撤销授权')
 await click('客户端检测');assert.equal(await p.locator('nav button.active').innerText(),'故障排查')
 await click('备份');await click('定时备份');await seen('自动备份数据库')
 assert.equal(await p.locator('#rolling').isChecked(),false)
 assert.equal(await button('周日').getAttribute('aria-pressed'),'true')
 await p.check('#rolling')
 for(const q of ['0','53','1.','-1','']){
  await p.fill('#copies',q);assert.ok(await button('启用定时备份').isDisabled())
 }
 await p.fill('#copies','3');await seen('3 份预计占用')
 await click('周二')
 await p.fill('#backupTime','24:30');assert.ok(await button('启用定时备份').isDisabled())
 await p.fill('#backupTime','03:15');await click('启用定时备份');await click('取消')
 assert.equal(await button('模拟执行一次').count(),0)
 await click('启用定时备份');await click('确认演练');await click('模拟执行一次');await seen('模拟备份已完成')
 await click('运行');await click('备份');await click('定时备份');await seen('每周二 03:15')
 await seen('清理 2 份，保留 3 份滚动备份')
 assert.ok(await button('周三').isDisabled())
 await click('停用计划');await click('确认演练');await seen('计划已停用')
 await click('每天');await p.uncheck('#rolling')
 await click('启用定时备份');await click('确认演练');await seen('每天 03:15')
 await click('停用计划');await click('确认演练');await seen('计划已停用')
 await scene('fresh');await click('客户端检测')
 await p.fill('#entryURL','http://127.0.0.1');await click('立即检测');await seen('另一台电脑')
 await p.fill('#entryURL','http://192.168.2.2');await click('立即检测');await seen('网页访问检查通过')
 await p.fill('#entryURL','http://192.168.2.3')
 assert.ok(await button('启用异机提醒').isDisabled())
 await click('立即检测');await click('启用异机提醒');await click('确认演练')
 await click('测试提醒');await click('确认演练');await seen('测试提醒已收到')
 await click('模拟连续故障');await seen('连续三次失败')
 await click('确认收到');await click('确认演练');await seen('已停止重复弹窗')
 await click('模拟恢复');await seen('连续两次恢复')
 for(const width of [908,1152]){
  await p.setViewportSize({width,height:700})
  assert.ok(await p.locator('.planPanel').evaluate(el=>[el,...el.querySelectorAll('article,.check,.split')].every(x=>x.scrollWidth<=x.clientWidth+1)))
 }
 await click('确认恢复');await click('确认演练');await seen('恢复已验收')
 await click('停用计划');await click('确认演练');await seen('计划已停用')
 await scene('blank');await click('一键体检');await seen('网页可能白屏')
 assert.equal(await p.locator('.manual').count(),0)
 await click('返回运行');await seen('启动脚本异常');await seen('暂缓交付')
 await scene('running');await p.evaluate(()=>window.mockHealthy=true)
 await click('一键体检');await seen('本机功能检查通过')
 for(const item of await p.locator('.manual input').all())await item.check()
 await seen('本页已逐项确认');await click('重新检查');await seen('已确认 0 / 3')
 await click('返回运行');await seen('启动脚本可达')
 await p.evaluate(()=>window.stopCheck=true)
 await click('一键体检');await seen('检查未完成')
 await click('返回运行');await seen('本机体检有待核实项')
 assert.equal(await p.getByText('启动脚本可达').count(),0)
 await p.evaluate(()=>{window.mockHealthy=false;window.stopCheck=false})
 await scene('offline');await click('运行');await seen('巡检结果已过期')
 assert.equal(await p.getByText('主库与业务表通过').count(),0)
 await scene('duty');await seen('无需重启全部服务')
 await seen('3 条告警尚未关闭')
 await p.locator('.todo .task').first().click();await seen('告警中心')
 await scene('duty')
 await click('运维概览')
 await p.locator('.drivePicker').click();await inBounds();await option('C 盘').click()
 assert.equal(await p.locator('.drivePicker').innerText(),'C 盘')
 await click('定位异常');await click('节点维护 30 分钟')
 await seen('结束维护');await form.getByText('结束维护',{exact:false}).click()
 await click('已收到');await click('认领告警');await click('模拟处置完成');await click('重新检查')
 await seen('复查通过')
 assert(await form.getByRole('button',{name:'确认恢复'}).isDisabled())
 await form.locator('input').check();await click('确认恢复');await seen('已记录人工验收')
 await click('告警中心');await seen('2 条未结告警')
 await click('值班交接');await click('交接预览');await seen('脱敏交接演练')
 await click('另存为 TXT');await seen('已另存为 TXT')
 assert.equal(await p.evaluate(()=>window.saved),'duty');await p.keyboard.press('Escape')
 await scene('setup');await click('启用后台值守')
 assert.equal(await form.locator('input:checked').count(),0);await click('确认启用')
 await click('关窗演练');await click('无人登录');await click('模拟产生提醒');await seen('等待接收')
 await click('模拟管理员登录并解锁');await click('展示本机提醒');await click('确认收到');await seen('管理员已确认')
 await p.keyboard.press('Escape');await click('停用值守');await click('确认停用');await seen('启用后台值守')
 await scene('offline');await seen('心跳过期')
 await click('业务巡检');await click('立即巡检');await seen('本轮复查完成');await seen('请先核实后台心跳')
 await scene('noRules');await seen('没有获批的院方阈值')
 await scene('overdue');await seen('已超期')
 await click('告警中心');await click('查看告警');await click('接手告警')
 assert(await form.getByRole('button',{name:'确认接手'}).isDisabled())
 await form.locator('input').check();await click('确认接手');await seen('接手前的证据已失效')
 await click('模拟处置完成');await click('重新检查');await form.getByRole('button',{name:'确认恢复'}).waitFor();await p.keyboard.press('Escape')
 await click('值班交接');await seen('上班管理员 → 演练管理员')
 await scene('duty');await click('业务巡检');await click('定位异常');await click('查看关联配置')
 await row('image.server-url-ba01').waitFor({state:'visible'})
 await scene('duty')
 for (const width of [908,1024,1152,1440]){
  await p.setViewportSize({width,height:width<1000?634:792})
  for (const [index,tab] of ['运维概览','业务巡检','告警中心','后台值守','容量与备份','值班交接','服务控制','业务任务','配置管理','数据库备份','故障恢复','安装与部署','检查与诊断','操作记录'].entries()) {
   await click(tab)
   const overflow=await p.evaluate(()=>[...document.querySelectorAll('main,article,.summary,table,.controls')].filter(el=>el.scrollWidth>el.clientWidth+2).map(el=>el.tagName))
   assert.deepEqual(overflow,[],name+' '+tab+' '+width)
  }
 }
 await click('服务控制')
 await action('停止 MRR','停止'); await seen('启动 MRR')
 await action('启动 MRR','启动');await seen('服务运行正常')
 await action('暂停访问','暂停访问');await seen('恢复访问')
 await action('恢复访问','恢复访问')
 await click('配置管理')
 assert.equal(await p.locator('.cfg .edit').count(),19)
 assert.equal(await p.locator('.cfg tbody tr').count(),54)
 assert.equal(await p.locator('.cfg .quickedit').count(),5)
 const pool=row('spring.datasource.hikari.maximum-pool-size')
 await pool.locator('.view').click();await seen('取值与限制');await form.locator('.close').click()
 await pool.locator('.quickedit').click()
 await pool.locator('.entry').fill('2');await pool.locator('.entry').press('Enter')
 await seen('最少空闲连接不得超过上限')
 await pool.locator('.entry').fill('30');await pool.locator('.entry').press('Enter')
 await seen('草稿 · 原值')
 await click('操作记录');await click('继续编辑')
 assert.ok(await p.evaluate(()=>window.dirty))
 await click('撤销全部草稿')
 await edit('spring.datasource.username','test_account')
 await edit('spring.datasource.password','dummy-secret-test')
 await save()
 assert.ok(!(await p.locator('body').innerText()).includes('dummy-secret-test'))
 assert.ok(!await p.evaluate(()=>window.dirty))
 await seen('配置待重启')
 await click('备份与恢复')
 await p.locator('.backup-list button').first().click()
 await seen('test_account')
 await click('恢复 1 项');await click('确认')
 await seen('配置待重启')
 await scene('recovery');await p.locator('.backup-list button').first().click()
 await seen('保留当前凭据')
 for(const width of [908,1152]){
  await p.setViewportSize({width,height:width<1000?634:792})
  assert.equal(await p.evaluate(()=>[...document.querySelectorAll('main,article,table,.diff,.recovery')].some(el=>el.scrollWidth>el.clientWidth+2)),false)
 }
 await p.getByLabel('含可编辑凭据').check()
 await seen('将更新')
 await click('恢复 4 项');await click('确认');await click('确认恢复凭据')
 await seen('配置待重启')
 await click('安装与部署');await click('使用演练包')
 assert.ok(await p.getByRole('button',{name:'模拟部署'}).isDisabled())
 await action('重启 MRR','重启')
 await seen('配置待验收')
 await click('安装与部署');await click('填入演练摘要')
 for(const box of await p.locator('.prechecks input').all())await box.check()
 assert.ok(await p.getByRole('button',{name:'模拟部署'}).isDisabled())
 await click('配置管理');await click('逐项验收')
 const boxes=await form.locator('input[type=checkbox]').all()
 assert.equal(boxes.length,4);await boxes[0].check();assert.ok(await form.locator('.primary').isDisabled())
 for(const box of boxes.slice(1))await box.check()
 await click('确认验收');await seen('已人工验收')
 await click('安装与部署');await click('填入演练摘要')
 for(const box of await p.locator('.prechecks input').all())await box.check()
 assert.ok(await p.getByRole('button',{name:'模拟部署'}).isEnabled())
 await scene('handover');await p.locator('.kindPicker').click();await p.getByRole('option',{name:'保存配置',exact:true}).click()
 await click('详情');await click('预览脱敏摘要');await seen('演练摘要');await click('返回详情')
 await form.locator('dd button').click();await seen('保留当前凭据')
 await scene('ports');await seen('已占用')
 assert.equal(await p.locator('nav button').count(),2)
 for(const width of [908,1024,1152,1440]){
  await p.setViewportSize({width,height:762})
  assert(await p.locator('.portBox').evaluate(el=>el.scrollWidth<=el.clientWidth+1))
 }
 await click('改用 8080');await seen('模拟可用')
 assert.equal(await p.inputValue('#p0'),'8080')
 await p.fill('#p1','8080');await seen('与浏览器访问重复')
 await p.fill('#p1','70000');await seen('请填 1 至 65535')
 await p.fill('#p1','28045');await p.fill('#p2','28046');await seen('模拟可用')
 await click('使用演练包');await seen('11 项通过')
 await p.fill('#p1','28047');await seen('当前设置尚未核实')
 assert.ok(await button('填写首装配置').isDisabled())
 await p.fill('#p1','28045');await click('重新预检');await click('填写首装配置');await seen('8080 / 28045 / 28046')
 await click('修改端口');await p.fill('#p0','5432');await click('一键安装演练');await seen('请先核对首装端口')
 await p.fill('#p0','9090');await seen('模拟可用');await click('填入演练凭据')
 await action('一键安装演练','模拟安装');await seen('服务运行正常');await seen('http://127.0.0.1:9090/')
 await click('配置管理');await p.getByLabel('搜索配置').fill('server.port')
 await seen('28045');await seen('28046')
 assert.equal(await p.locator('.cfg .edit').count(),0)
 await row('server.port').locator('.view').click();await seen('为什么这里不能改');await form.locator('.close').click()
 await scene('fresh');await click('选择 ZIP 并校验');await seen('摘要不匹配')
 await click('使用演练包');await click('填写首装配置')
 await click('存储与日志')
 await p.locator('.formGrid .menuTrigger').first().click();await inBounds()
 await option('WARN').click();await click('数据库与影像')
 await click('一键安装演练');await seen('缺少演练口令')
 await click('填入演练凭据')
 await click('验证数据库');await click('确认验证');await seen('已模拟验证')
 await p.locator('input[id="field-spring.datasource.password"]').fill('mock-change')
 assert.equal(await p.getByText('已模拟验证',{exact:false}).count(),0)
 await action('一键安装演练','模拟安装');await seen('服务运行正常')
 await seen('暂无可信备份记录');await seen('安装完成，先检查网页')
 await click('展开全部');await seen('关窗后不会自动巡检')
 await scene('readonly');await click('服务控制');assert(await p.getByRole('button',{name:'停止 MRR'}).isDisabled())
 await scene('interrupted');await seen('首装中断 · 网关注册未完成')
 assert.equal(await p.locator('.decision .primary').count(),0)
 await scene('single');await action('仅启动后端','确认继续');await seen('维护中，等待验收')
 await click('服务控制');await seen('恢复访问')
 await scene('unknownTasks');await click('检查任务');await seen('任务状态未知')
 await click('服务控制');await click('停止 MRR');await click('停止');await click('取消并保留维护')
 await seen('恢复访问');await click('停止 MRR');await click('停止');await click('已人工核实排空');await click('确认并记录例外')
 await p.locator('.overlay').waitFor({state:'detached'})
 await click('业务任务');await seen('管理员已人工确认')
 await scene('dbdemo');await seen('尚未通过演练')
 assert.equal(await p.locator('.archive').count(),3)
 assert(await p.locator('.archive').last().getByRole('button',{name:'恢复演练'}).isDisabled())
 await action('立即备份','确认继续');await action('登记外部备份','确认继续')
 assert.equal(await p.locator('.archive').count(),5)
 await action('重新校验','确认继续')
 await p.locator('.archive').nth(1).getByRole('button',{name:'恢复演练'}).click()
 await click('确认继续')
 assert.equal(await p.getByText('演练通过',{exact:true}).count(),2)
 await scene('busy');await click('业务任务');await click('检查任务');await seen('仍有任务，暂缓停机')
 assert.equal(await p.locator('.jobs tbody tr').count(),9)
 await seen('盘点与一键检查执行锁')
 await seen('一键检查 · 本次采样空闲')
 await click('服务控制')
 await scene('busy');await click('服务控制');assert(await p.getByRole('button',{name:'重启 MRR'}).isDisabled())
 await scene('running');await click('部署新版本');await click('使用演练包')
 for(const width of [908,1152]){
  await p.setViewportSize({width,height:width<1000?634:792})
  assert.equal(await p.evaluate(()=>[...document.querySelectorAll('main,article,table,.metadata,.versions,.upgrade')].some(el=>el.scrollWidth>el.clientWidth+2)),false)
 }
 await click('填入演练摘要')
 for(const box of await p.locator('.prechecks input').all())await box.check()
 await action('模拟部署','模拟部署')
 await seen('升级完成')
 await action('恢复访问','恢复访问')
 await scene('upgradeFail');await p.locator('.exception input').check()
 for(const box of await p.locator('.prechecks input').all())await box.check()
 await click('模拟部署');await click('已人工核验')
 await p.locator('dialog[open]').getByRole('button',{name:'模拟部署'}).click()
 await seen('最后记录在')
 await seen('启动与健康检查')
 await click('检查与诊断')
 assert.equal(await p.evaluate(()=>window.scanScene),'upgradeFail')
 assert.deepEqual(errors,[])
 console.log(name,'passed daily plans, remote access and alert lifecycle, preflight, web entry checks, follow-ups, stale samples, tabs, calendar, custom menus, acceptance, handover, undo, 54 settings, custom setup ports and collision suggestions, 4 sizes, 4 aligned navigation rows, recovery checks and acceptance, physical backup plans, all detailed tools and installed port migration, watch enrollment, alert lifecycle, handover and stale evidence, manual drain, single service, archives, backup scopes, upgrade gates, health failure, diagnostics, report, database check, 19 editable fields, start/stop, maintenance, configuration, fresh install, bad ZIP, upgrade and lockouts')
 } finally {await b.close()}
}
;(async()=>{for(const live of [true,false]){await Promise.all([check(webkit,'WebKit',live),check(chromium,'Chromium',live)])}})().catch(e=>{console.error(e);process.exitCode=1})
