// Merge alerts without losing simultaneous work. A historical record can
// route an operator to its source, but never authorizes an operation.
export function runTasks({state,changed,limited,exam,installedNow},data,warning,daily) {
 if(!state.installed||changed)return []
 const tasks=[]
 const add=(page,name,action)=>tasks.push({page,name,action})
 if(exam?.failed||exam?.level==='warn')add('diagnostics',exam.level==='fail'?'网页启动脚本异常，暂缓交付':'上次体检有待核实项','重新体检')
 if(daily?.warning||daily?.enabled&&daily.status==='failed')add('daily',daily.warning||'自动备份失败，请核对原因并手动补备份','查看计划')
 if(warning||data?.stale||data?.signal?.includes('过期'))add('watch',warning||(data.stale?'巡检已中断，请检查后台任务':'提醒任务心跳过期'),'检查值守')
 const open=data?.alarms?.filter(a=>!a.closed)||[]
 if(open.length)add('alerts',open.length+' 条告警尚未关闭 · '+(open.find(a=>a.priority==='紧急')||open[0]).name,'查看告警')
 if(state.pending||state.review?.state&&state.review.state!=='accepted'){
  add('config',state.pending?'配置已保存，等待安排重启':state.review.state==='review'?'配置已加载，等待逐项验收':'配置状态需要复核','核对配置')
 }
 if(installedNow&&!exam&&state.running&&!state.paused)add('diagnostics','安装完成，先检查网页和服务，再从院内电脑验收','一键体检')
 if(!data||limited)return tasks
 if(data.sampleOld&&!data.stale)add('scan','上次结果已过期，请重新巡检','业务巡检')
 if(!data.stale&&!data.sampleOld&&data.last){
  const uncovered=data.probes?.filter(p=>p.state==='异常'&&!open.some(a=>a.code===p.id))||[]
  if(uncovered.length)add('scan',uncovered.length+' 项巡检异常 · '+uncovered[0].name,'查看巡检')
 }
 if(!data.proof?.generated&&!open.some(a=>a.code==='backup'))add('archives','暂无可信备份记录，请核对或登记已有备份','核对备份')
 else if(data.proof?.unverified)add('archives','有备份尚未完成校验','检查备份')
 if(!data.enabled)add('watch','关窗后不会自动巡检，建议启用本机值守','查看设置')
 else if(!data.rules?.limits)add('storage','尚未启用容量与备份时效提醒','核对规则')
 return tasks
}
