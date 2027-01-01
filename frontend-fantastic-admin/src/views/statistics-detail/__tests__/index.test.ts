import { flushPromises, mount } from '@vue/test-utils'
import { ElMessage } from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, KeepAlive, reactive, ref } from 'vue'

import AppError from '@/components/AppError/index.vue'
import { ARCHIVE_DEPARTMENT_THEME_LOCAL_KEY, ARCHIVE_DEPARTMENT_THEME_SETTING_KEY } from '@/utils/archive-department-theme'
import { downloadBlob } from '@/utils/file-download'
import ArchiveDetailContent from '../ArchiveDetailContent.vue'
import StatisticsDetailPage from '../index.vue'

const api = vi.hoisted(() => ({
  exportStatisticsCsv: vi.fn(),
  getStatisticsList: vi.fn(),
  getStatisticsSummary: vi.fn(),
}))

const { session } = vi.hoisted(() => ({ session: { current: undefined as unknown as { sessionEpoch: number, isSessionVerified: boolean, sharedSessionIsCurrent: () => boolean, allowed: boolean } } }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => session.current }))
vi.mock('@/utils/composables/useAuth', () => ({ default: () => ({ auth: () => session.current.allowed }) }))

const settingsApi = vi.hoisted(() => ({
  getSystemSettings: vi.fn(),
}))

vi.mock('@/api/modules/statistics', () => api)
vi.mock('@/api/modules/settings', () => settingsApi)
vi.mock('@/utils/file-download', () => ({ downloadBlob: vi.fn() }))
vi.mock('vue-router', () => ({
  useRouter: () => ({ push: vi.fn() }),
}))

const exportButton = '.archive-filters .business-actions button[title]'

const stubs = {
  'AppEmpty': true,
  'AppError': true,
  'AppLoading': true,
  'MrrDialog': true,
  'MrrSummaryDialog': { template: '<div><slot /></div>' },
  'FaIcon': true,
  // 只模拟筛选栏插槽，保留实际导出按钮及事件，避免额外的尺寸观察器干扰档案袋列数测试。
  'MrrFilterBar': {
    template: '<div><slot/><slot name="actions"/><div class="business-actions"><slot name="business"/></div></div>',
  },
  // 全局注册的指标卡在测试环境不会自动解析，用轻量 stub 暴露 label/value/note 供文本断言。
  'MrrMetricCard': {
    props: ['label', 'value', 'note', 'suffix'],
    template: '<div class="mrr-metric-card">{{ label }}|{{ value }}|{{ note }}|{{ suffix }}</div>',
  },
  'el-button': { template: '<button><slot/></button>' },
  'el-card': { template: '<section><slot name="header"/><slot/></section>' },
  'el-date-picker': true,
  'el-icon': { template: '<i><slot/></i>' },
  'el-input': true,
  'el-option': true,
  'el-pagination': {
    props: ['layout', 'pageSize'],
    template: '<div class="pagination-stub" :data-layout="layout" :data-page-size="pageSize" />',
  },
  'el-segmented': true,
  'el-select': { template: '<div><slot/></div>' },
  'el-table': true,
  'el-table-column': true,
  'el-tag': { template: '<span><slot/></span>' },
}

let containerWidth = 0
let resizeCallback: ResizeObserverCallback
let observe: ReturnType<typeof vi.fn>
let disconnect: ReturnType<typeof vi.fn>

function triggerResize(width: number) {
  containerWidth = width
  resizeCallback([], {} as ResizeObserver)
}

function createArchiveResponse(count: number, size: number) {
  return {
    data: {
      list: Array.from({ length: count }, (_, index) => ({
        bah: `BAH-${index + 1}`,
        cid: 'D',
        date: '2026-01-01',
        openerNo: 'dev',
        pages: 1,
        sjh: '',
        type: '普通',
      })),
      page: 1,
      size,
      total: 100,
      totalPages: Math.ceil(100 / size),
    },
  }
}

describe('statistics detail responsive pagination', () => {
  beforeEach(() => {
    session.current = reactive({ sessionEpoch: 1, isSessionVerified: true, sharedSessionIsCurrent: () => true, allowed: true })
    vi.mocked(downloadBlob).mockClear()
    localStorage.removeItem(ARCHIVE_DEPARTMENT_THEME_LOCAL_KEY)
    containerWidth = 1168
    observe = vi.fn()
    disconnect = vi.fn()

    vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockImplementation(() => containerWidth)
    vi.stubGlobal('ResizeObserver', class {
      constructor(callback: ResizeObserverCallback) {
        resizeCallback = callback
      }

      observe = observe
      disconnect = disconnect
      unobserve = vi.fn()
    })

    api.getStatisticsList.mockReset().mockImplementation(({ page, size }) => Promise.resolve({
      data: { list: [], total: 100, page, size, totalPages: Math.ceil(100 / size) },
    }))
    api.getStatisticsSummary.mockReset().mockResolvedValue({
      data: { byType: [], total: {} },
    })
    api.exportStatisticsCsv.mockReset()
    settingsApi.getSystemSettings.mockReset().mockResolvedValue({ data: {} })
  })

  afterEach(() => {
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it.each(['summary', 'list', 'export'])('统计读取被拒后清空关联结果并支持重新读取 %s', async (source) => {
    const denied = { response: { status: 403 } }
    const pending = Promise.withResolvers<unknown>()
    const valid = createArchiveResponse(2, 18)
    api.getStatisticsList.mockResolvedValue(valid)
    api.getStatisticsSummary.mockResolvedValue({ data: { byType: [], total: { totalPages: 17 }, uniqueBAHCount: 2 } })
    if (source === 'summary') {
      api.getStatisticsSummary.mockRejectedValueOnce(denied)
      api.getStatisticsList.mockReturnValueOnce(pending.promise)
    }
    if (source === 'list') { api.getStatisticsList.mockRejectedValueOnce(denied) }
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    try {
      const vm = wrapper.getComponent(ArchiveDetailContent).vm as unknown as {
        handleExportCsv: () => Promise<void>
        loadArchiveList: () => Promise<void>
      }
      await flushPromises()
      if (source === 'export') {
        api.exportStatisticsCsv.mockRejectedValueOnce(denied)
        await vm.handleExportCsv()
        expect(api.exportStatisticsCsv).toHaveBeenCalledOnce()
      }
      pending.resolve(valid)
      await flushPromises()
      expect(wrapper.findAll('.archive-folder-card')).toHaveLength(0)
      expect(wrapper.findAll('.mrr-metric-card').map(card => card.text())).toHaveLength(6)
      expect(wrapper.findAll('.mrr-metric-card').every(card => card.text().includes('|未知|'))).toBe(true)
      api.exportStatisticsCsv.mockClear()
      await vm.handleExportCsv()
      expect(api.exportStatisticsCsv).not.toHaveBeenCalled()
      expect(downloadBlob).not.toHaveBeenCalled()
      observe.mockClear()
      await vm.loadArchiveList()
      await flushPromises()
      expect(wrapper.findAll('.archive-folder-card')).toHaveLength(2)
      expect(observe).toHaveBeenCalled()
    }
    finally { wrapper.unmount() }
  })

  it('切换批次拒绝旧列表和迟到导出，撤权后清空编号与弹窗', async () => {
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    await flushPromises()
    const vm = wrapper.getComponent(ArchiveDetailContent).vm as unknown as {
      applyBatch: (items: { sjh: string }[]) => void
      batchOpen: boolean
      batch?: { sjh: string }[]
      handleExportCsv: () => Promise<void>
    }
    vm.applyBatch([{ sjh: '001' }])
    await flushPromises()
    let resolveCsv!: (value: Blob) => void
    api.exportStatisticsCsv.mockReturnValueOnce(new Promise((yes) => { resolveCsv = yes }))
    const pendingCsv = vm.handleExportCsv()
    expect(api.exportStatisticsCsv).toHaveBeenCalledWith({ batch: [{ sjh: '001' }] })
    let resolvePage!: (value: unknown) => void
    api.getStatisticsList.mockReturnValueOnce(new Promise((yes) => { resolvePage = yes }))
      .mockResolvedValueOnce(createArchiveResponse(2, 18))
    vm.applyBatch([{ sjh: '002' }])
    vm.applyBatch([{ sjh: '003' }])
    resolvePage(createArchiveResponse(4, 18))
    resolveCsv(new Blob(['synthetic']))
    await pendingCsv
    await flushPromises()
    expect(downloadBlob).not.toHaveBeenCalled()
    expect(wrapper.findAll('.archive-folder-card')).toHaveLength(2)
    vm.batchOpen = true
    session.current.allowed = false
    expect(vm.batchOpen).toBe(false)
    expect(vm.batch).toBeUndefined()
    session.current.allowed = true
    await flushPromises()
    expect(api.getStatisticsList.mock.calls.at(-1)?.[0]).not.toHaveProperty('batch')
    wrapper.unmount()
  })

  it.each(['shared', 'denied'])('明细批量导出遇到跨页切换或拒绝时阻止交付 %s', async (reason) => {
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    await flushPromises()
    const vm = wrapper.getComponent(ArchiveDetailContent).vm as unknown as {
      applyBatch: (items: { sjh: string }[]) => void
      batch?: { sjh: string }[]
      filters: { keyword: string }
      handleExportCsv: () => Promise<void>
    }
    vm.applyBatch([{ sjh: '001' }])
    await flushPromises()
    if (reason === 'shared') { api.exportStatisticsCsv.mockResolvedValueOnce(new Blob(['synthetic'])) }
    else { api.exportStatisticsCsv.mockRejectedValueOnce({ response: { status: 403 } }) }
    const pending = vm.handleExportCsv()
    expect(api.exportStatisticsCsv).toHaveBeenCalledWith({ batch: [{ sjh: '001' }] })
    if (reason === 'shared') { session.current.sharedSessionIsCurrent = () => false }
    else { vm.filters.keyword = 'draft' }
    await pending
    expect(downloadBlob).not.toHaveBeenCalled()
    if (reason === 'denied') {
      expect(vm.batch).toBeUndefined()
      expect(vm.filters.keyword).toBe('')
    }
    wrapper.unmount()
  })

  it('仅导出本次成功查询的筛选条件，拒绝草稿和迟到下载', async () => {
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    await flushPromises()
    const vm = wrapper.getComponent(ArchiveDetailContent).vm as unknown as {
      filters: { bah: string, sjh: string, dateRange: null }
      handleSearch: () => void
      handleExportCsv: () => Promise<void>
    }
    vm.filters.bah = ' 00A_% '
    vm.filters.sjh = ' 007 '
    await vm.handleExportCsv()
    expect(api.exportStatisticsCsv).not.toHaveBeenCalled()
    vm.filters.dateRange = null
    vm.handleSearch()
    await flushPromises()
    const expected = { bah: '00A_%', sjh: '007' }
    expect(api.getStatisticsList).toHaveBeenLastCalledWith(expect.objectContaining(expected), expect.any(AbortSignal))
    api.exportStatisticsCsv.mockResolvedValueOnce(new Blob(['fixture']))
    const pending = vm.handleExportCsv()
    expect(api.exportStatisticsCsv).toHaveBeenCalledWith(expected)
    vm.filters.bah = 'changed'
    await pending
    expect(downloadBlob).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('shows the export limit message when the CSV request is rejected', async () => {
    const limitMessage = '统计导出超过单次 100000 条上限，请缩小筛选范围'
    const showError = vi.spyOn(ElMessage, 'error').mockReturnValue({ close: vi.fn() })
    api.exportStatisticsCsv.mockRejectedValue(new Error(limitMessage))
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    await flushPromises()

    await wrapper.get(exportButton).trigger('click')
    await flushPromises()

    expect(showError).toHaveBeenCalledWith(`导出失败：${limitMessage}`)
    wrapper.unmount()
  })

  it('downloads the Blob returned by the CSV request without changing its bytes', async () => {
    const csv = new Blob(['bah,patientName\n0001,Sample'], { type: 'text/csv' })
    api.exportStatisticsCsv.mockResolvedValue(csv)
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    await flushPromises()

    await wrapper.get(exportButton).trigger('click')
    await flushPromises()

    expect(downloadBlob).toHaveBeenCalledOnce()
    expect(vi.mocked(downloadBlob).mock.calls[0]?.[0]).toBe(csv)
    expect(vi.mocked(downloadBlob).mock.calls[0]?.[1]).toMatch(/^statistics-\d+\.csv$/)
    wrapper.unmount()
  })

  it('keeps independent copy and image buttons without persistent card selection', async () => {
    api.getStatisticsList.mockResolvedValueOnce(createArchiveResponse(3, 18))
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    await flushPromises()

    const [firstCard, card] = wrapper.findAll('.archive-folder-card')
    expect(firstCard.find('button.folder-select').exists()).toBe(false)
    expect(card.attributes('role')).toBeUndefined()
    expect(card.attributes('tabindex')).toBeUndefined()
    expect(card.findAll('button.folder-copy').map(button => button.attributes('aria-label')))
      .toEqual([expect.stringContaining('复制病案号'), expect.stringContaining('复制上架号')])
    const action = card.get('button.folder-action')
    expect(action.attributes('aria-label')).toBe('查看影像')
    expect(action.text()).toBe('')
    await card.trigger('click')
    expect(wrapper.findAll('.archive-folder-card.is-selected')).toHaveLength(0)
    expect(wrapper.text()).not.toContain('已选中')
    expect(wrapper.text()).toContain('当前页登记页数')
    wrapper.unmount()
  })

  it('does not present missing or failed registration metrics as observed zero', async () => {
    api.getStatisticsList.mockRejectedValueOnce(new Error('synthetic list failure'))
    api.getStatisticsSummary.mockRejectedValueOnce(new Error('synthetic summary failure'))
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    await flushPromises()
    const cards = wrapper.findAll('.mrr-metric-card').map(card => card.text())
    expect(cards).toHaveLength(6)
    expect(cards.every(card => card.includes('|未知|'))).toBe(true)
    expect(wrapper.text()).not.toContain('病案数量（已归档）')
    wrapper.unmount()
  })

  it('preserves observed zero and distinguishes missing page values in registration rows', async () => {
    api.getStatisticsSummary.mockResolvedValue({ data: { byType: [], total: { totalPages: 0 }, uniqueBAHCount: 0 } })
    const response = createArchiveResponse(2, 18)
    const rows = response.data.list.map((item, i) => ({ ...item, pages: i === 0 ? 0 : null }))
    api.getStatisticsList.mockResolvedValueOnce({ data: { ...response.data, list: rows, total: 2 } })
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    await flushPromises()
    const cards = wrapper.findAll('.mrr-metric-card').map(card => card.text())
    expect(cards[0]).toContain('登记记录数（全库）|未知|')
    expect(cards[4]).toContain('本页登记记录数|2|')
    expect(cards[3]).toContain('登记记录数（当前筛选）|2|')
    expect(cards[2]).toContain('不同登记病案号数|0|')
    expect(cards[1]).toContain('登记页数合计（全库）|0|')
    expect(cards[5]).toContain('当前页登记页数|未知|')
    expect(wrapper.text()).toContain('未知 页')
    wrapper.unmount()
  })

  it('明细含无效行时提供重试，不把丢行后的结果当作完整一页', async () => {
    const good = createArchiveResponse(2, 18)
    api.getStatisticsList.mockResolvedValueOnce({ data: { ...good.data, list: [null, good.data.list[1]] } }).mockResolvedValueOnce(good)
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    try {
      await flushPromises()
      expect(wrapper.findAll('.archive-folder-card')).toHaveLength(0)
      expect(wrapper.find('.pagination-stub').exists()).toBe(false)
      const retry = wrapper.getComponent(AppError)
      expect(retry.props('message')).toContain('未取得有效登记列表')
      retry.vm.$emit('retry')
      await flushPromises()
      expect(wrapper.findAll('.archive-folder-card')).toHaveLength(2)
      expect(wrapper.find('.pagination-stub').exists()).toBe(true)
      expect(api.getStatisticsList).toHaveBeenCalledTimes(2)
    }
    finally { wrapper.unmount() }
  })

  it('shows zero for a successful empty registration page and unknown totals when absent', async () => {
    api.getStatisticsList.mockResolvedValueOnce({ data: { list: [], page: 1, size: 18, totalPages: 0 } })
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    await flushPromises()
    const cards = wrapper.findAll('.mrr-metric-card').map(card => card.text())
    expect(cards[3]).toContain('|未知|')
    expect(cards[5]).toContain('当前页登记页数|0|')
    expect(wrapper.find('.pagination-stub').exists()).toBe(false)
    wrapper.unmount()
  })

  it('uses a complete-row page size on the first request', async () => {
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    await flushPromises()

    expect(api.getStatisticsList).toHaveBeenCalledOnce()
    expect(api.getStatisticsList).toHaveBeenCalledWith(expect.objectContaining({ page: 1, size: 18 }), expect.any(AbortSignal))
    expect(observe).toHaveBeenCalledWith(wrapper.find('.archive-shelf').element)
    expect(wrapper.find('.pagination-stub').attributes('data-page-size')).toBe('18')
    expect(wrapper.find('.pagination-stub').attributes('data-layout')).not.toContain('sizes')

    wrapper.unmount()
    expect(disconnect).toHaveBeenCalledOnce()
  })

  it('reloads only when a resize changes the complete-row page size', async () => {
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    await flushPromises()

    expect(api.getStatisticsList).toHaveBeenLastCalledWith(expect.objectContaining({ page: 1, size: 18 }), expect.any(AbortSignal))

    triggerResize(1440)
    await flushPromises()

    expect(api.getStatisticsList).toHaveBeenCalledTimes(2)
    expect(api.getStatisticsList).toHaveBeenLastCalledWith(expect.objectContaining({ page: 1, size: 20 }), expect.any(AbortSignal))
    expect(api.getStatisticsSummary).toHaveBeenCalledOnce()

    triggerResize(1500)
    await flushPromises()

    expect(api.getStatisticsList).toHaveBeenCalledTimes(2)
    wrapper.unmount()
  })

  it('调整列数、刷新、翻页和失败重试沿用已提交条件，不把筛选草稿发给服务端', async () => {
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    try {
      await flushPromises()
      const vm = wrapper.getComponent(ArchiveDetailContent).vm as unknown as {
        filters: { keyword: string, bah: string }
        currentPage: number
        handleSearch: () => void
        handleArchivePageChange: () => void
        loadArchiveList: () => Promise<void>
        refreshActivePage: () => Promise<void>
        resetSearch: () => void
        canExport: boolean
      }
      vm.filters.keyword = ' applied '
      vm.handleSearch()
      await flushPromises()
      vm.filters.keyword = 'draft'
      vm.filters.bah = 'unsubmitted'
      triggerResize(1408)
      await flushPromises()
      const expected = { keyword: 'applied', page: 1, size: 20, sortBy: 'date', sortOrder: 'desc' }
      expect(api.getStatisticsList).toHaveBeenLastCalledWith(expected, expect.any(AbortSignal))
      expect(vm.canExport).toBe(false)
      await vm.refreshActivePage()
      expect(api.getStatisticsList).toHaveBeenLastCalledWith(expected, expect.any(AbortSignal))
      vm.currentPage = 2
      vm.handleArchivePageChange()
      await flushPromises()
      expect(api.getStatisticsList).toHaveBeenLastCalledWith({ ...expected, page: 2 }, expect.any(AbortSignal))
      api.getStatisticsList.mockRejectedValueOnce(new Error('synthetic'))
      vm.handleSearch()
      await flushPromises()
      vm.filters.keyword = 'newer'
      await vm.loadArchiveList()
      expect(api.getStatisticsList).toHaveBeenLastCalledWith({ ...expected, keyword: 'draft', bah: 'unsubmitted' }, expect.any(AbortSignal))
      expect(vm.filters.keyword).toBe('newer')
      expect(vm.canExport).toBe(false)
      vm.resetSearch()
      await flushPromises()
      expect(api.getStatisticsList).toHaveBeenLastCalledWith({ page: 1, size: 20, sortBy: 'date', sortOrder: 'desc' }, expect.any(AbortSignal))
      expect(vm.canExport).toBe(true)
    }
    finally { wrapper.unmount() }
  })

  it('概况失败与空回包可单独重试，保留明细，重试后区分观察到的零', async () => {
    api.getStatisticsList.mockResolvedValue(createArchiveResponse(2, 18))
    api.getStatisticsSummary.mockRejectedValueOnce(new Error('synthetic'))
      .mockResolvedValueOnce({ data: null })
      .mockResolvedValueOnce({ data: { byType: 'malformed', total: {} } })
      .mockResolvedValueOnce({ data: { byType: [], total: { totalPages: 17 }, uniqueBAHCount: 0 } })
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    try {
      await flushPromises()
      for (const count of [1, 2, 3]) {
        expect(api.getStatisticsSummary).toHaveBeenCalledTimes(count)
        const retry = wrapper.getComponent(AppError)
        expect(retry.props('retryText')).toBe('重试加载统计概况')
        expect(wrapper.findAll('.archive-folder-card')).toHaveLength(2)
        expect(wrapper.text()).toContain('不同登记病案号数|未知|')
        retry.vm.$emit('retry')
        await flushPromises()
      }
      expect(wrapper.findComponent(AppError).exists()).toBe(false)
      expect(wrapper.text()).toContain('不同登记病案号数|0|')
      expect(wrapper.text()).toContain('登记页数合计（全库）|17|')
      expect(api.getStatisticsList).toHaveBeenCalledOnce()
    }
    finally { wrapper.unmount() }
  })

  it('ignores an older resize response that finishes last', async () => {
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    await flushPromises()

    let resolveOlderRequest: ((value: unknown) => void) | undefined
    api.getStatisticsList
      .mockImplementationOnce(() => new Promise((resolve) => {
        resolveOlderRequest = resolve
      }))
      .mockResolvedValueOnce(createArchiveResponse(21, 21))

    triggerResize(1440)
    triggerResize(2200)
    await flushPromises()

    expect(wrapper.findAll('.archive-folder-card')).toHaveLength(21)

    resolveOlderRequest?.(createArchiveResponse(20, 20))
    await flushPromises()

    expect(wrapper.findAll('.archive-folder-card')).toHaveLength(21)
    wrapper.unmount()
  })

  it('does not start observing after the page unmounts during its first request', async () => {
    let resolveInitialRequest: ((value: unknown) => void) | undefined
    api.getStatisticsList.mockImplementationOnce(() => new Promise((resolve) => {
      resolveInitialRequest = resolve
    }))

    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    expect(api.getStatisticsList).toHaveBeenCalledOnce()

    wrapper.unmount()
    expect(api.getStatisticsList.mock.calls[0][1]?.aborted).toBe(true)
    expect(api.getStatisticsSummary.mock.calls[0][0]?.aborted).toBe(true)
    resolveInitialRequest?.(createArchiveResponse(18, 18))
    await flushPromises()

    expect(api.getStatisticsList).toHaveBeenCalledOnce()
    expect(observe).not.toHaveBeenCalled()
  })

  it.each(['session', 'permission'])('清除失效会话 %s 的档案并拒绝迟到列表', async (kind) => {
    api.getStatisticsList.mockResolvedValueOnce(createArchiveResponse(3, 18))
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    await flushPromises()
    expect(wrapper.findAll('.archive-folder-card')).toHaveLength(3)
    let resolve!: (value: unknown) => void
    api.getStatisticsList.mockReturnValueOnce(new Promise((yes) => { resolve = yes }))
    triggerResize(1440)
    if (kind === 'session') { session.current.sessionEpoch++ }
    else { session.current.allowed = false }
    resolve(createArchiveResponse(4, 20))
    await flushPromises()
    expect(wrapper.findAll('.archive-folder-card')).toHaveLength(0)
    wrapper.unmount()
  })

  it.each(['session', 'permission', 'unmount'])('拒绝失效归属 %s 的迟到导出', async (kind) => {
    let resolve!: (value: Blob) => void
    api.exportStatisticsCsv.mockReturnValueOnce(new Promise((yes) => { resolve = yes }))
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    await flushPromises()
    await wrapper.get(exportButton).trigger('click')
    expect(api.exportStatisticsCsv).toHaveBeenCalledOnce()
    if (kind === 'session') { session.current.sessionEpoch++ }
    else if (kind === 'permission') { session.current.allowed = false }
    else { wrapper.unmount() }
    resolve(new Blob(['synthetic']))
    await flushPromises()
    expect(downloadBlob).not.toHaveBeenCalled()
    if (kind !== 'unmount') { wrapper.unmount() }
  })

  it('keepAlive 停用时停止观察和迟到导出，激活后重新加载', async () => {
    const active = ref(true)
    const Other = defineComponent({ render: () => h('div', 'other') })
    const Host = defineComponent({ render: () => h(KeepAlive, null, { default: () => h(active.value ? StatisticsDetailPage : Other) }) })
    api.getStatisticsList.mockResolvedValueOnce(createArchiveResponse(3, 18))
    let resolve!: (value: Blob) => void
    api.exportStatisticsCsv.mockReturnValueOnce(new Promise((yes) => { resolve = yes }))
    const wrapper = mount(Host, { global: { stubs } })
    await flushPromises()
    expect(api.getStatisticsList).toHaveBeenCalledOnce()
    await wrapper.get(exportButton).trigger('click')
    active.value = false
    await flushPromises()
    expect(disconnect).toHaveBeenCalled()
    const count = api.getStatisticsList.mock.calls.length
    triggerResize(1440)
    resolve(new Blob(['synthetic']))
    await flushPromises()
    expect(api.getStatisticsList).toHaveBeenCalledTimes(count)
    expect(downloadBlob).not.toHaveBeenCalled()
    active.value = true
    await flushPromises()
    expect(api.getStatisticsList).toHaveBeenCalledTimes(count + 1)
    wrapper.unmount()
  })

  it('重复点击导出只产生一次请求', async () => {
    let resolve!: (value: Blob) => void
    api.exportStatisticsCsv.mockReturnValue(new Promise((yes) => { resolve = yes }))
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    await flushPromises()
    const button = wrapper.get(exportButton)
    await button.trigger('click')
    await button.trigger('click')
    expect(api.exportStatisticsCsv).toHaveBeenCalledOnce()
    resolve(new Blob(['synthetic']))
    await flushPromises()
    expect(downloadBlob).toHaveBeenCalledOnce()
    wrapper.unmount()
  })
  it('重新授权后加载新档案而不接受旧响应', async () => {
    api.getStatisticsList.mockResolvedValueOnce(createArchiveResponse(3, 18))
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    await flushPromises()
    let resolve!: (value: unknown) => void
    api.getStatisticsList.mockReturnValueOnce(new Promise((yes) => { resolve = yes })).mockResolvedValueOnce(createArchiveResponse(2, 20))
    triggerResize(1440)
    session.current.allowed = false
    session.current.allowed = true
    await flushPromises()
    expect(wrapper.findAll('.archive-folder-card')).toHaveLength(2)
    resolve(createArchiveResponse(4, 20))
    await flushPromises()
    expect(wrapper.findAll('.archive-folder-card')).toHaveLength(2)
    wrapper.unmount()
  })

  it('卸载后迟到的科室配置不得写入缓存', async () => {
    let resolve!: (value: unknown) => void
    settingsApi.getSystemSettings.mockReturnValueOnce(new Promise((yes) => { resolve = yes }))
    const wrapper = mount(StatisticsDetailPage, { global: { stubs } })
    await flushPromises()
    wrapper.unmount()
    resolve({ data: { [ARCHIVE_DEPARTMENT_THEME_SETTING_KEY]: '[]' } })
    await flushPromises()
    expect(localStorage.getItem(ARCHIVE_DEPARTMENT_THEME_LOCAL_KEY)).toBeNull()
  })
})
