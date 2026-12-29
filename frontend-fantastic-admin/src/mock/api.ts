import type { StatisticsBatchItem, StatisticsFilters } from '../api/modules/statistics'
import type { MockScanRecord } from '../mock-support/records'
import type { MockUser } from '../mock-support/users'
import JSZip from 'jszip'
import { defineFakeRoute } from 'vite-plugin-fake-server/client'
import { MEDICAL_RECORD_TYPES } from '@/constants/medical-record-types'
import { createCsvText } from '@/utils/file-download'
import { hasKey } from '@/utils/object'
import { demoClock } from '../mock-support/clock'
import { mockOperationInsights } from '../mock-support/operation-insights'
import { demoRecords, matchesLegacyScan, matchesPatient } from '../mock-support/records'
import { demoError, demoOk } from '../mock-support/response'
import { registeredRuntimeSetting, runtimeSchema, validateRuntimeSetting } from '../mock-support/runtime-settings'
import { calendarDay, demoStatisticsRows, filterDemoStatistics } from '../mock-support/statistics'
import { createAdditionalMockUsers, createBaseMockUsers, filterMockUsers, orderMockUsers } from '../mock-support/users'
import { defaultPrintTemplates, includePrintOriginals } from '../utils/archive-print-template'

type QueryValue = string | string[] | undefined

const typeNames: Record<number, string> = Object.fromEntries(
  [[0, '未分类'], ...MEDICAL_RECORD_TYPES.map(item => [item.value, item.label] as const)],
)

const mockTimestamp = demoClock.iso()
const { patients, scans } = demoRecords

const baseUsers = createBaseMockUsers()
let users: MockUser[] = [...baseUsers, ...createAdditionalMockUsers()]

let roles = [
  {
    editVersion: '1'.padStart(64, '0'),
    code: 'ADMIN',
    name: '管理员',
    description: '拥有全部系统权限',
    permissions: '*',
    sortOrder: 1,
  },
  {
    editVersion: '1'.padStart(64, '0'),
    code: 'AUDITOR',
    name: '审计员',
    description: '查看日志、审计与统计数据',
    permissions: 'log:read,statistics:read',
    sortOrder: 2,
  },
  {
    editVersion: '1'.padStart(64, '0'),
    code: 'OPERATOR',
    name: '操作员',
    description: '维护扫描记录与查看统计',
    permissions: 'record:edit,statistics:read',
    sortOrder: 3,
  },
]

let settings: Record<string, string> = {
  'app.title': 'MRR 管理系统（模拟）',
  'scan.defaultPageSize': '20',
  'audit.retentionDays': '180',
  'oss.enabled': 'true',
  'oss.bucket': 'mrr-mock',
}

const archiveKeys = new Set([
  ...Object.keys(defaultPrintTemplates),
  'archiveLayoutMode',
  'archiveFullscreenAutoLong',
  'archiveToolbarAutoHide',
  'archiveDefaultView',
  'archivePreviewMode',
  'archiveThumbnailSize',
  'archivePreloadCount',
  'archiveAutoFit',
  'archiveRememberSelection',
])

function matchesSettings(expected: unknown, keys: string[]) {
  if (!expected || typeof expected !== 'object' || Array.isArray(expected) || !keys.length) { return false }
  return keys.every(key => hasKey(expected, key))
    && Object.entries(expected).every(([key, value]) => (settings[key] ?? null) === value)
}

const logs = Array.from({ length: 72 }, (_, index) => {
  const actions = ['LIST', 'VIEW_IMAGE', 'VIEW_OSS_IMAGE', 'DOWNLOAD', 'TYPE_CHANGE']
  const action = actions[index % actions.length]
  const status = index % 17 === 0 ? 404 : index % 29 === 0 ? 500 : 200
  const scan = scans[index % scans.length]
  const target = scan.bah
  const candidateTime = demoClock.dateTime(Math.floor(index / 12), 0, index % 12 * 15)
  const earliestTime = action === 'VIEW_OSS_IMAGE' ? (scan.migratedAt ?? scan.uploadDate) : scan.uploadDate

  return {
    id: index + 1,
    requestId: (index + 1).toString(16).padStart(16, '0'),
    username: baseUsers[index % baseUsers.length].username,
    clientIp: `10.10.${Math.floor(index / 20)}.${20 + index % 20}`,
    requestUri: action === 'TYPE_CHANGE'
      ? '/api/v1/img/updateImageType/{id}'
      : action === 'DOWNLOAD'
        ? `/api/v1/img/download/${target}`
        : action === 'VIEW_IMAGE'
          ? `/api/v1/img/image/${target}/${scan.id}`
          : action === 'VIEW_OSS_IMAGE'
            ? `/api/v1/img/oss-image/${scan.id}`
            : `/api/v1/img/${target}`,
    method: action === 'TYPE_CHANGE' ? 'PUT' : 'GET',
    userAgent: 'Mozilla/5.0 Mock Browser',
    accessTime: candidateTime < earliestTime ? earliestTime : candidateTime,
    queryString: '',
    requestBody: '',
    responseStatus: status,
    executeTime: 35 + index * 3,
    referer: '/mock',
    auditAction: action,
    auditTarget: target,
    auditDescription: {
      LIST: '查询病案图片列表',
      TYPE_CHANGE: '请求变更影像类型',
      VIEW_IMAGE: '查看本地病案图片',
      VIEW_OSS_IMAGE: '查看 OSS 病案图片',
      DOWNLOAD: '下载病案图片压缩包',
    }[action],
  }
})

// 复用同一批演示日志，保证操作回查的请求号和详情一致。图片专项仍只用原有五类事件。
const examples = [
  ['BOX_IMPORT', '装箱导入请求', 'POST', 'data-exchange/archive-boxes/import', '正式导入未通过', 200],
  ['LOGIN', '登录', 'POST', 'auth/login', '', 200],
  ['PATIENT_EDIT', '修改患者资料', 'PUT', 'patients/{id}', '', 403],
  ['EXPORT_JOB', '提交影像导出', 'POST', 'archive-exports/jobs', '', 200],
  ['BOX_IMPORT', '装箱导入请求', 'POST', 'data-exchange/archive-boxes/import', '正式导入 新增 8 更新 2 重复 0', 200],
  ['SCAN_QUERY', '查询扫描记录', 'GET', 'scan/cursor', '', 200],
  ['SCAN_EDIT', '修改扫描记录', 'PUT', 'scan/{id}', '', 409],
  ['EXPORT_TRANSFER', '传输导出文件', 'GET', 'archive-exports/jobs/{id}/download', '传输中断', 200],
] as const
const exampleLogs = Array.from({ length: 32 }, (_, i) => {
  const [auditAction, , method, path, auditDescription, responseStatus] = examples[i % examples.length]
  const id = 8000 + i
  return {
    ...logs[i],
    id,
    method,
    auditAction,
    responseStatus,
    auditDescription,
    auditTarget: '',
    requestUri: `/api/v1/${path}`,
    requestId: id.toString(16).padStart(16, '0'),
    accessTime: demoClock.dateTime(0, 0, i * 2 + 1),
  }
})
const auditSamples = Array.from({ length: 9 }, (_, i) => {
  const box = i === 0
  const denied = i >= 1 && i <= 3
  const id = 9000 + i
  return {
    ...logs[i],
    id,
    username: box ? 'admin' : denied ? 'operator' : 'auditor',
    requestId: id.toString(16).padStart(16, '0'),
    method: box || denied ? 'PUT' : 'GET',
    requestUri: box ? '/api/v1/archive-box-records/{id}' : denied ? '/api/v1/auth/users/{id}' : '/api/v1/archive-exports/jobs/{id}/download',
    responseStatus: denied ? 403 : 200,
    auditAction: box ? 'BOX_EDIT' : denied ? 'USER_UPDATED' : 'EXPORT_DOWNLOAD',
    auditTarget: '',
    auditDescription: box ? '装箱状态已更新' : '',
    accessTime: demoClock.dateTime(0, 0, box ? 4 : denied ? 0.1 * i : 4 + 0.1 * i),
  }
})
const accessRows = [...auditSamples, ...exampleLogs, ...logs].sort((a, b) => b.accessTime.localeCompare(a.accessTime) || b.id - a.id)

function operationReport(query: Record<string, QueryValue>) {
  const get = (name: string) => String(firstQuery(query[name]) || '')
  const startTime = get('startTime') || demoClock.dateTime(1)
  const endTime = get('endTime') || demoClock.dateTime()
  const labels = Object.fromEntries([...logs, ...exampleLogs].map(row => [row.auditAction, row.auditDescription]))
  for (const [code, label] of examples) { labels[code] = label }
  Object.assign(labels, { BOX_EDIT: '修改装箱', USER_UPDATED: '修改账号', EXPORT_DOWNLOAD: '下载导出文件' })
  const recognized = accessRows.filter(row => row.accessTime >= startTime && row.accessTime <= endTime)
    .map((row) => {
      const denied = [401, 403].includes(row.responseStatus)
      const failed = row.responseStatus >= 400 || ['传输中断', '正式导入未通过'].includes(row.auditDescription ?? '')
      return {
        id: String(row.id),
        time: row.accessTime.replace(' ', 'T'),
        username: row.username,
        clientIp: row.clientIp,
        requestId: row.requestId,
        action: row.auditAction,
        outcome: denied ? 'DENIED' : failed ? 'FAILED' : 'RETURNED',
        status: String(row.responseStatus),
        inferred: false,
        changes: row.auditAction === 'BOX_EDIT' ? [{ field: '装箱状态', before: '缺失', after: '正常' }, { field: '实际箱号', before: '未填写', after: '已填写（脱敏）' }] : [],
        note: row.id >= 8000 ? row.auditDescription : null,
      }
    })
    .filter(row => !get('username') || row.username === get('username'))
  const rows = recognized.filter(row => (get('changesOnly') !== 'true' || row.changes.length)
    && (!get('action') || row.action === get('action')) && (!get('outcome') || row.outcome === get('outcome')))
  function counts(key: 'username' | 'action') {
    const totals = new Map<string, number>()
    rows.forEach(row => totals.set(row[key], (totals.get(row[key]) ?? 0) + 1))
    return Array.from(totals, ([value, count]) => ({ value, count })).sort((a, b) => b.count - a.count || a.value.localeCompare(b.value))
  }
  const page = rows.filter(row => !get('beforeTime') || row.time < get('beforeTime')
    || (row.time === get('beforeTime') && Number(row.id) < Number(get('beforeId'))))
  return {
    ...mockOperationInsights(recognized, rows, startTime, endTime),
    startTime,
    endTime,
    total: rows.length,
    labels,
    accounts: counts('username').slice(0, 8),
    actions: counts('action'),
    failed: rows.filter(row => row.outcome === 'FAILED').length,
    denied: rows.filter(row => row.outcome === 'DENIED').length,
    hasMore: page.length > 25,
    rows: page.slice(0, 25),
  }
}

function firstQuery(value: QueryValue) {
  return Array.isArray(value) ? value[0] : value
}

function toNumber(value: QueryValue, fallback: number) {
  const parsed = Number(firstQuery(value))
  return Number.isFinite(parsed) && parsed > 0 ? parsed : fallback
}

function normalize(value: unknown) {
  return String(value ?? '').trim().toLowerCase()
}

function ok<T>(data: T, message = '操作成功') {
  return {
    code: 200,
    message,
    data,
    timestamp: new Date().toISOString(),
  }
}

function paginate<T>(items: T[], pageValue: QueryValue, sizeValue: QueryValue) {
  const page = toNumber(pageValue, 1)
  const size = toNumber(sizeValue, 20)
  const start = (page - 1) * size

  return {
    list: items.slice(start, start + size),
    total: items.length,
    page,
    size,
    totalPages: Math.ceil(items.length / size),
  }
}

function filterScans(source: MockScanRecord[], filters: Record<string, unknown>) {
  return source.filter((item) => {
    const keyword = normalize(filters.keyword)
    const bah = normalize(filters.bah)
    const brxh = normalize(filters.brxh)
    const sjh = normalize(filters.sjh)
    const openerNo = normalize(filters.openerNo)
    const btype = Number(filters.btype || 0)
    const type = normalize(filters.type)
    const startDate = normalize(filters.startDate)
    const endDate = normalize(filters.endDate)
    const date = item.uploadDate.slice(0, 10)

    if (keyword && ![
      item.bah,
      item.brxh,
      item.sjh,
      item.openerNo,
      typeNames[item.btype],
    ].some(value => normalize(value).includes(keyword))) {
      return false
    }
    if (bah && !normalize(item.bah).includes(bah)) { return false }
    if (brxh && !normalize(item.brxh).includes(brxh)) { return false }
    if (sjh && !normalize(item.sjh).includes(sjh)) { return false }
    if (openerNo && !normalize(item.openerNo).includes(openerNo)) { return false }
    if (btype && item.btype !== btype) { return false }
    if (type && !normalize(typeNames[item.btype]).includes(type) && String(item.btype) !== type) { return false }
    if (startDate && date < startDate) { return false }
    if (endDate && date > endDate) { return false }
    return true
  })
}

function statisticsRows() {
  return demoStatisticsRows(demoRecords)
}

function filteredStatistics(query: Record<string, QueryValue>) {
  return filterDemoStatistics(demoRecords, Object.fromEntries(Object.entries(query).map(([key, value]) => [key, firstQuery(value)])))
}

function batchStatistics(body: StatisticsFilters) {
  const batch = body?.batch
  if (!Array.isArray(batch) || !batch.length || batch.length > 200) { return }
  const valid = (item: StatisticsBatchItem) => item && (item.sjh || item.bah)
    && ['sjh', 'bah'].every((key) => {
      const field = key as keyof StatisticsBatchItem
      const code = item[field]
      return batch[0][field] === undefined ? code === undefined : typeof code === 'string' && /^[^\s\p{Cc},，]{1,64}$/u.test(code)
    })
  if (!batch.every(valid)) { return }
  return filterDemoStatistics(demoRecords, { ...body }).filter(row => batch.some(item =>
    (!item.bah || row.bah === item.bah) && (!item.sjh || row.sjh === item.sjh)))
}

function statisticsPage(filtered: ReturnType<typeof statisticsRows>, query: Record<string, QueryValue>) {
  const sortBy = firstQuery(query.sortBy) || 'date'
  const direction = firstQuery(query.sortOrder) === 'asc' ? 1 : -1
  filtered.sort((a, b) => {
    const left = String(a[sortBy as keyof typeof a] ?? '')
    const right = String(b[sortBy as keyof typeof b] ?? '')
    const difference = sortBy === 'pages' ? a.pages - b.pages : left.localeCompare(right)
    return direction * difference || a.bah.localeCompare(b.bah) || a.id - b.id
  })
  return ok(paginate(filtered, query.page, query.size))
}

const statisticsCsvHeaders = {
  'content-type': 'text/csv; charset=utf-8',
  'content-disposition': 'attachment; filename="mock-statistics.csv"',
}

function statisticsCsv(rows: ReturnType<typeof statisticsRows>) {
  return createCsvText(
    ['病案号', '病人姓名', '病人ID', '住院科室', '出院日期', '设备', '负责人', '归档日期', '类型', '页数', '上架号'],
    rows.map(row => [row.bah, row.patientName, row.patientId, row.inpatientDepartment, row.dischargeDate, row.cid, row.openerNo, row.date, row.type, row.pages, row.sjh]),
  )
}

function statisticsSummary() {
  const rows = statisticsRows()
  const grouped = new Map<string, { type: string, recordCount: number, totalPages: number }>()
  rows.forEach((row) => {
    const current = grouped.get(row.type) ?? { type: row.type, recordCount: 0, totalPages: 0 }
    current.recordCount += 1
    current.totalPages += row.pages
    grouped.set(row.type, current)
  })

  return {
    total: {
      totalRecords: rows.length,
      totalPages: rows.reduce((sum, row) => sum + row.pages, 0),
    },
    uniqueBAHCount: new Set(rows.map(row => row.bah)).size,
    byType: [...grouped.values()],
  }
}

function dateSummary(rows = statisticsRows()) {
  const grouped = new Map<string, { date: string, recordCount: number, totalPages: number }>()
  rows.forEach((row) => {
    const current = grouped.get(row.date) ?? { date: row.date, recordCount: 0, totalPages: 0 }
    current.recordCount += 1
    current.totalPages += row.pages
    grouped.set(row.date, current)
  })
  return [...grouped.values()].sort((a, b) => a.date.localeCompare(b.date))
}

function buildResponseAnalysis(days: number) {
  const pointCount = Math.min(Math.max(days, 7), 30)
  const trend = Array.from({ length: pointCount }, (_, index) => {
    return {
      bucket: demoClock.date(pointCount - index - 1),
      requestCount: 720 + index * 41,
      frontendSampleCount: 720 + index * 41,
      serverDurationSampleCount: 720 + index * 41,
      errorCount: index % 6 === 0 ? 9 : 3,
      avgServerDurationMs: 88 + (index * 11) % 54,
      avgClientDurationMs: 132 + (index * 13) % 81,
    }
  })

  return {
    overview: {
      serverDurationSampleCount: trend.reduce((sum, item) => sum + item.serverDurationSampleCount, 0),
      totalRequests: trend.reduce((sum, item) => sum + item.requestCount, 0),
      frontendSampleCount: trend.reduce((sum, item) => sum + item.requestCount, 0),
      successRate: 99.24,
      avgServerDurationMs: 112,
      avgClientDurationMs: 168,
      p95ClientDurationMs: 326,
    },
    trend,
    slowEndpoints: [
      {
        routePattern: '/api/v1/statistics',
        method: 'GET',
        requestCount: 1240,
        serverDurationSampleCount: 1240,
        errorCount: 4,
        avgServerDurationMs: 238,
        avgClientDurationMs: 331,
        p95ClientDurationMs: 612,
      },
      {
        routePattern: '/api/v1/logs/audit/images',
        method: 'GET',
        requestCount: 885,
        serverDurationSampleCount: 885,
        errorCount: 8,
        avgServerDurationMs: 194,
        avgClientDurationMs: 286,
        p95ClientDurationMs: 520,
      },
      {
        routePattern: '/api/v1/scan/page/condition',
        method: 'POST',
        requestCount: 672,
        serverDurationSampleCount: 672,
        errorCount: 2,
        avgServerDurationMs: 151,
        avgClientDurationMs: 226,
        p95ClientDurationMs: 418,
      },
      {
        routePattern: '/api/v1/oss/migration/logs',
        method: 'GET',
        requestCount: 311,
        serverDurationSampleCount: 311,
        errorCount: 1,
        avgServerDurationMs: 127,
        avgClientDurationMs: 205,
        p95ClientDurationMs: 376,
      },
    ],
  }
}

function filterLogs(query: Record<string, QueryValue>, onlyAudit = false) {
  return (onlyAudit ? logs : accessRows).filter((item) => {
    const keyword = normalize(firstQuery(query.keyword))
    const username = normalize(firstQuery(query.username))
    const clientIp = normalize(firstQuery(query.clientIp))
    const requestUri = normalize(firstQuery(query.requestUri))
    const method = normalize(firstQuery(query.method))
    const auditAction = normalize(firstQuery(query.auditAction))
    const responseStatus = normalize(firstQuery(query.responseStatus))

    if (onlyAudit && !item.auditAction) { return false }
    const start = String(firstQuery(query.startTime) ?? '').replace('T', ' ')
    const end = String(firstQuery(query.endTime) ?? '').replace('T', ' ')
    if ((start && item.accessTime < start) || (end && item.accessTime > end)) { return false }
    if (/^request-id:[a-f0-9]{16}$/.test(keyword)) {
      if (item.requestId !== keyword.slice(11)) { return false }
    }
    else if (keyword && ![
      item.requestId,
      item.username,
      item.clientIp,
      item.requestUri,
      item.auditTarget,
      item.auditDescription,
    ].some(value => normalize(value).includes(keyword))) {
      return false
    }
    if (username && !normalize(item.username).includes(username)) { return false }
    if (clientIp && !normalize(item.clientIp).includes(clientIp)) { return false }
    if (requestUri && !normalize(item.requestUri).includes(requestUri)) { return false }
    if (method && normalize(item.method) !== method) { return false }
    if (auditAction && normalize(item.auditAction) !== auditAction) { return false }
    if (responseStatus && !String(item.responseStatus).startsWith(responseStatus)) { return false }
    return true
  })
}

function imageAuditAnalytics(filteredLogs = logs) {
  const auditLogs = filteredLogs.filter(item => item.auditAction)
  const trendMap = new Map<string, number>()
  const actionMap = new Map<string, number>()
  const userMap = new Map<string, number>()
  const targetMap = new Map<string, number>()

  auditLogs.forEach((item) => {
    const date = item.accessTime.slice(0, 10)
    trendMap.set(date, (trendMap.get(date) ?? 0) + 1)
    actionMap.set(item.auditAction, (actionMap.get(item.auditAction) ?? 0) + 1)
    userMap.set(item.username, (userMap.get(item.username) ?? 0) + 1)
    if (item.auditTarget && item.auditTarget !== 'search') {
      targetMap.set(item.auditTarget, (targetMap.get(item.auditTarget) ?? 0) + 1)
    }
  })

  return {
    totalAccesses: auditLogs.length,
    uniqueUsers: new Set(auditLogs.map(item => item.username)).size,
    uniqueTargets: new Set(auditLogs.map(item => item.auditTarget)).size,
    abnormalAccesses: auditLogs.filter(item => item.responseStatus >= 400).length,
    averageDurationMs: Math.round(auditLogs.reduce((sum, item) => sum + item.executeTime, 0) / Math.max(1, auditLogs.length)),
    trend: [...trendMap.entries()]
      .map(([date, count]) => ({ date, count }))
      .sort((a, b) => a.date.localeCompare(b.date)),
    actionDistribution: [...actionMap.entries()].map(([label, count]) => ({ label, count })),
    topTargets: [...targetMap.entries()]
      .map(([label, count]) => ({ label, count }))
      .sort((a, b) => b.count - a.count || a.label.localeCompare(b.label))
      .slice(0, 10),
    topUsers: [...userMap.entries()]
      .map(([label, count]) => ({ label, count }))
      .sort((a, b) => b.count - a.count || a.label.localeCompare(b.label))
      .slice(0, 5),
  }
}

const systemInfo = {
  application: {
    name: 'MRR Backend Mock',
    startTime: demoClock.dateTime(0, 6),
    runTime: '5小时 42分钟',
  },
  jvm: {
    javaVersion: '21.0.7',
    javaVendor: 'Eclipse Adoptium',
    availableProcessors: 8,
    maxMemory: '4.00 GB',
    totalMemory: '1.50 GB',
    freeMemory: '620 MB',
    usedMemory: '916 MB',
  },
  operatingSystem: {
    name: 'Mock Linux',
    version: '6.8',
    arch: 'amd64',
    availableProcessors: '8',
    systemLoadAverage: '0.42',
  },
}

const memoryInfo = {
  heap: {
    init: '256 MB',
    used: '916 MB',
    committed: '1.50 GB',
    max: '4.00 GB',
  },
  nonHeap: {
    init: '7 MB',
    used: '148 MB',
    committed: '162 MB',
    max: '-1',
  },
  usagePercent: '22.4%',
}

const runtimeInfo = {
  startTime: 1783939200000,
  uptimeMillis: 20_520_000,
  uptimeFormatted: '5小时 42分钟',
}

const healthInfo = {
  status: 'UP',
  timestamp: mockTimestamp,
  port: '18045',
  application: 'MRR Backend Mock',
  components: {
    database: { status: 'UP', usagePercent: '18%' },
    disk: { status: 'UP', usagePercent: '43%' },
    oss: { status: 'UP' },
  },
}

const systemProperties = {
  'java.version': systemInfo.jvm.javaVersion,
  'java.vendor': systemInfo.jvm.javaVendor,
  'os.name': systemInfo.operatingSystem.name,
  'os.version': systemInfo.operatingSystem.version,
  'os.arch': systemInfo.operatingSystem.arch,
}

export default defineFakeRoute([
  {
    url: '/api/v1/auth/login',
    method: 'POST',
    response: ({ body }) => ok({
      accessToken: 'mock-access-token',
      token: 'mock-access-token',
      user: {
        ...users[0],
        username: String(body.username || 'admin'),
      },
    }, '登录成功'),
  },
  {
    url: '/api/v1/auth/register',
    method: 'POST',
    response: ({ body }) => {
      const user: MockUser = {
        id: Math.max(...users.map(item => item.id)) + 1,
        username: String(body.username || `user${users.length + 1}`),
        displayName: String(body.displayName || body.username || '模拟用户'),
        roleCode: 'OPERATOR',
        roleName: '操作员',
        permissions: ['scan:read', 'statistics:read'],
        status: 'ACTIVE',
        lastLoginAt: mockTimestamp,
      }
      users.push(user)
      return ok({ accessToken: 'mock-access-token', token: 'mock-access-token', user }, '注册成功')
    },
  },
  {
    url: '/api/v1/auth/me',
    response: () => ok(users[0]),
  },
  {
    url: '/api/v1/auth/password/edit',
    method: 'POST',
    response: () => ok(null, '密码修改成功'),
  },
  {
    url: '/api/v1/auth/logout',
    method: 'POST',
    response: () => ok(null, '已退出登录'),
  },
  {
    url: '/api/v1/auth/users',
    response: ({ query }) => {
      const keyword = normalize(firstQuery(query.keyword))
      const roleCode = normalize(firstQuery(query.roleCode))
      const status = normalize(firstQuery(query.status))
      const filtered = filterMockUsers(users, { keyword, roleCode, status })
      return ok(paginate(orderMockUsers(filtered), query.page, query.size))
    },
  },
  {
    url: '/api/v1/auth/roles',
    response: () => ok(roles),
  },
  {
    url: '/api/v1/auth/roles/:code',
    method: 'PUT',
    response: ({ params, body }) => {
      const code = String(params.code)
      const role = roles.find(item => item.code === code)
      if (!role) { return demoError(404, '角色不存在') }
      if (!body?.expectedVersion) { return demoError(400, '缺少角色编辑版本，请刷新后重试') }
      if (body.expectedVersion !== role.editVersion) { return demoError(409, '角色已被其他操作修改，请刷新后重新编辑') }
      if (role.code.toUpperCase() === 'ADMIN') { return demoError(403, '管理员角色不可修改') }
      if (typeof body.name === 'string' && !body.name.trim()) { return demoError(400, '角色名称不能为空') }
      const next = { ...role, editVersion: (Number.parseInt(role.editVersion.slice(-8), 16) + 1).toString(16).padStart(64, '0') }
      if (typeof body.name === 'string') { next.name = body.name }
      if (typeof body.description === 'string') { next.description = body.description }
      if (typeof body.permissions === 'string') { next.permissions = body.permissions }
      if (typeof body.sortOrder === 'number') { next.sortOrder = body.sortOrder }
      roles = roles.map(item => item.code === code ? next : item)
      return ok(next)
    },
  },
  {
    url: '/api/v1/auth/users/:id',
    method: 'PUT',
    response: ({ params, body }) => {
      const id = Number(params.id)
      users = users.map(user => user.id === id ? { ...user, ...body, id } : user)
      return ok(users.find(user => user.id === id))
    },
  },
  {
    url: '/api/v1/auth/users/:id',
    method: 'DELETE',
    response: ({ params }) => {
      users = users.filter(user => user.id !== Number(params.id))
      return ok(null, '用户已停用')
    },
  },
  {
    url: '/api/v1/scan/cursor/condition',
    method: 'POST',
    response: ({ query, body }) => {
      const key = (value: unknown) => String(value ?? '').trim().replace(/^0+(?=\d)/, '')
      const size = Math.max(1, Math.min(Number(query.size) || 20, 1000))
      const legacy = String(query.legacyContains) === 'true'
      const found = scans.filter(row => Number(row.id) > Number(query.afterId || 0)
        && (legacy
          ? matchesLegacyScan(row, body ?? {})
          : ((!body?.bah || key(row.bah) === key(body.bah))
            && (!body?.sjh || key(row.sjh) === key(body.sjh))
            && (!body?.brxh || row.brxh === body.brxh)
            && (!body?.openerNo || row.openerNo === body.openerNo)
            && (body?.btype == null || row.btype === Number(body.btype)))))
        .sort((a, b) => Number(a.id) - Number(b.id))
      const list = found.slice(0, size)
      return ok({ list, hasMore: found.length > size, nextCursorId: found.length > size ? Number(list[list.length - 1]?.id) : undefined, size })
    },
  },
  {
    url: '/api/v1/scan/page',
    response: ({ query }) => ok(paginate(scans, query.page, query.size)),
  },
  {
    url: '/api/v1/scan/page/condition',
    method: 'POST',
    response: ({ query, body }) => ok(paginate(filterScans(scans, body), query.page, query.size)),
  },
  {
    url: '/api/v1/scan/batch-download',
    method: 'POST',
    response: async ({ body }) => {
      const ids = body?.ids
      if (!Array.isArray(ids) || !ids.length || ids.length > 200) { return demoError(400, '请选择 1 至 200 条记录') }
      const zip = new JSZip()
      ids.forEach((_, i) => zip.file(`demo-${i + 1}.txt`, 'MRR synthetic record'))
      return ok({ base64: await zip.generateAsync({ type: 'base64' }) })
    },
  },
  {
    url: '/api/v1/scan/condition',
    method: 'POST',
    response: ({ body }) => ok(filterScans(scans, body)),
  },
  {
    url: '/api/v1/scan/bah/:bah',
    response: ({ params }) => ok(scans.filter(item => item.bah === String(params.bah))),
  },
  {
    url: '/api/v1/scan/brxh/:brxh',
    response: ({ params }) => ok(scans.filter(item => item.brxh === String(params.brxh))),
  },
  {
    url: '/api/v1/scan/:id',
    response: ({ params }) => ok(scans.find(item => item.id === Number(params.id)) ?? null),
  },
  {
    url: '/api/v1/scan',
    method: 'POST',
    response: ({ body }) => {
      const item = {
        ...scans[0],
        ...body,
        id: Math.max(...scans.map(record => record.id)) + 1,
      } as MockScanRecord
      scans.unshift(item)
      return ok(item, '扫描记录创建成功')
    },
  },
  {
    url: '/api/v1/scan/:id',
    method: 'PUT',
    response: ({ params, body }) => {
      const id = Number(params.id)
      const index = scans.findIndex(item => item.id === id)
      if (index >= 0) { scans[index] = { ...scans[index], ...body, id } }
      return ok(scans[index] ?? null, '扫描记录更新成功')
    },
  },
  {
    url: '/api/v1/scan/:id',
    method: 'DELETE',
    response: ({ params }) => {
      const index = scans.findIndex(item => item.id === Number(params.id))
      if (index >= 0) { scans.splice(index, 1) }
      return ok(null, '扫描记录删除成功')
    },
  },
  {
    url: '/api/v1/statistics',
    response: ({ query }) => statisticsPage(filteredStatistics(query), query),
  },
  {
    url: '/api/v1/statistics/batch-query',
    method: 'POST',
    response: ({ body }) => {
      const rows = batchStatistics(body)
      return rows ? statisticsPage(rows, body) : demoError(400, '批量查询编号无效')
    },
  },
  {
    url: '/api/v1/statistics/summary',
    response: () => ok(statisticsSummary()),
  },
  {
    url: '/api/v1/statistics/date-summary',
    response: () => ok(dateSummary()),
  },
  {
    url: '/api/v1/statistics/dashboard',
    response: () => {
      const summary = statisticsSummary()
      const byBah = new Map<string, { bah: string, recordCount: number, totalPages: number }>()
      statisticsRows().forEach((row) => {
        const current = byBah.get(row.bah) ?? { bah: row.bah, recordCount: 0, totalPages: 0 }
        current.recordCount += 1
        current.totalPages += row.pages
        byBah.set(row.bah, current)
      })
      return ok({
        overview: summary.total,
        uniqueBAHCount: summary.uniqueBAHCount,
        recentTrend: dateSummary().slice(-14),
        topBAH: [...byBah.values()].sort((a, b) => b.totalPages - a.totalPages).slice(0, 10),
      })
    },
  },
  {
    url: '/api/v1/statistics/bah-summary',
    response: ({ query }) => {
      const grouped = new Map<string, { bah: string, recordCount: number, totalPages: number }>()
      statisticsRows().forEach((row) => {
        const current = grouped.get(row.bah) ?? { bah: row.bah, recordCount: 0, totalPages: 0 }
        current.recordCount += 1
        current.totalPages += row.pages
        grouped.set(row.bah, current)
      })
      const rows = [...grouped.values()].sort((a, b) => a.bah.localeCompare(b.bah))
      if (query.page === undefined && query.size === undefined) { return ok(rows) }
      const page = Number(firstQuery(query.page))
      const size = Number(firstQuery(query.size))
      if (!Number.isInteger(page) || page < 1 || !Number.isInteger(size) || size < 1 || size > 1000 || (page - 1) * size > 2147483647) {
        return { code: 400, message: '分页参数无效' }
      }
      return ok(paginate(rows, query.page, query.size).list)
    },
  },
  {
    url: '/api/v1/statistics/type-summary',
    response: () => ok(statisticsSummary().byType),
  },
  {
    url: '/api/v1/statistics/date-summary/condition',
    response: ({ query }) => {
      const startDate = normalize(firstQuery(query.startDate))
      const endDate = normalize(firstQuery(query.endDate))
      return ok(dateSummary(filteredStatistics({
        type: query.type,
        startDate: startDate || (endDate ? `${endDate.slice(0, 4)}-01-01` : undefined),
        endDate: endDate || (startDate ? demoClock.date() : undefined),
      })))
    },
  },
  {
    url: '/api/v1/statistics/bah/:bah',
    response: ({ params }) => ok(statisticsRows().filter(item => item.bah === String(params.bah))),
  },
  {
    url: '/api/v1/statistics/date/:date',
    response: ({ params }) => ok(statisticsRows().filter(item => item.date === calendarDay(params.date))),
  },
  {
    url: '/api/v1/statistics/export/csv',
    headers: statisticsCsvHeaders,
    response: ({ query }) => statisticsCsv(filteredStatistics(query)),
  },
  {
    url: '/api/v1/statistics/batch-query/export/csv',
    method: 'POST',
    headers: statisticsCsvHeaders,
    response: ({ body }) => {
      const rows = batchStatistics(body)
      return rows ? statisticsCsv(rows) : demoError(400, '批量查询编号无效')
    },
  },
  {
    url: '/api/v1/patients',
    response: ({ query }) => {
      const keyword = normalize(firstQuery(query.keyword))
      const filtered = patients.filter(item => matchesPatient(item, keyword))
      return ok(paginate(filtered, query.page, query.size))
    },
  },
  {
    url: '/api/v1/patients/query',
    method: 'POST',
    response: ({ body }) => {
      const keyword = normalize(body?.keyword)
      const filtered = patients.filter(item => matchesPatient(item, keyword))
      return ok(paginate(filtered, String(body?.page ?? 1), String(body?.size ?? 20)))
    },
  },
  {
    url: '/api/v1/patients/bah/:bah',
    response: ({ params }) => ok(patients.filter(item => item.bah === String(params.bah))),
  },
  {
    url: '/api/v1/patients/idcard',
    method: 'POST',
    response: ({ body }) => /^\d{15}(?:\d{2}[0-9X])?$/i.test(String(body?.idCard ?? ''))
      ? ok(patients.filter(item => item.idCard === String(body.idCard)))
      : { code: 400, message: '身份证号格式不正确', data: null },
  },
  {
    url: '/api/v1/patients/idcard/:idCard',
    response: ({ params }) => /^\d{15}(?:\d{2}[0-9X])?$/i.test(String(params.idCard))
      ? ok(patients.filter(item => item.idCard === String(params.idCard)))
      : { code: 400, message: '身份证号格式不正确', data: null },
  },
  {
    url: '/api/v1/logs/audit/operations/watch',
    response: () => {
      const { alerts, startTime, endTime } = operationReport({ startTime: demoClock.dateTime(0, 0, 10) })
      return ok({ startTime, endTime, count: alerts.items.length, hasMore: alerts.hasMore })
    },
  },
  {
    url: '/api/v1/logs/audit/operations',
    response: ({ query }) => ok(operationReport(query)),
  },
  {
    url: '/api/v1/logs/search',
    response: ({ query }) => ok(paginate(filterLogs(query), query.page, query.size)),
  },
  {
    url: '/api/v1/logs/audit/images',
    response: ({ query }) => ok(paginate(filterLogs(query, true), query.page, query.size)),
  },
  {
    url: '/api/v1/logs/audit/images/export',
    response: ({ query }) => {
      const scope = String(query.scope ?? 'all')
      const value = String(query.value ?? '')
      if (!['all', 'user', 'target'].includes(scope) || (scope !== 'all' && !value.trim()) || (scope === 'target' && value.includes('[REDACTED]'))) { return demoError(400, '无效审计导出范围') }
      const rows = filterLogs(query, true).filter(row => scope === 'all' || (scope === 'user' ? row.username === value : row.auditTarget === value))
      return demoOk({
        name: 'mrr-demo-image-audit.csv',
        text: createCsvText(['id', 'username', 'auditAction', 'auditTarget', 'responseStatus', 'accessTime', 'executeTime'], rows.map(row => [row.id, row.username, row.auditAction, row.auditTarget, row.responseStatus, row.accessTime, row.executeTime])),
      })
    },
  },
  {
    url: '/api/v1/logs/audit/images/analytics',
    response: ({ query }) => ok(imageAuditAnalytics(filterLogs(query, true))),
  },
  {
    url: '/api/v1/logs/retention/cleanup',
    method: 'POST',
    response: () => ok(null, '模拟清理完成'),
  },
  {
    url: '/api/v1/logs/retention/export',
    headers: {
      'content-type': 'text/csv; charset=utf-8',
      'content-disposition': 'attachment; filename="mock-logs.csv"',
    },
    response: () => 'id,username,requestUri,responseStatus\n1,admin,/api/v1/mock,200',
  },
  {
    url: '/api/v1/logs/:id',
    response: ({ params }) => ok(accessRows.find(item => item.id === Number(params.id)) ?? null),
  },
  {
    url: '/api/v1/response-metrics/frontend/batch',
    method: 'POST',
    response: () => ok(null),
  },
  {
    url: '/api/v1/response-metrics/analysis',
    response: ({ query }) => ok(buildResponseAnalysis(toNumber(query.days, 7))),
  },
  {
    url: '/api/v1/system/health',
    response: () => ok(healthInfo),
  },
  {
    url: '/api/v1/system/overview',
    response: () => ok({
      info: systemInfo,
      memory: memoryInfo,
      runtime: runtimeInfo,
      health: healthInfo,
      properties: systemProperties,
      gc: {
        G1YoungGeneration: { name: 'G1 Young Generation', count: 328, timeMs: 1840 },
        G1OldGeneration: { name: 'G1 Old Generation', count: 4, timeMs: 611 },
        totalCollections: 332,
        totalTimeMs: 2451,
      },
      threads: {
        currentCount: 48,
        daemonCount: 42,
        peakCount: 67,
        totalStarted: 512,
      },
    }),
  },
  {
    url: '/api/v1/system/runtime',
    response: () => ok(runtimeInfo),
  },
  {
    url: '/api/v1/system/memory',
    response: () => ok(memoryInfo),
  },
  {
    url: '/api/v1/system/info',
    response: () => ok(systemInfo),
  },
  {
    url: '/api/v1/system/properties',
    response: () => ok(systemProperties),
  },
  {
    url: '/actuator/health',
    response: () => ({ status: 'UP', components: healthInfo.components }),
  },
  {
    url: '/actuator/metrics',
    response: () => ({
      names: [
        'hikaricp.connections.active',
        'hikaricp.connections.idle',
        'hikaricp.connections.pending',
      ],
    }),
  },
  {
    url: '/actuator/metrics/:name',
    response: ({ params }) => {
      const values: Record<string, number> = {
        'hikaricp.connections.active': 4,
        'hikaricp.connections.idle': 6,
        'hikaricp.connections.pending': 0,
      }
      const name = String(params.name)
      return {
        name,
        description: `Mock metric for ${name}`,
        baseUnit: 'connections',
        measurements: [{ statistic: 'VALUE', value: values[name] ?? 0 }],
      }
    },
  },
  {
    url: '/api/v1/settings',
    response: () => ok(settings),
  },
  {
    url: '/api/v1/settings',
    method: 'PUT',
    response: ({ body }) => {
      const { _expected, ...changes } = body ?? {}
      if (!Object.entries(changes).every(([key, value]) => validateRuntimeSetting(key, value))) { return demoError(400, '无效演示设置值') }
      const keys = new Set(Object.keys(changes))
      includePrintOriginals(keys, changes.archivePrintTemplate)
      if (!matchesSettings(_expected, [...keys])) { return demoError(409, '设置已变化，请重新核对') }
      settings = { ...settings, ...changes }
      return ok(null, '设置保存成功')
    },
  },
  {
    url: '/api/v1/settings/archive',
    response: () => ok(Object.fromEntries(Object.entries(settings).filter(([key]) => archiveKeys.has(key)))),
  },
  {
    url: '/api/v1/settings/ui',
    response: () => ok(settings.adminAppSettings ? { adminAppSettings: settings.adminAppSettings } : {}),
  },
  {
    url: '/api/v1/settings/schema',
    response: () => ok(runtimeSchema(settings)),
  },
  {
    url: '/api/v1/settings/:key',
    method: 'DELETE',
    response: ({ params, body }) => {
      const key = decodeURIComponent(String(params.key))
      const keys = new Set([key])
      includePrintOriginals(keys, defaultPrintTemplates.archivePrintTemplate)
      if (!matchesSettings(body?._expected, [...keys])) { return demoError(409, '设置已变化，请重新核对') }
      if (!archiveKeys.has(key) && !registeredRuntimeSetting(key)) { return demoError(400, '仅支持恢复已登记的演示参数') }
      delete settings[key]
      return ok(null, '演示参数已恢复默认')
    },
  },
  {
    url: '/api/v1/settings/:key',
    response: ({ params }) => ok(settings[decodeURIComponent(String(params.key))] ?? ''),
  },
  {
    url: '/api/v1/settings/:key',
    method: 'PUT',
    response: ({ params, body }) => {
      const key = decodeURIComponent(String(params.key))
      const value = String(body.value ?? '')
      const keys = new Set([key])
      includePrintOriginals(keys, value)
      if (!matchesSettings(body?._expected, [...keys])) { return demoError(409, '设置已变化，请重新核对') }
      if (!validateRuntimeSetting(key, value)) { return demoError(400, '无效演示设置值') }
      settings[key] = value
      return ok(null, '设置保存成功')
    },
  },
  {
    url: '/api/v1/oss/url/:scanId',
    response: ({ params }) => {
      const scan = scans.find(item => item.id === Number(params.scanId))
      return scan?.ossUrl
        ? ok({ scanId: scan.id, ossUrl: scan.ossUrl })
        : { code: 404, message: '该演示记录未迁移到 OSS', data: null }
    },
  },
])
