// Only the test window receives a simulated desktop bridge.
const {webkit,chromium}=require('playwright')
const assert=require('node:assert/strict')
const path=require('node:path'), fs=require('node:fs')
const schema=JSON.parse(fs.readFileSync(process.env.MRR_TEST_SCHEMA))
async function check(engine,name) {
 const b=await engine.launch({headless:true})
 try {
 const p=await b.newPage({viewport:{width:1152,height:792},locale:'zh-CN'})
 const errors=[]
 p.on('pageerror',e=>errors.push(e.message))
 await p.route('**/*',r=>{
   const u=new URL(r.request().url())
   if(u.origin!=='http://preview.local'){errors.push(u.origin);return r.abort()}
   const file=path.resolve(__dirname,'web',u.pathname==='/'?'index.html':u.pathname.slice(1))
   if(!file.startsWith(path.resolve(__dirname,'web')+path.sep))return r.abort()
   return r.fulfill({path:file})
 })
 p.setDefaultTimeout(5000)
 await p.addInitScript(s=>{
  window.go={main:{Desktop:{Schema:async()=>s,Check:async(v,b,fresh)=>fresh&&!v['image.password']?'缺少演练口令':'',
  PickZIP:async()=>({error:'摘要不匹配'})}}}
 },schema)
 await p.goto('http://preview.local/')
 const seen=async text=>p.getByText(text,{exact:false}).first().waitFor({state:'visible'})
 const click=(s)=>p.getByRole('button',{name:s,exact:true}).first().click()
 const scene=s=>p.selectOption('#scene',s)
 const action=async(s,q)=>{await click(s);await p.locator('dialog[open]').getByRole('button',{name:q,exact:true}).click();await p.locator('.overlay').waitFor({state:'detached'})}
 await seen('服务运行正常')
 for (const width of [908,1024,1152,1440]){
  await p.setViewportSize({width,height:width<1000?634:792})
  for (const [index,tab] of ['运维概览','配置管理','安装与部署','操作记录'].entries()) {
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
 await click('填入演练凭据');await action('一键安装演练','模拟安装');await seen('服务运行正常')
 await scene('readonly');assert(await p.getByRole('button',{name:'停止 MRR'}).isDisabled())
 await scene('busy');assert(await p.getByRole('button',{name:'重启 MRR'}).isDisabled())
 await scene('running');await click('部署新版本');await click('使用演练包');await action('模拟部署','模拟部署')
 await seen('v1.2.18')
 assert.deepEqual(errors,[])
 console.log(name,'passed 4 sizes, 4 routes, 19 editable fields, start/stop, maintenance, configuration, fresh install, bad ZIP, upgrade and lockouts')
 } finally {await b.close()}
}
;(async()=>{await check(webkit,'WebKit');await check(chromium,'Chromium')})().catch(e=>{console.error(e);process.exitCode=1})
