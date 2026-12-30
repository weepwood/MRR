export function databaseCheckDrainMessage(phase?: string) {
  switch (phase) {
    case 'PREFLIGHT': return '一键检查正在预检，请等待退出后再停机。'
    case 'RUNNING': return '一键检查正在运行，可在检查页取消，退出后请重新核对。'
    case 'CANCELLING': return '一键检查正在取消，查询尚未退出，请勿停机。'
    case 'IDLE': return '上次核对时一键检查空闲，停机前请重新核对所有任务。'
    default: return '一键检查状态未知，尚未确认排空，请勿停机。'
  }
}
