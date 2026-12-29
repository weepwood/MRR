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
    picked=true;return {version:'2.0.2',hash:'1234',name:'fixture.zip',size:1048576,files:12}
  }},Live:{Status:read,LoadRoot:async path=>{
   current.root=path;current.admin=true;current.fresh=path.endsWith('New');picked=false
   return read()
  },Edit:async()=>({token:'session',base:{'spring.datasource.username':'fixture'}}),
  Run:async(id,root,hash,token,inputs)=>{
   window.calls.push([id,root,hash,token,inputs['spring.datasource.password']==='secret-fixture'])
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
    Diagnose:async q=>({id:'safe',time:'10:11',demo:!q.root,fresh:q.root==='C:/New'||q.scenario==='conflict',text:'脱敏报告正文',items:[
     {level:'ok',code:'ENV-01',name:'运行权限',detail:'核实成功'},
     {level:'fail',code:'NET-01',name:'入口端口',detail:'端口被占用',advice:'排查冲突',page:'deploy'}
    ]}),
    SaveReport:async id=>{window.saved=id;return true}
   })
   if(window.go.main.Live)window.go.main.Live.ValidateDatabase=async(root,hash,input)=>{
    window.probed=[root,hash,Object.keys(input).sort()]
    return {level:'ok',code:'DB-01',detail:'只读验证已完成'}
   }
  })
 })
 await p.goto('http://preview.local/')
 const seen=async text=>p.getByText(text,{exact:false}).first().waitFor({state:'visible'})
 const click=(s)=>p.getByRole('button',{name:s,exact:true}).first().click()
 const scene=s=>p.selectOption('#scene',s)
 const action=async(s,q)=>{await click(s);await p.locator('dialog[open]').getByRole('button',{name:q,exact:true}).click();await p.locator('.overlay').waitFor({state:'detached'})}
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
 await click('运维概览')
 if(live){
  await seen('LOCAL-TEST')
  assert.equal(await p.locator('#scene').count(),0)
  assert.ok(!/演练|模拟|MRR-DEMO/.test(await p.locator('body').innerText()))
  assert.ok(await p.getByRole('button',{name:'停止 MRR'}).isDisabled())
  await click('配置管理');await seen('已隐藏')
  await p.getByLabel('搜索配置').fill('spring.datasource.password')
  assert.equal(await p.locator('.cfg tbody tr').count(),1)
  await p.getByLabel('搜索配置').fill('')
  assert.ok(await p.getByRole('button',{name:'编辑配置'}).isDisabled())
  await p.fill('#root','C:/Existing');await click('载入');await seen('管理员模式')
  await click('停止 MRR');await seen('操作已确认')
  await click('配置管理')
  assert.equal(await p.locator('td:last-child').getByText('可编辑',{exact:true}).count(),19)
  await click('编辑配置')
  await p.locator('input[id="field-spring.datasource.password"]').fill('secret-fixture')
  await click('保存配置');await seen('编辑配置')
  assert.ok(!(await p.locator('body').innerText()).includes('secret-fixture'))
  await click('安装与部署');await click('选择 ZIP 并校验');await click('一键部署')
  await seen('服务已核实')
  await p.fill('#root','C:/New');await click('载入');await click('进入首装向导')
  await click('选择 ZIP 并校验');await click('填写首装配置')
  await p.locator('input[id="field-spring.datasource.password"]').fill('dummy-only')
  await click('验证数据库')
  await seen('只读验证已完成')
  assert.deepEqual(await p.evaluate(()=>window.probed),['C:/New','1234',['@jdk','spring.datasource.password','spring.datasource.url','spring.datasource.username']])
  await click('一键安装')
  await seen('操作已确认')
  assert.deepEqual(await p.evaluate(()=>window.calls),[
   ['stop','C:/Existing','','',false],['save','C:/Existing','','session',true],
   ['deploy','C:/Existing','1234','',false],['install','C:/New','1234','',false]
  ])
  assert.deepEqual(errors,[])
  console.log(name,'Windows view passed with isolated bridge, read-only, root, stop, edit, deploy, first install')
  return
 }
 await seen('服务运行正常')
 for (const width of [908,1024,1152,1440]){
  await p.setViewportSize({width,height:width<1000?634:792})
  for (const [index,tab] of ['运维概览','配置管理','安装与部署','检查与诊断','操作记录'].entries()) {
   await click(tab)
   const overflow=await p.evaluate(()=>[...document.querySelectorAll('main,article,.summary,table,.controls')].filter(el=>el.scrollWidth>el.clientWidth+2).map(el=>el.tagName))
   assert.deepEqual(overflow,[],name+' '+tab+' '+width)
  }
 }
 await click('运维概览')
 await action('停止 MRR','停止'); await seen('启动 MRR')
 await action('启动 MRR','启动');await seen('服务运行正常')
 await action('暂停访问','暂停访问');await seen('恢复访问')
 await action('恢复访问','恢复访问')
 await click('配置管理');assert.equal(await p.locator('td:last-child').getByText('可编辑',{exact:true}).count(),19)
 await click('编辑配置');assert.equal(await p.locator('input[type=password]').first().inputValue(),'')
 await p.locator('input[id="field-spring.datasource.username"]').fill('test_account')
 await p.locator('input[id="field-spring.datasource.password"]').fill('dummy-secret-test')
 await action('保存演练配置','确认保存'); await seen('test_account')
 assert.ok(!(await p.locator('body').innerText()).includes('dummy-secret-test'))
 await scene('fresh');await click('选择 ZIP 并校验');await seen('摘要不匹配')
 await click('使用演练包');await click('填写首装配置');await click('一键安装演练');await seen('缺少演练口令')
 await click('填入演练凭据')
 await click('验证数据库');await click('确认验证');await seen('已模拟验证')
 await p.locator('input[id="field-spring.datasource.password"]').fill('mock-change')
 assert.equal(await p.getByText('已模拟验证',{exact:false}).count(),0)
 await action('一键安装演练','模拟安装');await seen('服务运行正常')
 await scene('readonly');assert(await p.getByRole('button',{name:'停止 MRR'}).isDisabled())
 await scene('busy');assert(await p.getByRole('button',{name:'重启 MRR'}).isDisabled())
 await scene('running');await click('部署新版本');await click('使用演练包');await action('模拟部署','模拟部署')
 await seen('v1.2.18')
 assert.deepEqual(errors,[])
 console.log(name,'passed 4 sizes, 5 routes, diagnostics, report, database check, 19 editable fields, start/stop, maintenance, configuration, fresh install, bad ZIP, upgrade and lockouts')
 } finally {await b.close()}
}
;(async()=>{for(const live of [false,true]){await check(webkit,'WebKit',live);await check(chromium,'Chromium',live)}})().catch(e=>{console.error(e);process.exitCode=1})
