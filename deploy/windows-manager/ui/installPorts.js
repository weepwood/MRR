export const defaults={'@webPort':'80','@appPort':'18045','@managementPort':'18046'}
export const definition=[
 {key:'@webPort',title:'浏览器访问',note:'院内电脑打开 MRR 使用的端口'},
 {key:'@appPort',title:'业务端口',note:'网关转发给后端，仅本机使用'},
 {key:'@managementPort',title:'管理端口',note:'检查服务健康和版本，仅本机使用'}
]
export const address=port=>'http://127.0.0.1'+(port==='80'?'':':'+port)+'/'
export function previewPorts(plan,scene){
 const blocked=new Set(['5432','8005'])
 if(scene==='conflict'||scene==='ports')blocked.add('80')
 const used=new Set([...blocked,...Object.values(plan)])
 return definition.map(({key},i)=>{
  const port=plan[key]
  if(!blocked.has(port))return {port,state:'可用'}
  const suggestion=[['8080','8081','8088','18080'],['18047','18049','28045'],['18048','18050','28046']][i].find(n=>!used.has(n))
  return {port,state:'已占用',suggestion}
 })
}
