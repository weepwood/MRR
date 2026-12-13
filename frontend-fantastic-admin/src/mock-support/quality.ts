import type { DataQualityIssue, DataQualitySummary } from '@/api/modules/database-monitoring'
import { hoursAgo } from './response'

export const issues: DataQualityIssue[] = [
  { id: 1, check_code: 'MISSING_SJH', check_name: '上架号缺失', severity: 'WARNING', entity_type: 'mr_scan', entity_id: 'demo-scan-01', detail: '合成样本：上架号尚未补齐', detected_at: hoursAgo(2) },
  { id: 2, check_code: 'UNLINKED_SCAN', check_name: '影像关联异常', severity: 'CRITICAL', entity_type: 'mr_scan', entity_id: 'demo-scan-02', detail: '合成样本：影像尚未关联主档', detected_at: hoursAgo(2) },
]
let runId = 1
let checkedAt = hoursAgo(2)

export function quality(): DataQualitySummary {
  return {
    enabled: true,
    running: false,
    latestRun: { id: runId, status: 'SUCCESS', triggered_by: 'demo-admin', check_count: 3, total_issues: issues.length, critical_count: 1, warning_count: 1, started_at: checkedAt, completed_at: checkedAt },
    checks: [
      ...issues.map(issue => ({ check_code: issue.check_code, check_name: issue.check_name, severity: issue.severity, issue_count: 1, sampled_count: 1, checked_at: checkedAt })),
      { check_code: 'DUPLICATE_ARCHIVE', check_name: '重复病案主档', severity: 'WARNING', issue_count: 0, sampled_count: 0, checked_at: checkedAt },
    ],
  }
}

export function runDemoQuality() {
  runId++
  checkedAt = new Date().toISOString()
  return quality()
}
