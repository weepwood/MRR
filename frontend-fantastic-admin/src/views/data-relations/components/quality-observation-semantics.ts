import type { QualityCheck, QualityRun } from '@/api/modules/data-relations'

const scopes: Record<string, string> = {
  SCAN_CODE_BLANK_RECENT: '近50万 ID 窗口 · 扫描行（含非有效行）',
  HIGH_BAH_WITHOUT_SJH: '主档行 · 高位缺上架号',
  SCAN_PAGES_INVALID_RECENT: '近50万 ID 窗口 · 扫描行（含非有效行）',
  SCAN_FILE_METADATA_MISSING_RECENT: '近50万 ID 窗口 · 元数据缺项，非文件缺失',
  SCAN_ARCHIVE_LINK_MISSING_ESTIMATED: '全表空外键估算与近期有效未关联行数取较大值',
  SCAN_ARCHIVE_LINK_MISMATCH_RECENT: '近50万 ID 窗口 · 有效关联行、双方非空编号',
  STATISTICS_ARCHIVE_LINK_MISSING: '统计行 · 未关联',
  STATISTICS_ARCHIVE_LINK_MISMATCH: '统计行 · 双方非空编号差异',
  STATISTICS_ARCHIVE_WITHOUT_SCAN: '统计行 · 无有效关联影像，非去重病案数',
  BOX_ARCHIVE_LINK_MISSING: '装箱行 · 各盘点状态',
  BOX_ARCHIVE_LINK_MISMATCH: '装箱行 · 双方非空编号差异',
  DUPLICATE_SJH: '显式上架号重复组超额行数 · 样本为组代表',
  PATIENT_ARCHIVE_UNLINKED: '住院来源行 · 关联为空，未确认是否存在匹配主档',
  PATIENT_ARCHIVE_LINK_MISMATCH: '已关联住院行 · 编号冲突或引用失效',
  PATIENT_SHELF_ID_CONFLICT: '不同非空证件值的上架号组 · 含低位病案号，样本为组代表',
  PATIENT_ARCHIVE_AMBIGUOUS: '同病案号多主档的患者行 · 非已确认住院冲突',
  MIGRATED_WITHOUT_OSS_URL: '近50万扫描 ID 窗口 · 状态与地址检查',
  MIGRATION_SUCCESS_UNVERIFIED: '近50万日志 ID 窗口 · 成功类状态未校验',
  MIGRATION_SCAN_ORPHAN: '近50万日志 ID 窗口 · 无对应扫描行',
  DUPLICATE_SCAN_PAGE_RECENT: '近50万 ID 窗口 · 重复组超额行数，非内容重复证明',
  ARCHIVE_BOX_EXCEPTION: '非正常盘点记录行 · 非实物缺失总数',
}

export function qualityRuleScope(code: string): string {
  const scope = scopes[code]
  return typeof scope === 'string' ? scope : '计量口径未确认'
}

function observedCount(value: unknown): number | null {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 ? value : null
}

export function qualityRuleCount(check: QualityCheck): number | null {
  return observedCount(check.issueCount ?? check.issue_count)
}

export function qualityRunCount(run: QualityRun | null | undefined, severity: 'critical' | 'warning'): number | null {
  if (run?.status !== 'SUCCESS') { return null }
  return observedCount(severity === 'critical' ? run.criticalCount ?? run.critical_count : run.warningCount ?? run.warning_count)
}

export function qualityRunNote(run: QualityRun | null | undefined, failed: boolean): string {
  if (failed) { return '刷新失败 · 不代表当前结果' }
  if (!run) { return '尚未取得检查批次' }
  if (run.status !== 'SUCCESS') { return '最新批次未成功完成 · 汇总未知' }
  return '成功批次规则计数之和 · 非去重病案数'
}
