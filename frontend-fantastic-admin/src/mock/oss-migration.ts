import type { FakeRouteConfig } from 'vite-plugin-fake-server/client'
import type { MockScanRecord } from '../mock-support/records'
import { defineFakeRoute } from 'vite-plugin-fake-server/client'
import { requiresSjhForBah, toMedicalRecordCodeSearchTerm } from '@/utils/medical-record-code'
import { migrationSnapshot } from '../mock-support/migration'
import { demoMigrationJobs } from '../mock-support/migration-jobs'
import { demoMigrationJournal } from '../mock-support/migration-journal'
import { sharedObjectEntries, sharedObjectUrl } from '../mock-support/oss-browser'
import { demoRecords } from '../mock-support/records'
import { boundedInt, demoError, demoPage } from '../mock-support/response'

function ok<T>(data: T, message = '操作成功') {
  return {
    code: 200,
    message,
    data,
    timestamp: new Date().toISOString(),
  }
}

function snapshot() {
  demoMigrationJobs.advance()
  return migrationSnapshot(demoRecords.scans)
}

function activeJob() {
  demoMigrationJobs.advance()
  return demoMigrationJobs.active()
}

function browserDirectory(name: string, key: string) {
  return {
    name,
    key,
    directory: true,
    size: 0,
  }
}

function browserFile(name: string, key: string, size: number, storageClass = 'STANDARD') {
  return {
    name,
    key,
    directory: false,
    size,
    lastModified: new Date(Date.now() - size).toISOString(),
    etag: `mock-etag-${name}`,
    storageClass,
  }
}

function browserEntries(prefix: string, continuationToken?: string) {
  if (prefix === 'medical-records/') {
    return [
      browserDirectory('0012', 'medical-records/0012/'),
      browserDirectory('0013', 'medical-records/0013/'),
      browserDirectory('0024', 'medical-records/0024/'),
      ...sharedObjectEntries(demoRecords.scans, prefix),
    ]
  }
  if (prefix === 'medical-records/0012/') {
    return [
      browserDirectory('00123456-00789124', 'medical-records/0012/00123456-00789124/'),
      browserDirectory('00124567-00880211', 'medical-records/0012/00124567-00880211/'),
    ]
  }
  if (prefix === 'medical-records/0012/00123456-00789124/') {
    if (continuationToken === 'mock-page-2') {
      return Array.from({ length: 6 }, (_, index) => browserFile(
        `${String(index + 201).padStart(4, '0')}.jpg`,
        `medical-records/0012/00123456-00789124/${String(index + 201).padStart(4, '0')}.jpg`,
        260000 + index * 1200,
      ))
    }
    return [
      browserFile('0001.jpg', 'medical-records/0012/00123456-00789124/0001.jpg', 235000),
      browserFile('0002.jpg', 'medical-records/0012/00123456-00789124/0002.jpg', 248000),
      browserFile('0003.tif', 'medical-records/0012/00123456-00789124/0003.tif', 310000, 'IA'),
      browserFile('病案目录说明.txt', 'medical-records/0012/00123456-00789124/病案目录说明.txt', 1200),
    ]
  }
  return sharedObjectEntries(demoRecords.scans, prefix)
}

function browserPage(query: Record<string, unknown>) {
  const prefix = String(query.prefix || 'medical-records/')
  const continuationToken = query.continuationToken ? String(query.continuationToken) : undefined
  demoMigrationJobs.advance()
  const legacyPage = prefix === 'medical-records/0012/00123456-00789124/'
  const maxKeys = boundedInt(query.maxKeys, 200, 1000)
  const allEntries = browserEntries(prefix, continuationToken)
  const offset = !legacyPage && /^shared-page-\d+$/.test(continuationToken ?? '') ? Number(continuationToken?.slice(12)) : 0
  const entries = legacyPage ? allEntries : allEntries.slice(offset, offset + maxKeys)
  const truncated = legacyPage ? !continuationToken : offset + entries.length < allEntries.length
  const nextContinuationToken = truncated ? (legacyPage ? 'mock-page-2' : `shared-page-${offset + entries.length}`) : null
  return {
    configured: true,
    bucket: 'mrr-medical-records',
    endpoint: 'oss.hospital.example:9443',
    region: 'us-east-1',
    rootPrefix: 'medical-records/',
    prefix,
    entries,
    nextContinuationToken,
    truncated,
    maxKeys,
    loadedDirectories: entries.filter(entry => entry.directory).length,
    loadedFiles: entries.filter(entry => !entry.directory).length,
    loadedBytes: entries.reduce((sum, entry) => sum + (entry.directory ? 0 : entry.size), 0),
  }
}

function filteredRecords(records: MockScanRecord[], query: Record<string, unknown>) {
  const limit = boundedInt(query.limit, 100, 500)
  const filtered = records.filter((item) => {
    return (!query.folder || item.folder === query.folder)
      && (!query.bah || item.bah === query.bah)
      && (!query.sjh || item.sjh === query.sjh)
  })
  return {
    list: filtered.slice(0, limit),
    returned: Math.min(filtered.length, limit),
    limit,
    hasMore: filtered.length > limit,
  }
}

function migrationLogsResponse(query: Record<string, unknown>) {
  demoMigrationJobs.advance()
  return ok(demoPage(demoMigrationJournal.list(query), query.page, query.size))
}

// 演示仅保存状态，不保留、记录或转发任何凭据。
let mockCredentialSaved = false
let mockPendingRestart = false
let mockBootId = 1
let mockRestartAt = 0
const initialMockTarget = { endpoint: 'https://oss.hospital.example:9443', bucket: 'mrr-medical-records', region: 'us-east-1', pathStyleAccess: true }
let mockTarget = { ...initialMockTarget }

// 新旧路径分别注册，便于静态覆盖检查，校验与写入仍共用同一实现。
const uploadArchive: Exclude<FakeRouteConfig, unknown[]>['response'] = ({ params, body }) => {
  if (activeJob()) {
    return demoError(409, '演示迁移任务运行期间不能手动上传')
  }
  const bah = String(params.bah).trim()
  const shelf = toMedicalRecordCodeSearchTerm(body?.sjh)
  if (requiresSjhForBah(bah) && !shelf) { return demoError(400, '请提供对应上架号') }
  const matches = demoRecords.scans.filter(scan => scan.uploadFlag
    && toMedicalRecordCodeSearchTerm(scan.bah) === toMedicalRecordCodeSearchTerm(bah)
    && (!shelf || toMedicalRecordCodeSearchTerm(scan.sjh) === shelf))
  const archive = matches[0]?.archiveId
  if (!archive || matches.some(scan => scan.archiveId !== archive)
    || demoRecords.scans.some(scan => scan.uploadFlag && scan.archiveId === archive && !matches.includes(scan))) {
    return demoError(409, '未能唯一确认演示病案')
  }
  const ids = matches.map(scan => scan.id)
  if (!ids.length) { return demoError(404, '未找到可上传的演示病案记录') }
  return ok({ bah, ...demoMigrationJournal.upload(ids) }, '上传完成')
}

export default defineFakeRoute([
  {
    url: '/api/v1/system/oss-capabilities',
    method: 'get',
    response: () => ok({ configured: true, writeEnabled: true, loadedGeneration: 0, conditionalCreate: false, pathStyleAccess: true }),
  },
  {
    url: '/api/v1/system/oss-capabilities',
    method: 'post',
    response: ({ body }) => {
      if (!['read', 'write'].includes(body?.mode) || (body.mode === 'write' && body.confirmed !== true)) { return demoError(400, '请确认隔离检测') }
      const checks = [{ id: 'list', status: 'passed', message: '演示：正式 Bucket 列表请求成功（未读取病案）', elapsedMs: 12 }]
      if (body.mode === 'write') {
        checks.push(
          { id: 'put', status: 'passed', message: '演示：独立测试 Bucket 写入成功', elapsedMs: 18 },
          { id: 'read', status: 'passed', message: '演示：回读字节一致', elapsedMs: 9 },
          { id: 'md5', status: 'passed', message: '演示：服务拒绝错误摘要', elapsedMs: 8 },
          { id: 'conditional', status: 'unknown', message: '演示：尚未确认真实服务的条件写入能力', elapsedMs: 10 },
          { id: 'cleanup', status: 'passed', message: '演示：测试键当前对象已不可见', elapsedMs: 14 },
        )
      }
      return ok({ mode: body.mode, checkedAt: new Date().toISOString(), loadedGeneration: 0, checks, cleanup: body.mode === 'write' ? 'current_objects_absent' : 'not_applicable', probePrefix: body.mode === 'write' ? 'mrr-capability-probe/synthetic-demo/' : null, payloadBytes: body.mode === 'write' ? 65536 : 0 })
    },
  },
  {
    url: '/api/v1/system/backend-restart',
    method: 'get',
    response: () => {
      if (mockRestartAt && Date.now() >= mockRestartAt) {
        mockRestartAt = 0
        mockBootId++
        mockPendingRestart = false
      }
      return ok({ available: true, databaseCheck: 'IDLE', bootId: String(mockBootId), restarting: mockRestartAt > 0 })
    },
  },
  {
    url: '/api/v1/system/backend-restart',
    method: 'post',
    response: ({ body }) => {
      if (!body?.confirmed || body?.currentPassword !== 'synthetic-password') { return demoError(403, '仅允许演示管理员密码') }
      if (mockRestartAt) { return demoError(409, '已有重启请求') }
      mockRestartAt = Date.now() + 2500
      return ok({ bootId: String(mockBootId), accepted: true, uncertain: false })
    },
  },
  {
    url: '/api/v1/system/oss-credentials/mock-reset',
    method: 'post',
    response: () => {
      mockCredentialSaved = false
      mockPendingRestart = false
      mockRestartAt = 0
      mockTarget = { ...initialMockTarget }
      return ok(null, '演示配置已重置')
    },
  },
  {
    url: '/api/v1/system/oss-credentials',
    method: 'get',
    response: () => ok({ enabled: true, saved: mockCredentialSaved, pendingRestart: mockPendingRestart, target: mockTarget, targetLocked: mockCredentialSaved }),
  },
  {
    url: '/api/v1/system/oss-credentials',
    method: 'post',
    response: ({ body }) => {
      if (body?.accessKeyId !== 'synthetic-id' || body?.accessKeySecret !== 'synthetic-secret' || body?.currentPassword !== 'synthetic-password') {
        return demoError(400, '仅允许使用页面提示的演示凭据')
      }
      if (!mockCredentialSaved) {
        if (typeof body?.endpoint !== 'string' || typeof body?.bucket !== 'string' || typeof body?.region !== 'string' || !body.endpoint.trim() || !body.bucket.trim() || !body.region.trim()) { return demoError(400, '存储目标不能为空') }
        mockTarget = { endpoint: body.endpoint, bucket: body.bucket, region: body.region, pathStyleAccess: body.pathStyleAccess !== false }
      }
      else if (body?.endpoint !== undefined || body?.bucket !== undefined || body?.region !== undefined || body?.pathStyleAccess !== undefined) { return demoError(409, '存储目标已绑定，切换目标需单独迁移') }
      mockCredentialSaved = true
      mockPendingRestart = true
      return ok(null, '演示凭据已保存')
    },
  },
  {
    url: '/api/v1/oss/browser/mock-content',
    headers: { 'content-type': 'text/plain; charset=utf-8', 'cache-control': 'no-store' },
    // 纯静态 Mock 产物只支持 response；开发服务器继续使用 rawResponse。
    response: () => 'OSS 文件浏览演示数据\n<示例>用于检查目录说明的文本显示。</示例>\n',
    rawResponse: (_request, response) => {
      response.setHeader('Content-Type', 'text/plain; charset=utf-8')
      response.setHeader('Cache-Control', 'no-store')
      response.end('OSS 文件浏览演示数据\n<示例>用于检查目录说明的文本显示。</示例>\n')
    },
  },
  {
    url: '/api/v1/oss/browser/url',
    response: ({ query }) => {
      const key = String((query as Record<string, unknown>)?.key || '')
      demoMigrationJobs.advance()
      const sharedUrl = sharedObjectUrl(demoRecords.scans, key)
      if (sharedUrl) { return ok({ key, ossUrl: sharedUrl }) }
      // Legacy storage-preview examples are retained for navigation regressions.
      const prefix = key.slice(0, key.lastIndexOf('/') + 1)
      const legacyPrefix = 'medical-records/0012/00123456-00789124/'
      const legacyFile = prefix === legacyPrefix
        && [...browserEntries(prefix), ...browserEntries(prefix, 'mock-page-2')].some(entry => !entry.directory && entry.key === key)
      if (!legacyFile) { return demoError(404, '演示 OSS 对象不存在') }
      const demoImage = /\.(?:jpg|tif)$/i.test(key)
      return ok({
        key,
        ossUrl: demoImage ? '/pwa/icon-192.png' : '/proxy/api/v1/oss/browser/mock-content',
      })
    },
  },
  {
    url: '/api/v1/oss/browser',
    response: ({ query }) => ok(browserPage((query ?? {}) as Record<string, unknown>)),
  },
  {
    url: '/api/v1/oss/migration/statistics',
    response: () => ok(snapshot().statistics),
  },
  {
    url: '/api/v1/oss/migration/readiness',
    response: ({ query }) => {
      const state = snapshot()
      const active = activeJob()
      const sample = state.pending.slice(0, boundedInt(query?.sampleSize, 100, 200))
      const warnings: string[] = []
      if (state.waiting.length) { warnings.push(`演示：${state.waiting.length} 条记录等待合法上架号`) }
      if (active) { warnings.push('已有演示迁移任务，请先完成或取消') }
      if (!sample.length) { warnings.push('当前没有可领取的演示记录') }
      return ok({
        ready: !active && sample.length > 0,
        ossConfigured: true,
        ossConnection: { status: 'passed', message: '演示：列表请求通过', checkedAt: new Date().toISOString(), loadedGeneration: 0 },
        sourcePathConfigured: true,
        sourcePathReadable: true,
        noActiveJob: !active,
        activeJob: active,
        pendingCount: state.pending.length,
        sampleSize: sample.length,
        sampleReadableCount: sample.length,
        sampleMissingCount: 0,
        sampleInvalidCount: 0,
        recommendedMode: state.statistics.migratedCount ? 'batch' : 'pilot',
        recommendedAction: '演示：限定数量的模拟迁移，不访问真实存储',
        warnings,
      })
    },
  },
  {
    url: '/api/v1/oss/migration/pending',
    response: ({ query }) => {
      const filtered = snapshot().pending.filter(item => !query?.folder || item.folder === query.folder)
      const limit = boundedInt(query?.limit, 100, 500)
      return ok({ list: filtered.slice(0, limit), total: filtered.length, limit })
    },
  },
  {
    url: '/api/v1/oss/migration/pending-folders',
    response: () => ok(snapshot().folders),
  },
  {
    url: '/api/v1/oss/migration/management/pending',
    response: ({ query }) => ok(filteredRecords(snapshot().pending, (query ?? {}) as Record<string, unknown>)),
  },
  {
    url: '/api/v1/oss/migration/management/waiting-sjh',
    response: ({ query }) => ok(filteredRecords(snapshot().waiting, (query ?? {}) as Record<string, unknown>)),
  },
  {
    url: '/api/v1/oss/migration/jobs',
    method: 'get',
    response: ({ query }) => {
      demoMigrationJobs.advance()
      return ok(demoPage(demoMigrationJobs.list(), query?.page, query?.size))
    },
  },
  {
    url: '/api/v1/oss/migration/jobs',
    method: 'post',
    response: ({ body }) => {
      const mode = String(body?.mode ?? '')
      if (!['pilot', 'batch', 'full', 'auto'].includes(mode)) {
        return demoError(400, '无效的演示迁移模式')
      }
      const job = demoMigrationJobs.create({
        mode: mode as 'pilot' | 'batch' | 'full' | 'auto',
        folder: String(body?.folder ?? ''),
        migrationUnit: body?.migrationUnit === 'archive' ? 'archive' : 'scan',
        minSjh: body?.minSjh == null ? undefined : String(body.minSjh),
        maxSjh: body?.maxSjh == null ? undefined : String(body.maxSjh),
        limit: mode === 'auto' ? undefined : body?.migrationUnit === 'archive' ? boundedInt(body?.limit, 100, 1000) : boundedInt(body?.limit, 500, 10000),
      })
      return job ? ok(job, '演示迁移任务已创建') : demoError(409, '当前范围没有可领取的演示记录')
    },
  },
  {
    url: '/api/v1/oss/migration/jobs/:id/pause',
    method: 'post',
    response: ({ params }) => {
      const job = demoMigrationJobs.pause(Number(params.id))
      return job ? ok(job) : demoError(409, '当前任务不可暂停')
    },
  },
  {
    url: '/api/v1/oss/migration/jobs/:id/resume',
    method: 'post',
    response: ({ params }) => {
      const job = demoMigrationJobs.resume(Number(params.id))
      return job ? ok(job) : demoError(409, '当前任务不可继续')
    },
  },
  {
    url: '/api/v1/oss/migration/archives',
    method: 'get',
    response: ({ query }) => {
      demoMigrationJobs.advance()
      return ok(demoPage(demoMigrationJobs.history(String(query?.status ?? ''), String(query?.code ?? '')), query?.page, query?.size))
    },
  },
  {
    url: '/api/v1/oss/migration/archives/summary',
    method: 'get',
    response: () => { demoMigrationJobs.advance(); return ok(demoMigrationJobs.summary()) },
  },
  {
    url: '/api/v1/oss/migration/archives/next',
    method: 'get',
    response: () => { demoMigrationJobs.advance(); return ok(demoMigrationJobs.candidates()) },
  },
  {
    url: '/api/v1/oss/migration/archives/:id/unmigrated',
    method: 'get',
    response: ({ params, query }) => {
      demoMigrationJobs.advance()
      const issues = demoMigrationJobs.issues(Number(params.id), Number(query?.afterId ?? 0), boundedInt(query?.limit, 20, 100))
      return issues ? ok(issues) : demoError(404, '病案迁移记录不存在')
    },
  },
  {
    url: '/api/v1/oss/migration/jobs/:id/cancel',
    method: 'post',
    response: ({ params }) => {
      const id = Number(params.id)
      if (!demoMigrationJobs.list().some(job => job.id === id)) { return demoError(404, '演示任务不存在') }
      const job = demoMigrationJobs.cancel(id)
      return job ? ok(job, '演示任务已取消') : demoError(409, '演示任务当前不可取消')
    },
  },
  {
    url: '/api/v1/oss/migration/jobs/:id',
    response: ({ params }) => {
      demoMigrationJobs.advance()
      const job = demoMigrationJobs.list().find(item => item.id === Number(params.id))
      return job ? ok(job) : demoError(404, '演示任务不存在')
    },
  },
  {
    url: '/api/v1/oss/migration/management/logs',
    response: ({ query }) => migrationLogsResponse((query ?? {}) as Record<string, unknown>),
  },
  {
    url: '/api/v1/oss/migration/logs',
    response: ({ query }) => migrationLogsResponse((query ?? {}) as Record<string, unknown>),
  },
  {
    url: '/api/v1/oss/migration/retry',
    method: 'post',
    response: ({ body }) => {
      if (activeJob()) {
        return demoError(409, '演示迁移任务运行期间不能重置失败记录')
      }
      const ids = (body as { scanIds?: unknown } | undefined)?.scanIds
      if (!Array.isArray(ids) || !ids.length || ids.length > 500 || !ids.every(id => Number.isSafeInteger(id) && id > 0)) {
        return demoError(400, '请输入有效的演示扫描编号（最多500条）')
      }
      return ok({ updated: demoMigrationJournal.reset(ids) }, '失败记录已重置')
    },
  },
  {
    url: '/api/v1/oss/upload',
    method: 'post',
    response: ({ body }) => {
      if (activeJob()) {
        return demoError(409, '演示迁移任务运行期间不能手动上传')
      }
      const ids = (body as { scanIds?: unknown } | undefined)?.scanIds
      if (!Array.isArray(ids) || !ids.length || ids.length > 500 || !ids.every(id => Number.isSafeInteger(id) && id > 0)) {
        return demoError(400, '请输入有效的演示扫描编号（最多500条）')
      }
      return ok(demoMigrationJournal.upload(ids), '上传完成')
    },
  },
  {
    url: '/api/v1/oss/upload/folder/:folder',
    method: 'post',
    response: ({ params }) => {
      if (activeJob()) { return demoError(409, '演示迁移任务运行期间不能手动上传') }
      const raw = String(params.folder)
      const folder = raw.includes('%') ? decodeURIComponent(raw) : raw
      const ids = demoRecords.scans.filter(scan => scan.folder === folder && scan.uploadFlag).map(scan => scan.id)
      if (!ids.length) { return demoError(404, '未找到可上传的演示目录') }
      return ok(demoMigrationJournal.upload(ids).results, '上传完成')
    },
  },
  { url: '/api/v1/oss/upload/archive/v2/bah/:bah', method: 'post', response: uploadArchive },
  { url: '/api/v1/oss/upload/bah/:bah', method: 'post', response: uploadArchive },
])
