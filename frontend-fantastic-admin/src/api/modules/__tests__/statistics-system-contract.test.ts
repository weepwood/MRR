import { beforeEach, describe, expect, it, vi } from 'vitest'
import { getOssProbeSettings, runOssProbe } from '../oss-capabilities'
import * as statistics from '../statistics'
import * as system from '../system'

const http = vi.hoisted(() => ({
  getRequest: vi.fn(),
  postRequest: vi.fn(),
  post: vi.fn(),
  get: vi.fn(),
}))
vi.mock('../../index', () => ({ ...http, default: { get: http.get, post: http.post } }))

vi.mock('@/store/modules/user', () => ({ useUserStore: () => ({ token: 'synthetic-session', sessionEpoch: 1 }) }))
const origin = { authOriginToken: 'synthetic-session', authOriginEpoch: 1, authSessionToken: 'synthetic-session' }

beforeEach(() => vi.resetAllMocks())

describe('统计和运维 API 请求契约', () => {
  it('保留统计筛选、分页、排序和请求取消信号', () => {
    const params = { page: 2, size: 20, type: 'synthetic', sortBy: 'date', sortOrder: 'desc' }
    const signal = new AbortController().signal
    const dateFilter = { startDate: '2026-01-01', endDate: '2026-01-31', type: 'synthetic' }
    statistics.getStatisticsList(params, signal)
    statistics.getStatisticsSummary(signal)
    statistics.getStatisticsDateSummary(signal)
    statistics.getDashboardData()
    statistics.getStatisticsByBah('000123')
    statistics.getStatisticsByDate('2026-01-01')
    statistics.getBAHStatistics()
    statistics.getBAHStatistics({ page: 2, size: 20 }, signal)
    statistics.getTypeStatistics(signal)
    statistics.getDateSummaryByCondition(dateFilter)
    statistics.getDepartments()
    expect(http.getRequest.mock.calls).toEqual([
      ['/api/v1/statistics', { ...origin, params, signal }],
      ['/api/v1/statistics/summary', { signal }],
      ['/api/v1/statistics/date-summary', { signal }],
      ['/api/v1/statistics/dashboard'],
      ['/api/v1/statistics/bah/000123'],
      ['/api/v1/statistics/date/2026-01-01'],
      ['/api/v1/statistics/bah-summary'],
      ['/api/v1/statistics/bah-summary', { params: { page: 2, size: 20 }, signal }],
      ['/api/v1/statistics/type-summary', { signal }],
      ['/api/v1/statistics/date-summary/condition', { params: dateFilter }],
      ['/api/v1/statistics/departments'],
    ])
  })

  it('cSV 导出使用二进制响应并保持过滤条件', async () => {
    const params = { bah: '000123', sjh: '000456', startDate: '2026-01-01' }
    const blob = new Blob(['synthetic'], { type: 'text/csv' })
    http.get.mockResolvedValue(blob)
    expect(await statistics.exportStatisticsCsv(params)).toBe(blob)
    expect(http.get).toHaveBeenCalledExactlyOnceWith('/api/v1/statistics/export/csv', { ...origin, params, responseType: 'blob' })
    expect(http.getRequest).not.toHaveBeenCalled()
  })

  it('批量统计和导出在发起时绑定会话，保持请求体与禁止重试选项', () => {
    const batch = [{ bah: '01', sjh: '02' }]
    const params = { batch, page: 1, size: 20 }
    const signal = new AbortController().signal
    statistics.getStatisticsList(params, signal)
    statistics.exportStatisticsCsv({ batch })
    expect(http.postRequest).toHaveBeenCalledExactlyOnceWith('/api/v1/statistics/batch-query', params, { ...origin, signal, retry: false })
    expect(http.post).toHaveBeenCalledExactlyOnceWith('/api/v1/statistics/batch-query/export/csv', { batch }, { ...origin, responseType: 'blob', retry: false })
  })

  it('健康检查可取消，其他诊断端点保持独立', () => {
    const signal = new AbortController().signal
    system.getSystemHealth(signal)
    system.getSystemOverview()
    system.getSystemRuntime()
    system.getSystemMemory()
    system.getSystemInfo()
    system.getSystemProperties()
    expect(http.getRequest.mock.calls).toEqual([
      ['/api/v1/system/health', { signal }],
      ['/api/v1/system/overview'],
      ['/api/v1/system/runtime'],
      ['/api/v1/system/memory'],
      ['/api/v1/system/info'],
      ['/api/v1/system/properties'],
    ])
  })

  it('oSS 探测只在写模式确认写入，禁止自动重试', () => {
    const path = '/api/v1/system/oss-capabilities'
    getOssProbeSettings()
    runOssProbe('read')
    runOssProbe('write')
    expect(http.getRequest).toHaveBeenCalledExactlyOnceWith(path, { skipGlobalError: true, retry: false, timeout: 5000 })
    expect(http.postRequest.mock.calls).toEqual([
      [path, { mode: 'read', confirmed: false }, { skipGlobalError: true, retry: false, timeout: 120000 }],
      [path, { mode: 'write', confirmed: true }, { skipGlobalError: true, retry: false, timeout: 120000 }],
    ])
  })
})
