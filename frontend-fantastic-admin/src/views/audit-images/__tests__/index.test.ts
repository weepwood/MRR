import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import AuditImagesPage from '../index.vue'

const api = vi.hoisted(() => ({
  getImageAuditAnalytics: vi.fn(),
  getLogById: vi.fn(),
  searchImageAuditLogs: vi.fn(),
  exportImageAuditLogs: vi.fn(),
}))

const session = vi.hoisted(() => ({ store: null as null | { token: string, isSessionVerified: boolean, profile: { roleCode: string }, permissions: string[] } }))
vi.mock('@/api/modules/logs', () => api)
vi.mock('@/store/modules/user', async () => {
  const { reactive } = await import('vue')
  session.store = reactive({ token: 'demo-token', isSessionVerified: true, profile: { roleCode: 'OPERATOR' }, permissions: ['log:read'] })
  return { useUserStore: () => session.store }
})
vi.mock('@/api/modules/user', () => ({ default: { getUsers: vi.fn().mockResolvedValue({ data: { list: [], total: 0 } }) } }))

const stubs = {
  'AuditAnalytics': { props: ['analytics', 'loading'], template: '<div class="audit-analytics" :data-count="analytics.totalAccesses" :data-loading="loading" />' },
  'AppEmpty': true,
  'AppError': { props: ['message'], template: '<p class="list-error">{{ message }}</p>' },
  'AppLoading': true,
  'MrrUserSearchSelect': { props: ['modelValue', 'id', 'placeholder'], emits: ['update:modelValue'], template: '<input class="user-search-stub" />' },
  'el-alert': { template: '<div><slot name="title"/><slot/></div>' },
  'el-button': { template: '<button><slot/></button>' },
  'el-card': { template: '<section><slot name="header"/><slot/></section>' },
  'el-date-picker': true,
  'el-descriptions': true,
  'el-descriptions-item': true,
  'MrrDialog': true,
  'el-form': { template: '<form><slot/></form>' },
  'el-form-item': { template: '<div><slot/></div>' },
  'el-icon': { template: '<i><slot/></i>' },
  'el-input': true,
  'el-option': { props: ['label'], template: '<span class="audit-option">{{ label }}</span>' },
  'el-pagination': true,
  'el-select': { template: '<div><slot/></div>' },
  'el-table': { props: ['data'], template: '<div class="audit-rows">{{ (data || []).map(row => row.id).join(",") }}</div>' },
  'el-table-column': true,
  'el-tag': { template: '<span><slot/></span>' },
}

describe('audit images page', () => {
  beforeEach(() => {
    Object.assign(session.store!, { token: 'demo-token', isSessionVerified: true, permissions: ['log:read'] })
    api.searchImageAuditLogs.mockReset().mockResolvedValue({
      data: { list: [], total: 0, page: 1, size: 20 },
    })
    api.getImageAuditAnalytics.mockReset().mockResolvedValue({
      data: {
        totalAccesses: 0,
        uniqueUsers: 0,
        uniqueTargets: 0,
        abnormalAccesses: 0,
        averageDurationMs: 0,
        trend: [],
        actionDistribution: [],
        topUsers: [],
      },
    })
  })

  it('loads list and analytics together on entry and refresh', async () => {
    const wrapper = mount(AuditImagesPage, { global: { stubs } })
    await flushPromises()

    expect(api.searchImageAuditLogs).toHaveBeenCalledWith({ page: 1, size: 20 }, 'demo-token', expect.any(AbortSignal))
    expect(api.getImageAuditAnalytics).toHaveBeenCalledWith({}, 'demo-token', expect.any(AbortSignal))

    const refreshButton = wrapper.findAll('button').find(button => button.text() === '刷新')
    expect(refreshButton).toBeDefined()
    await refreshButton!.trigger('click')
    await flushPromises()

    expect(api.searchImageAuditLogs).toHaveBeenCalledTimes(2)
    expect(api.getImageAuditAnalytics).toHaveBeenCalledTimes(2)
  })

  it('only offers image access and type change actions', async () => {
    const wrapper = mount(AuditImagesPage, { global: { stubs } })
    await flushPromises()

    const labels = wrapper.findAll('.audit-option').map(item => item.text())
    expect(labels).toEqual(expect.arrayContaining([
      '查询病案图片列表',
      '查看病案图片',
      '变更影像类型请求',
      '查看 OSS 病案图片',
      '下载病案压缩包',
    ]))
    expect(labels).not.toEqual(expect.arrayContaining(['禁用用户', '更新角色权限配置']))
  })

  it('旧列表和统计晚返回不覆盖刷新后的结果', async () => {
    let resolveList!: (value: unknown) => void
    let resolveStats!: (value: unknown) => void
    api.searchImageAuditLogs.mockReturnValueOnce(new Promise((resolve) => { resolveList = resolve }))
    api.getImageAuditAnalytics.mockReturnValueOnce(new Promise((resolve) => { resolveStats = resolve }))
    const wrapper = mount(AuditImagesPage, { global: { stubs } })
    api.searchImageAuditLogs.mockResolvedValue({ data: { list: [{ id: 2 }], total: 1 } })
    api.getImageAuditAnalytics.mockResolvedValue({ data: { totalAccesses: 2 } })
    await wrapper.findAll('button').find(button => button.text() === '刷新')!.trigger('click')
    await flushPromises()
    expect(api.searchImageAuditLogs.mock.calls[0][2]?.aborted).toBe(true)
    expect(api.getImageAuditAnalytics.mock.calls[0][2]?.aborted).toBe(true)
    resolveList({ data: { list: [{ id: 1 }], total: 1 } })
    resolveStats({ data: { totalAccesses: 1 } })
    await flushPromises()
    expect(wrapper.find('.audit-rows').text()).toBe('2')
    expect(wrapper.find('.audit-analytics').attributes('data-count')).toBe('2')
    wrapper.unmount()
  })

  it('旧统计finally不能提前结束刷新统计的加载状态', async () => {
    let resolveStats!: (value: unknown) => void
    api.getImageAuditAnalytics.mockReturnValueOnce(new Promise((resolve) => { resolveStats = resolve }))
    const wrapper = mount(AuditImagesPage, { global: { stubs } })
    api.getImageAuditAnalytics.mockReturnValue(new Promise(() => {}))
    await wrapper.findAll('button').find(button => button.text() === '刷新')!.trigger('click')
    resolveStats({ data: { totalAccesses: 1 } })
    await flushPromises()
    expect(wrapper.find('.audit-analytics').attributes('data-loading')).toBe('true')
    wrapper.unmount()
  })

  it('当前列表异步失败仍显示可重试错误', async () => {
    api.searchImageAuditLogs.mockRejectedValueOnce(new Error('synthetic current failure'))
    const wrapper = mount(AuditImagesPage, { global: { stubs } })
    await flushPromises()
    expect(wrapper.find('.list-error').text()).toContain('synthetic current failure')
    wrapper.unmount()
  })

  it('旧统计失败不清空新统计或回填旧错误', async () => {
    let rejectOld!: (error: unknown) => void
    api.getImageAuditAnalytics.mockReturnValueOnce(new Promise((_, reject) => { rejectOld = reject }))
    const wrapper = mount(AuditImagesPage, { global: { stubs } })
    api.getImageAuditAnalytics.mockResolvedValue({ data: { totalAccesses: 2 } })
    await wrapper.findAll('button').find(button => button.text() === '刷新')!.trigger('click')
    await flushPromises()
    rejectOld(new Error('synthetic obsolete analytics'))
    await flushPromises()
    expect(wrapper.find('.audit-analytics').attributes('data-count')).toBe('2')
    expect(wrapper.find('[title="分析数据加载失败：synthetic obsolete analytics"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('卸载后统计不回填，也不能重新启动列表和统计查询', async () => {
    let resolveStats!: (value: unknown) => void
    api.getImageAuditAnalytics.mockReturnValueOnce(new Promise((resolve) => { resolveStats = resolve }))
    const wrapper = mount(AuditImagesPage, { global: { stubs } })
    const state = wrapper.vm as unknown as { analytics: { totalAccesses: number }, analyticsLoading: boolean, loadData: () => Promise<void> }
    wrapper.unmount()
    resolveStats({ data: { totalAccesses: 99 } })
    await flushPromises()
    await state.loadData()
    expect(state.analytics.totalAccesses).toBe(0)
    expect(state.analyticsLoading).toBe(false)
    expect(api.searchImageAuditLogs).toHaveBeenCalledTimes(1)
    expect(api.getImageAuditAnalytics).toHaveBeenCalledTimes(1)
  })
})

it('撤销审计权限后迟到统计、详情和导出均不能恢复', async () => {
  Object.assign(session.store!, { token: 'demo-token', isSessionVerified: true, permissions: ['log:read'] })
  api.searchImageAuditLogs.mockResolvedValue({ data: { list: [{ id: 1 }], total: 1 } })
  api.getImageAuditAnalytics.mockResolvedValue({ data: { totalAccesses: 1 } })
  const wrapper = mount(AuditImagesPage, { global: { stubs } })
  await flushPromises()
  const state = (wrapper.vm as any).$.setupState
  let finishStats!: (value: unknown) => void
  let finishDetail!: (value: unknown) => void
  let finishExport!: (value: unknown) => void
  api.getImageAuditAnalytics.mockReturnValueOnce(new Promise((resolve) => { finishStats = resolve }))
  api.getLogById.mockReturnValueOnce(new Promise((resolve) => { finishDetail = resolve }))
  api.exportImageAuditLogs.mockReturnValueOnce(new Promise((resolve) => { finishExport = resolve }))
  const stats = state.loadAnalytics()
  const detail = state.openDetail({ id: 1, requestId: 'synthetic' })
  const download = state.exportAudit('all')
  const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
  try {
    session.store!.permissions = []
    expect(state.list).toEqual([])
    expect(state.analytics.totalAccesses).toBe(0)
    expect(state.detailVisible).toBe(false)
    expect(state.exportLoading).toBe(false)
    finishStats({ data: { totalAccesses: 8 } })
    finishDetail({ data: { id: 1, requestId: 'synthetic' } })
    finishExport({ data: new Blob(['synthetic']), headers: {} })
    await Promise.all([stats, detail, download])
    expect(state.analytics.totalAccesses).toBe(0)
    expect(state.currentLog).toBeNull()
    expect(click).not.toHaveBeenCalled()
  }
  finally { click.mockRestore(); wrapper.unmount() }
})

it('不会把脱敏标记当成病案号或上架号，保留可识别的历史组合', async () => {
  Object.assign(session.store!, { token: 'demo-token', isSessionVerified: true, permissions: ['log:read'] })
  const wrapper = mount(AuditImagesPage, { global: { stubs } })
  await flushPromises()
  const state = (wrapper.vm as any).$.setupState
  for (const auditTarget of ['hmac:v1:12345678', '[REDACTED]:hmac:v1:12345678', '[REDACTED]']) {
    expect(state.auditIdentifiers({ auditTarget, queryString: 'bah=secret', requestBody: '{"idCard":"secret"}' })).toEqual({ bah: '-', sjh: '-', idCard: '-' })
  }
  expect(state.auditIdentifiers({ queryString: 'bah=secret', requestBody: '{"idCard":"secret"}' })).toEqual({ bah: '-', sjh: '-', idCard: '-' })
  expect(state.auditIdentifiers({ auditTarget: '123:456' })).toMatchObject({ bah: '123', sjh: '456' })
  expect(state.auditIdentifiers({ auditTarget: 'sjh:789' })).toMatchObject({ bah: '-', sjh: '789' })
  wrapper.unmount()
})

it.each(['applied', 'request-id:a123456789abcdef'])('翻页与导出沿用已查询的条件，重置后清除快照 %s', async (keyword) => {
  Object.assign(session.store!, { token: 'demo-token', isSessionVerified: true, permissions: ['log:read'] })
  api.searchImageAuditLogs.mockResolvedValue({ data: { list: [], total: 0 } })
  api.getImageAuditAnalytics.mockResolvedValue({ data: { totalAccesses: 0 } })
  const wrapper = mount(AuditImagesPage, { global: { stubs } })
  await flushPromises()
  const state = (wrapper.vm as any).$.setupState
  state.query.keyword = keyword
  await state.handleSearch()
  state.query.keyword = 'draft'
  await state.handlePageChange(2)
  expect(api.searchImageAuditLogs).toHaveBeenLastCalledWith({ keyword, page: 2, size: 20 }, 'demo-token', expect.any(AbortSignal))
  api.exportImageAuditLogs.mockRejectedValueOnce(new Error('synthetic'))
  await state.exportAudit('target', 'hmac:v1:12345678abcd')
  expect(api.exportImageAuditLogs).toHaveBeenLastCalledWith({ keyword, scope: 'target', value: 'hmac:v1:12345678abcd' }, 'demo-token', expect.any(AbortSignal))
  await state.resetFilters()
  expect(api.searchImageAuditLogs).toHaveBeenLastCalledWith({ page: 1, size: 20 }, 'demo-token', expect.any(AbortSignal))
  expect(api.getImageAuditAnalytics).toHaveBeenLastCalledWith({}, 'demo-token', expect.any(AbortSignal))
  wrapper.unmount()
})

it('重新查询后丢弃旧导出，拒绝按空值或纯遮盖标记导出', async () => {
  Object.assign(session.store!, { token: 'demo-token', isSessionVerified: true, permissions: ['log:read'] })
  api.searchImageAuditLogs.mockResolvedValue({ data: { list: [{ id: 1 }], total: 1 } })
  api.getImageAuditAnalytics.mockResolvedValue({ data: { totalAccesses: 1 } })
  const wrapper = mount(AuditImagesPage, { global: { stubs } })
  await flushPromises()
  const state = (wrapper.vm as any).$.setupState
  vi.stubGlobal('URL', class extends URL {
    static createObjectURL = vi.fn(() => 'blob:fixture')
    static revokeObjectURL = vi.fn()
  })
  const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
  try {
    api.exportImageAuditLogs.mockClear()
    api.exportImageAuditLogs.mockResolvedValue({ data: new Blob(['fixture']), headers: {} })
    const pending = state.exportAudit('all')
    state.query.keyword = 'changed'
    await Promise.all([pending, state.handleSearch()])
    expect(api.exportImageAuditLogs.mock.calls[0][2]?.aborted).toBe(true)
    expect(click).not.toHaveBeenCalled()
    expect(state.exportLoading).toBe(false)
    await state.exportAudit('user', '  ')
    await state.exportAudit('target', '[REDACTED]')
    expect(api.exportImageAuditLogs).toHaveBeenCalledOnce()
    api.exportImageAuditLogs.mockResolvedValueOnce({ data: new Blob(['<html>error</html>'], { type: 'text/html' }) })
    await state.exportAudit('all')
    expect(click).not.toHaveBeenCalled()
    await state.exportAudit('user', 'fixture_1')
    expect(click).toHaveBeenCalledOnce()
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:fixture')
  }
  finally { vi.unstubAllGlobals(); click.mockRestore(); wrapper.unmount() }
})

it.each(['detail', 'export'])('%s 被服务端拒绝时撤下列表和统计并忽略迟到统计', async (source) => {
  Object.assign(session.store!, { token: 'demo-token', isSessionVerified: true, permissions: ['log:read'] })
  const row = { id: 1, requestId: 'synthetic' }
  api.searchImageAuditLogs.mockResolvedValue({ data: { list: [row], total: 1 } })
  api.getImageAuditAnalytics.mockResolvedValue({ data: { totalAccesses: 1 } })
  const wrapper = mount(AuditImagesPage, { global: { stubs } })
  await flushPromises()
  const state = (wrapper.vm as any).$.setupState
  expect(state.list).toHaveLength(1)
  let finish!: (value: unknown) => void
  api.getImageAuditAnalytics.mockReturnValueOnce(new Promise((resolve) => { finish = resolve }))
  const pending = state.loadAnalytics()
  if (source === 'detail') {
    api.getLogById.mockRejectedValueOnce({ response: { status: 403 } })
    await state.openDetail(row)
  }
  else {
    api.exportImageAuditLogs.mockRejectedValueOnce({ code: 401 })
    await state.exportAudit('all')
  }
  finish({ data: { totalAccesses: 8 } })
  await pending
  expect(state.list).toEqual([])
  expect(state.analytics.totalAccesses).toBe(0)
  expect(state.detailVisible).toBe(false)
  expect(state.exportLoading).toBe(false)
  wrapper.unmount()
})
