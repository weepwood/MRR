export const censusLabels: Record<string, string> = {
  READY: '待执行',
  PAUSED: '已暂停',
  COMPLETED: '已完成',
  CANCELLED: '已取消',
  ALLOCATED: '登记已分配',
  VACANT: '登记空号',
  UNKNOWN: '登记未知',
  ABSENT: '主档未发现',
  PRESENT: '主档存在',
  CONFLICT: '存在冲突',
  LIMIT_REACHED: '检查上限',
  NO_MATCH_OBSERVED: '未发现匹配',
  CODE_CONFLICT: '编号冲突',
  MASTER_UNRESOLVED: '主档未解析',
  LINK_TARGET_CONFLICT: '关联目标冲突',
  UNLINKED_CANDIDATE: '未关联候选',
  LINKED_MATCH: '规则关联匹配',
  NOT_CHECKED: '未检查',
  BAH_MATCH_OBSERVED: '病案号匹配',
  NO_BAH_MATCH_OBSERVED: '未发现病案号匹配',
  LINKED_ACTIVE_OBSERVED: '有在用扫描外键，编号未核实',
  NO_LINKED_ACTIVE_OBSERVED: '未见在用扫描外键',
  ACTIVITY_UNKNOWN: '有效状态未知',
  UNLINKED: '未关联',
  ORPHAN: '孤立关联',
  LINKED_WRONG_TARGET: '错误关联',
  LINKED_CODE_CONFLICT: '关联编号冲突',
  LINKED_UNVERIFIED: '关联未验证',
  NOT_EVALUATED: '未评估',
  IDENTITY_INSUFFICIENT: '身份信息不足',
  NO_CANDIDATE: '未发现主档候选',
  AMBIGUOUS: '多候选',
  UNIQUE_CANDIDATE: '唯一候选',
  OWNER_UNAUTHORIZED: '发起人授权失效',
  RULE_CHANGED: '检查规则已更新',
  BATCH_FAILED: '批次失败',
  BATCH_TIMEOUT: '批次超时',
  ALLOCATION: '登记',
  MASTER: '主档',
  STATISTICS: '统计',
  BOX: '装箱',
  PATIENT: '患者',
  SCAN: '影像',
  BOX_EXCEPTION: '装箱异常',
  OBSERVED: '观察到',
  NOT_OBSERVED: '未观察到',
}
export const shelfFilters: Record<string, string> = {
  ALL: '全部状态',
  GAP_UNVERIFIED: '待核实断号',
  VACANT_REGISTERED: '登记空号',
  ALLOCATED_MASTER_ABSENT: '已分配但主档未发现',
  ALLOCATION_CONFLICT: '登记冲突',
  MASTER_CONFLICT: '主档冲突',
  RELATION_CONFLICT: '关联冲突',
  UNLINKED: '未关联候选',
  LIMIT_REACHED: '达到检查上限',
  SCAN_NO_LINKED_ACTIVE: '未见在用扫描外键',
  BOX_EXCEPTION: '装箱异常',
}
export const linkFilters = ['ACTIVITY_UNKNOWN', 'UNLINKED', 'ORPHAN', 'LINKED_WRONG_TARGET', 'LINKED_CODE_CONFLICT', 'LINKED_UNVERIFIED']
export const candidateFilters = ['NOT_EVALUATED', 'IDENTITY_INSUFFICIENT', 'NO_CANDIDATE', 'AMBIGUOUS', 'CODE_CONFLICT', 'UNIQUE_CANDIDATE']
export function censusLabel(value?: string | null) {
  return value ? censusLabels[value] ?? value : '—'
}
export function censusTone(value?: string | null): 'success' | 'warning' | 'danger' | 'info' | 'neutral' {
  if (['COMPLETED', 'PRESENT', 'LINKED_MATCH'].includes(value ?? '')) { return 'success' }
  if (['CONFLICT', 'CODE_CONFLICT', 'LINK_TARGET_CONFLICT', 'ORPHAN', 'LINKED_WRONG_TARGET', 'LINKED_CODE_CONFLICT'].includes(value ?? '')) { return 'danger' }
  if (['PAUSED', 'UNKNOWN', 'LIMIT_REACHED', 'UNLINKED', 'UNLINKED_CANDIDATE', 'MASTER_UNRESOLVED', 'AMBIGUOUS', 'ACTIVITY_UNKNOWN', 'IDENTITY_INSUFFICIENT'].includes(value ?? '')) { return 'warning' }
  if (['READY', 'ALLOCATED', 'BAH_MATCH_OBSERVED', 'LINKED_ACTIVE_OBSERVED', 'UNIQUE_CANDIDATE'].includes(value ?? '')) { return 'info' }
  return 'neutral'
}
