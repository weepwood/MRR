export const defaults=()=>({host:'',database:'mrr',port:'5432',drive:'D',clock:'02:00',weekday:7,keep:0})
const GiB=2**30
const now=(hours=0)=>new Date(Date.now()-hours*3600000).toLocaleString('sv-SE',{hour12:false}).replace(',','')
export function createVault(){
 if(__LIVE__){
  const api=()=>window.go.main.Live
  return {read:()=>api().ReadVault(),run:(...args)=>api().VaultAction(...args)}
 }
 const sample=()=>({...defaults(),host:'192.168.20.15',keep:2})
 function previous(spec,weeks){
  const d=new Date(),[h,m]=spec.clock.split(':').map(Number)
  d.setHours(h,m,0,0)
  d.setDate(d.getDate()-(d.getDay()-spec.weekday+7)%7-weeks*7)
  if(d>Date.now())d.setDate(d.getDate()-7)
  return d.toLocaleString('sv-SE',{hour12:false}).replace(',','')
 }
 const active=spec=>({
  id:'demo',enabled:true,prepared:true,spec,stream:true,covered:true,beat:now(),segments:428,lag:0,free:350*GiB,
  copies:[{id:'sample-b',time:previous(spec,0),bytes:Math.round(38.2*GiB)},{id:'sample-a',time:previous(spec,1),bytes:Math.round(37.8*GiB)}],
  message:'全量已校验，日志持续接收中'
 })
 let data={spec:sample(),free:350*GiB}
 const copy=()=>JSON.parse(JSON.stringify(data))
 return {
  demo(){data=active(sample())},
  reset(){data={spec:sample(),free:350*GiB}},
  read:async()=>copy(),
  run:async(op,id,spec)=>{
   switch(op){
    case 'prepare':data={spec,prepared:true,free:350*GiB};break
    case 'check':data={spec,prepared:true,ready:true,databaseBytes:92*GiB,free:350*GiB};break
    case 'enable':data=active(spec);break
    case 'disable':data={spec,prepared:true,free:data.free};break
    case 'gap':Object.assign(data,{stream:false,covered:false,warning:'日志接收中断，请检查备份机网络和主库。旧副本已保留。'});break
    case 'resume':Object.assign(data,{stream:true,covered:true,warning:'',beat:now(),segments:data.segments+3});break
    case 'full':{
     data.copies.unshift({time:now(),bytes:39*GiB,id:'demo-'+Date.now()})
     data.free-=39*GiB
     if(spec.keep&&data.copies.length>spec.keep)data.free+=data.copies.pop().bytes
     data.message='补做全量已完成，清单与归档核对通过'
     break
    }
   }
   return copy()
  }
 }
}

export function localDatabase(root){
 const simulated=createVault()
 let data
 const reset=()=>{
  data={database:'imgapi',port:'5432'}
  simulated.reset?.()
 }
 reset()
 const inspect=async(path,op,token,user,pass)=>{
  if(__LIVE__)return window.go.main.Live.LocalDatabase(path,op,token,user,pass)
  if(op==='authorize'&&data.checked)Object.assign(data,{ready:true,token:'',drive:'D'})
  if(op==='check')Object.assign(data,{checked:true,token:data.ready?'':'demo',version:'16.16',bytes:92*GiB,sessions:12,max:100})
  return {...data}
 }
 const read=async()=>{
  if(__LIVE__)return window.go.main.Live.ReadLocalVault(root())
  const r=await simulated.read()
  if(!r.enabled)r.spec={...defaults(),host:'127.0.0.1',port:'5432',drive:'E',database:'imgapi'}
  r.attached=!!data.ready
  return r
 }
 return {inspect,read,reset,
  async run(op,id,spec){
   if(__LIVE__)return window.go.main.Live.LocalVaultAction(root(),op,id,spec)
   return {...await simulated.run(op,id,spec),attached:true,storageNote:spec.drive==='D'?'数据库与备份位于同一磁盘，请另存离线副本。':'系统显示为不同磁盘，仍请另存离线副本。'}
  }
 }
}
