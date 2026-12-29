const GiB=2**30
export const gb=n=>Number.isFinite(n)&&n>=0?((n/GiB).toFixed(1)+' GiB'):'未核实'
export const pad=n=>String(n).padStart(2,'0')
export function stamp(seconds){
 if(!seconds)return '—'
 const d=new Date(seconds*1000)
 return d.getFullYear()+'-'+pad(d.getMonth()+1)+'-'+pad(d.getDate())+' '+[d.getHours(),d.getMinutes(),d.getSeconds()].map(pad).join(':')
}
export function parseTime(day,clock){
 const input=day+' '+clock
 if(!/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/.test(input))return 0
 const value=new Date(day+'T'+clock).getTime()/1000
 return Number.isFinite(value)&&stamp(value)===input?value:0
}
export function recoveryAPI(root,scenario){
 if(__LIVE__)return {
  health:()=>window.go.main.Live.DatabaseHealth(root),
  times:()=>window.go.main.Live.RecoveryTimes(root),
  check:(id,at,drive)=>window.go.main.Live.CheckRecovery(root,id,at,drive),
  recover:token=>window.go.main.Live.RecoverIsolated(root,token),
  accept:(id,checks)=>window.go.main.Live.AcceptRecovery(root,id,checks)
 }
 const sample=(day,t)=>parseTime('2026-12-'+day,t)
 const until=sample(29,scenario==='gap'?'14:12:05':'14:36:12')
 const windows=[27,20].map(day=>({id:String(day),from:sample(day,'02:31:46'),until,size:38.2*GiB,segments:428,gap:scenario==='gap'}))
 let target,drive
 return {
  health:async()=>({port:'5432',listener:!['stop','damage'].includes(scenario),connected:!['stop','auth','damage'].includes(scenario),sessions:12,max:100,waiting:0,long:0,version:'16.16',capacity:512*GiB,free:216*GiB,
   problem:({stop:'未核实数据库服务，请检查服务状态和端口。',auth:'只读账号登录失败，请核对专用账号。',damage:'数据盘读写异常。停止本机操作，在健康设备上检查独立备份。',gap:'日志缺段，请检查可恢复时间。',space:'演练盘空间不足，请更换恢复盘。',dump:'只有单库导出，没有可供回放的全量。'})[scenario]}),
  times:async()=>({windows:scenario==='dump'?[]:windows,drives:['E','F'],block:scenario==='damage'?'数据盘异常，请先保全原盘，禁止在故障盘上试恢复。':''}),
  check:async(id,at,d)=>{
   target=at;drive=d
   const short=scenario==='space'&&d==='E'
   return {drive:d,need:138*GiB,free:(short?64:350)*GiB,token:short?'':'demo',segments:428}
  },
  recover:async()=>{
   await new Promise(resolve=>setTimeout(resolve,1400))
   if(scenario==='short')throw '隔离实例未能到达目标时间，不能使用较早的状态代替。'
   return {id:'demo',target:stamp(target),last:stamp(target-1),verified:true,stopped:true,port:'55432',drive}
  },
  accept:async()=>true
 }
}
