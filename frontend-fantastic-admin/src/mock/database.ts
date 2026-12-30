import type { DatabaseCheck } from '@/api/modules/database-check'
import type { DatabaseOverview, DatabaseTableStat } from '@/api/modules/database-monitoring'
import { defineFakeRoute } from 'vite-plugin-fake-server/client'
import { issues, quality, runDemoQuality } from '../mock-support/quality'
import { boundedInt, demoError, demoOk, hoursAgo } from '../mock-support/response'

const tables: DatabaseTableStat[] = [
  { schemaname: 'app', table_name: 'mr_scan', live_rows: 64, dead_rows: 2, table_bytes: 131072, index_bytes: 65536, total_bytes: 196608, seq_scan: 12, idx_scan: 240, last_autovacuum: hoursAgo(4), last_autoanalyze: hoursAgo(2) },
  { schemaname: 'app', table_name: 'access_log', live_rows: 72, dead_rows: 0, table_bytes: 65536, index_bytes: 32768, total_bytes: 98304, seq_scan: 6, idx_scan: 180, last_autoanalyze: hoursAgo(2) },
  { schemaname: 'app', table_name: 'mr_patient', live_rows: 32, dead_rows: 1, table_bytes: 32768, index_bytes: 16384, total_bytes: 49152, seq_scan: 2, idx_scan: 96, last_autoanalyze: hoursAgo(3) },
]
const database: DatabaseOverview = {
  database: { name: 'mrr_demo', version: 'PostgreSQL 16（演示）', size_bytes: 8388608, uptime_seconds: 172800, max_connections: 100 },
  connections: { total: 12, active: 3, idle: 9, idle_in_transaction: 0, waiting: 0 },
  transactions: { commits: 18420, rollbacks: 12, deadlocks: 0, temp_files: 2, temp_bytes: 65536, cache_hit_ratio: 99.2 },
  contention: { lock_waiters: 0, long_transactions: 0, longest_transaction_seconds: 0 },
  hikari: { available: true, maximum_pool_size: 20, minimum_idle: 5, active: 3, idle: 5, total: 8, pending: 0 },
  tables,
}
let inspection: DatabaseCheck = { status: 'IDLE', guards: [], findings: [] }

function runInspection() {
  const now = new Date().toISOString()
  const findings = ['主档', '住院', '扫描', '统计', '装箱'].map((source, index) => ({
    source,
    scope: '全部',
    item: '总行数',
    detail: '合计',
    count: [32, 32, 64, 31, 24][index],
  }))
  findings.push(
    { source: '主档', scope: '全部', item: '主档编号唯一', detail: '唯一编号匹配', count: 32 },
    { source: '住院', scope: '全部', item: '编号吻合', detail: '唯一编号匹配', count: 30 },
    { source: '住院', scope: '全部', item: '未关联', detail: '无候选', count: 2 },
    { source: '扫描', scope: '有效', item: '编号吻合', detail: '唯一编号匹配', count: 60 },
    { source: '扫描', scope: '有效', item: '关联编号冲突', detail: '无候选', count: 4 },
    { source: '统计', scope: '全部', item: '编号吻合', detail: '唯一编号匹配', count: 31 },
    { source: '装箱', scope: '正常', item: '编号吻合', detail: '唯一编号匹配', count: 24 },
    { source: '证件', scope: '上架号组', item: '交叉检查', detail: '同一上架号不同证件', count: 1 },
    { source: '证件', scope: '住院行', item: '交叉检查', detail: '缺少证件', count: 5 },
    { source: '证件', scope: '住院行', item: '交叉检查', detail: '证件格式待核', count: 0 },
    { source: '住院', scope: '主档组', item: '交叉检查', detail: '同一主档多条登记', count: 0 },
    { source: '统计', scope: '统计行', item: '交叉检查', detail: '已挂主档无有效扫描', count: 0 },
  )
  inspection = {
    id: String(Date.now()),
    status: 'SUCCESS',
    startedAt: now,
    completedAt: now,
    message: '演示数据',
    guards: [{ item: '只读事务', result: '通过' }, { item: '扫描外键', result: '历史行待验证' }],
    findings,
  }
  return demoOk(inspection)
}

export default defineFakeRoute([
  { url: '/api/v1/system/data-quality/database-check', response: () => demoOk(inspection) },
  { url: '/api/v1/system/data-quality/database-check', method: 'POST', response: runInspection },
  { url: '/api/v1/system/data-quality/database-check/:id/cancel', method: 'POST', response: () => demoError(409, '检查已结束') },
  {
    url: '/api/v1/system/data-quality/database-check/:id/export',
    response: ({ params }) => {
      if (inspection.status !== 'SUCCESS' || params.id !== inspection.id) { return demoError(409, '检查批次已变化') }
      const hidden = new Set(inspection.findings.filter(r => r.count > 0 && r.count < 5).map(r => r.source === '证件' ? '住院' : r.source))
      return demoOk({
        name: 'mrr-demo-database-check.csv',
        text: `\uFEFF类别,范围,检查项,结果或原因,数量\r\n预检,数据库,只读事务,通过,\r\n预检,数据库,扫描外键,历史行待验证,\r\n${
          inspection.findings.map(row => [row.source, row.scope, row.item, row.detail, row.item === '总行数' && hidden.has(row.source) ? '已隐藏' : row.count > 0 && row.count < 5 ? '不足5' : row.count].join(',')).join('\r\n')}`,
      })
    },
  },
  { url: '/api/v1/system/database/overview', response: () => demoOk(database) },
  { url: '/api/v1/system/database/tables', response: ({ query }) => demoOk(tables.slice(0, boundedInt(query?.limit, 20, 100))) },
  { url: '/api/v1/system/data-quality/summary', response: () => demoOk(quality()) },
  { url: '/api/v1/system/data-quality/issues', response: ({ query }) => demoOk(issues.slice(0, boundedInt(query?.limit, 100, 300))) },
  {
    url: '/api/v1/system/data-quality/issues/:issueId',
    response: ({ params }) => {
      const issue = issues.find(item => item.id === Number(params.issueId))
      return issue ? demoOk(issue) : { code: 404, message: '未找到合成异常', data: null }
    },
  },
  {
    url: '/api/v1/system/data-quality/issues/:issueId/repair-preview',
    response: ({ params }) => {
      const issue = issues.find(item => item.id === Number(params.issueId))
      return issue
        ? demoOk({ issue, currentEntity: { entityType: 'mr_scan', entityId: issue.entity_id }, candidateArchives: [], suggestedAction: 'REVIEW_ARCHIVE_LINK', deterministic: false, readOnly: true, canApply: false, reason: '演示：合成异常仅供人工核对，不开放写入' })
        : { code: 404, message: '未找到合成异常', data: null }
    },
  },
  {
    url: '/api/v1/system/data-quality/run',
    method: 'POST',
    response: () => demoOk(runDemoQuality(), '演示检查已完成'),
  },
])
