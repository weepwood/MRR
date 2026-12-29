export const dailyMode='--backup-daily',peerMode='--client-watch'
const now=()=>new Date().toLocaleString('sv-SE',{hour12:false}).replace(',','')
export const clientExample='http://192.168.20.15:8080'

export function createPlans(){
 if(__LIVE__) {
  const api=()=>window.go.main.Live
  return {
   read:(mode,root)=>api().ReadPlan(mode,root),
   check:address=>api().ClientAccess(address),
   change:(...args)=>api().ChangePlan(...args)
  }
 }
 // Scenario data is local to the current rehearsal. Never fetch a URL here.
 let plans={}
 function sample(address,ok=true){
  const steps=['院内地址','网页入口','网关探针','启动脚本'].map((name,i)=>({
   name,level:ok||i===0?'ok':i===1?'fail':'skip',
   detail:ok||i===0?['已核对院内目标','已识别 MRR 首页','入口探针正常','脚本类型与开头内容通过检查'][i]:i===1?'连接未完成，请检查网络、端口或证书':'未检查'
  }))
  return {address,ok,steps,time:now(),millis:ok?86:5000}
 }
 function log(p,note,actor='演练管理员'){
  p.history=[{note,time:now(),actor},...p.history||[]].slice(0,16)
 }
 const copy=p=>JSON.parse(JSON.stringify(p))
 return {
  reset:()=>{plans={}},
  read:async mode=>copy(plans[mode]||{}),
  check:async address=>{
   let u
   try{u=new URL(address)}catch{throw '请输入完整的院内首页地址'}
   if(!['http:','https:'].includes(u.protocol)||u.pathname!=='/'||u.username||u.password||u.search||u.hash||u.hostname==='localhost'||/^(127|0|169)\./.test(u.hostname))throw '请使用另一台电脑上的院内首页地址'
   if(/^[\d.]+$/.test(u.hostname)&&!/^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(u.hostname))throw '请使用院内 IPv4 地址'
   return sample(address)
  },
  change:async(mode,op,root,revision,value)=>{
   let p=plans[mode]||{}
   const peer=mode===peerMode
   if(op==='enable'){
    p={enabled:true,started:now(),message:'已启用，等待首次执行',history:p.history||[]}
    if(peer){p.address=value;p.sample=sample(value);p.success=now()}
    else {p.clock=value;p.next='每天 '+value}
    log(p,peer?'已授权异机提醒':'已授权每日 '+value+' 备份')
   }else if(!p.enabled)throw '请先启用计划'
   else if(op==='disable'){p.enabled=false;log(p,'停用计划')}
   else if(op==='test'){log(p,'测试提醒已收到')}
   else if(op==='ack'){p.ack='演练管理员';log(p,'已收到提醒，后续不重复弹窗')}
   else if(op==='accept'){p.alarm=false;p.ack='';p.message='恢复已验收';log(p,p.message)}
   else if(op==='outage'){
    Object.assign(p,{sample:sample(p.address,false),status:'failed',last:now(),failures:3,passes:0,alarm:true,ack:'',message:'连续三次失败，已触发提醒'})
    log(p,p.message,'模拟后台')
   }else if(op==='recover'){
    Object.assign(p,{sample:sample(p.address),status:'ok',last:now(),success:now(),failures:0,passes:2,message:'连续两次恢复，请人工验收'})
    log(p,p.message,'模拟后台')
   }else if(op==='simulate'){
    Object.assign(p,{last:now(),success:now(),status:'ok',message:'模拟备份已完成，摘要与归档目录校验通过'})
    log(p,p.message,'模拟后台')
   }
   plans[mode]=p
   return copy(p)
  }
 }
}
