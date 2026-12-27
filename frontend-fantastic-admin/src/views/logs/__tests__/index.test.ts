import type { ComponentPublicInstance } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import LogsPage from '../index.vue'

const pushMock = vi.hoisted(() => vi.fn())
const replaceMock = vi.hoisted(() => vi.fn())
const access = vi.hoisted(() => ({ isSessionVerified: true, token: 'demo-token', profile: { roleCode: 'OPERATOR' }, permissions: ['log:read', 'system:error:read'] }))
const routeState = vi.hoisted(() => ({ route: null as { path: string, query: Record<string, unknown> } | null }))
const api = vi.hoisted(() => ({
  searchSystemLogs: vi.fn(),
  getOperationWatch: vi.fn(),
  getLogById: vi.fn(),
}))
vi.mock('@/api/modules/logs', () => api)
vi.mock('vue-router', async () => {
  const { reactive } = await import('vue')
  const route = reactive({ path: '/logs', query: {} as Record<string, unknown> })
  routeState.route = route
  return { useRoute: () => route, useRouter: () => ({ push: pushMock, replace: replaceMock }) }
})
vi.mock('@/store/modules/user', async () => {
  const { reactive } = await import('vue')
  const store = reactive(access)
  return { useUserStore: () => store }
})
vi.mock('@vueuse/core', async importOriginal => ({
  ...await importOriginal<typeof import('@vueuse/core')>(),
  useMediaQuery: () => ({ value: false }),
}))
vi.mock('element-plus', () => ({ ElMessage: { success: vi.fn(), error: vi.fn() } }))
vi.mock('@/api/modules/user', () => ({ default: { getUsers: vi.fn().mockResolvedValue({ data: { list: [], total: 0 } }) } }))

const rowFixture = {
  id: 1,
  requestId: 'req-synthetic-001',
  username: 'op_user',
  clientIp: '127.0.0.1',
  method: 'POST',
  requestUri: '/api/v1/archive-box-records',
  responseStatus: 200,
  executeTime: 35,
  accessTime: '2026-11-19 10:00:00',
  referer: '',
  queryString: '',
  requestBody: '',
  auditAction: '',
  auditTarget: '',
  auditDescription: '',
  errorMessage: '',
  userAgent: 'vitest',
}

const failedRowFixture = {
  ...rowFixture,
  id: 2,
  requestId: 'req-500-001',
  responseStatus: 500,
  errorMessage: 'java.lang.IllegalStateException: boom',
}

const stubs = {
  'AppEmpty': { props: ['description'], template: '<p class="empty">{{ description }}</p>' },
  'AppError': { props: ['message'], template: '<div class="query-error">{{ message }}</div>' },
  'AppLoading': { props: ['type'], template: '<div class="loading" />' },
  'MrrPageShell': { template: '<div><slot /></div>' },
  'MrrPageHeader': { template: '<div class="page-header"><slot name="meta" /><slot name="actions" /></div>' },
  'MrrDataTablePanel': { template: '<section class="panel"><slot name="filters" /><slot /><slot name="pagination" /></section>' },
  'MrrFilterBar': { template: '<div class="filter-bar"><slot /><slot name="actions" /></div>' },
  'MrrFilterActionButton': { props: ['action'], template: '<button :data-action="action" @click="$emit(\'click\')"><slot /></button>' },
  'MrrTableActions': { props: ['actions'], template: '<div class="table-actions" />' },
  'MrrUserSearchSelect': {
    props: ['modelValue', 'id', 'placeholder'],
    emits: ['update:modelValue'],
    template: '<input class="user-search-stub" :value="modelValue" />',
  },
  'el-button': { props: ['link', 'loading'], template: '<button class="el-button-stub" @click="$emit(\'click\')"><slot /></button>' },
  'el-form': { template: '<form><slot /></form>' },
  'el-form-item': { props: ['label'], template: '<div><slot /></div>' },
  'el-input': { props: ['modelValue'], emits: ['update:modelValue'], template: '<input :value="modelValue" />' },
  'el-select': { props: ['modelValue'], template: '<div><slot /></div>' },
  'el-option': { props: ['label'], template: '<span>{{ label }}</span>' },
  'el-date-picker': true,
  'el-tag': { props: ['type'], template: '<span class="tag"><slot /></span>' },
  'el-icon': { template: '<i><slot /></i>' },
  'el-table': { props: ['data'], template: '<div class="rows">{{ (data || []).map(row => row.requestId).join(",") }}<slot /></div>' },
  'el-table-column': true,
  'el-pagination': true,
  'MrrDialog': { props: ['modelValue'], template: '<div v-if="modelValue" class="dialog"><slot /></div>' },
  'el-descriptions': { template: '<div class="descriptions"><slot /></div>' },
  'el-descriptions-item': { props: ['label'], template: '<div class="desc-item" :data-label="label"><slot /></div>' },
  'el-alert': { props: ['title'], template: '<div class="alert">{{ title }}</div>' },
}

const wrappers: ReturnType<typeof mount>[] = []
function openPage() {
  const wrapper = mount(LogsPage, { global: { stubs } })
  wrappers.push(wrapper)
  return wrapper
}
/** script setup 的绑定不暴露在实例上，但 $ 内部持有 setupState；用于直调行内交互逻辑。 */
function setupState(wrapper: ReturnType<typeof mount>): Record<string, unknown> {
  return (wrapper.vm as unknown as ComponentPublicInstance & { $: { setupState: Record<string, unknown> } }).$.setupState
}

beforeEach(() => {
  vi.resetAllMocks()
  routeState.route!.path = '/logs'
  routeState.route!.query = {}
  access.permissions = ['log:read', 'system:error:read']
  replaceMock.mockImplementation(({ query }) => {
    routeState.route!.query = query
    return Promise.resolve()
  })
  api.searchSystemLogs.mockResolvedValue({ data: { list: [rowFixture], total: 1 } })
  api.getOperationWatch.mockResolvedValue({ data: { count: 0, startTime: '2026-12-01 10:00:00', endTime: '2026-12-01 10:09:59', hasMore: false } })
  api.getLogById.mockResolvedValue({ data: failedRowFixture })
})

afterEach(() => {
  vi.useRealTimers()
  while (wrappers.length) { wrappers.pop()?.unmount() }
})

describe('日志管理', () => {
  it('详情拒绝撤下整页快照且晚到的列表不能恢复旧数据', async () => {
    const wrapper = openPage()
    await flushPromises()
    const state = setupState(wrapper)
    expect(state.list).toHaveLength(1)
    let finish!: () => void
    api.searchSystemLogs.mockReturnValueOnce(new Promise((done) => {
      finish = () => done({ data: { list: [rowFixture], total: 1 } })
    }))
    const pending = (state.loadData as () => Promise<void>)()
    api.getLogById.mockRejectedValueOnce({ response: { status: 403 } })
    await (state.openDetail as (row: typeof rowFixture) => Promise<void>)(rowFixture)
    finish()
    await pending
    expect(state.detailVisible).toBe(false)
    expect(state.detailTarget).toBeNull()
    expect(state.list).toEqual([])
    expect(state.total).toBe(0)
    expect(state.error).toContain('权限')
  })

  it('服务端403静默刷新清除上次成功结果，普通网络失败保持结果', async () => {
    const wrapper = openPage()
    await flushPromises()
    const state = setupState(wrapper)
    expect((state.list as unknown[]).length).toBeGreaterThan(0)
    api.searchSystemLogs.mockRejectedValueOnce(new Error('temporary network failure'))
    await (state.loadData as (options: { silent: boolean }) => Promise<void>)({ silent: true })
    expect((state.list as unknown[]).length).toBeGreaterThan(0)
    api.searchSystemLogs.mockRejectedValueOnce(Object.assign(new Error('synthetic denied'), { response: { status: 403 } }))
    await (state.loadData as (options: { silent: boolean }) => Promise<void>)({ silent: true })
    expect(state.list).toEqual([])
    expect(state.total).toBe(0)
    expect(state.error).toBe('synthetic denied')
    expect(wrapper.text()).not.toContain('上次成功的数据')
  })

  it('缓存页面打开追踪链接时清除旧筛选，重置可清除链接中的编号', async () => {
    const wrapper = openPage()
    await flushPromises()
    const state = setupState(wrapper)
    Object.assign(state.query as object, {
      username: 'synthetic-operator',
      method: 'POST',
      responseStatus: '200',
      timeRange: ['2026-11-19 09:00:00', '2026-11-19 10:00:00'],
    })
    await (state.handlePageChange as (page: number) => Promise<void>)(2)
    routeState.route!.path = '/runtime-errors'
    routeState.route!.query = { requestId: 'req-500-001' }
    await flushPromises()
    expect(api.searchSystemLogs).toHaveBeenCalledTimes(2)

    routeState.route!.path = '/logs'
    await flushPromises()
    expect(api.searchSystemLogs).toHaveBeenLastCalledWith({ page: 1, size: 20, keyword: 'req-500-001' }, 'demo-token', expect.objectContaining({ signal: expect.any(AbortSignal), silent: false }))

    await wrapper.get('[data-action="reset"]').trigger('click')
    await flushPromises()
    expect(routeState.route!.query.requestId).toBeUndefined()
    expect(api.searchSystemLogs).toHaveBeenLastCalledWith({ page: 1, size: 20 }, 'demo-token', expect.objectContaining({ signal: expect.any(AbortSignal), silent: false }))
  })

  it('服务端请求号追踪走精确条件，避免误中其他日志正文', async () => {
    routeState.route!.query = { requestId: 'a123456789abcdef' }
    openPage()
    await flushPromises()
    expect(api.searchSystemLogs).toHaveBeenCalledWith(expect.objectContaining({ keyword: 'request-id:a123456789abcdef' }), 'demo-token', expect.anything())
  })

  it('首次打开追踪链接后重置可恢复全部日志', async () => {
    routeState.route!.query = { requestId: 'req-500-001' }
    const wrapper = openPage()
    await flushPromises()
    expect(api.searchSystemLogs).toHaveBeenCalledExactlyOnceWith({ page: 1, size: 20, keyword: 'req-500-001' }, 'demo-token', expect.objectContaining({ signal: expect.any(AbortSignal), silent: false }))
    await wrapper.get('[data-action="reset"]').trigger('click')
    await flushPromises()
    expect(api.searchSystemLogs).toHaveBeenLastCalledWith({ page: 1, size: 20 }, 'demo-token', expect.objectContaining({ signal: expect.any(AbortSignal), silent: false }))
  })

  it('列表正常渲染且头部不重复显示刷新入口和说明', async () => {
    const wrapper = openPage()
    await flushPromises()
    expect(wrapper.text()).toContain('req-synthetic-001')
    expect(wrapper.get('.page-header').text()).not.toContain('刷新')
  })

  it('复制 Request ID 写入剪贴板并提示成功', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    Object.assign(navigator, { clipboard: { writeText } })
    const wrapper = openPage()
    await flushPromises()
    const copyText = setupState(wrapper).copyText as (text: string, message: string) => Promise<void>
    await copyText('req-synthetic-001', 'Request ID 已复制')
    expect(writeText).toHaveBeenCalledWith('req-synthetic-001')
  })

  it('30 秒静默自动刷新不置 loading，成功后更新列表', async () => {
    vi.useFakeTimers({ shouldClearNativeTimers: true })
    const wrapper = openPage()
    await vi.advanceTimersByTimeAsync(0)
    expect(api.searchSystemLogs).toHaveBeenCalledTimes(1)

    api.searchSystemLogs.mockResolvedValueOnce({ data: { list: [{ ...rowFixture, requestId: 'req-updated' }], total: 1 } })
    await vi.advanceTimersByTimeAsync(30_000)
    expect(api.searchSystemLogs).toHaveBeenCalledTimes(2)
    expect(wrapper.find('.loading').exists()).toBe(false)
    expect(wrapper.get('.rows').text()).toBe('req-updated')
    expect(wrapper.get('.page-header').text()).not.toContain('上次')
  })

  it('自动刷新不提交未确认的关键字草稿', async () => {
    vi.useFakeTimers({ shouldClearNativeTimers: true })
    const wrapper = openPage()
    await vi.advanceTimersByTimeAsync(0)
    const state = setupState(wrapper)
    const query = state.query as { keyword: string }
    query.keyword = 'applied-synthetic'
    await (state.handleSearch as () => Promise<void>)()
    query.keyword = 'draft-synthetic'
    await vi.advanceTimersByTimeAsync(30_000)
    expect(api.searchSystemLogs.mock.lastCall?.[0]).toMatchObject({ keyword: 'applied-synthetic', page: 1 })
    expect(api.searchSystemLogs.mock.lastCall?.[2]).toMatchObject({ silent: true })
    expect(query.keyword).toBe('draft-synthetic')
    await (state.handleSearch as () => Promise<void>)()
    expect(api.searchSystemLogs.mock.lastCall?.[0]).toMatchObject({ keyword: 'draft-synthetic', page: 1 })
  })

  it('静默刷新失败保留旧数据，不进错误态', async () => {
    vi.useFakeTimers({ shouldClearNativeTimers: true })
    const wrapper = openPage()
    await vi.advanceTimersByTimeAsync(0)
    api.searchSystemLogs.mockRejectedValueOnce(new Error('network down'))

    await vi.advanceTimersByTimeAsync(30_000)
    expect(wrapper.text()).toContain('req-synthetic-001')
    expect(wrapper.find('.query-error').exists()).toBe(false)
    expect(wrapper.get('[role="status"]').text()).toContain('上次成功')
    await vi.advanceTimersByTimeAsync(30_000)
    expect(wrapper.find('[role="status"]').exists()).toBe(false)
  })

  it.each([
    ['APPLIED #123', '执行关联 · 事件 #123'],
    ['SUPERSEDED #9007199254740993, PROPOSED #9007199254740994', '旧单被替代 · 事件 #9007199254740993；提交工单 · 事件 #9007199254740994'],
    ['SUPERSEDED #42, PROPOSED #42', '工单事件格式异常'],
    ['APPLIED #42, VERIFIED #43', '工单事件格式异常'],
    ['PROPOSED #42, SUPERSEDED #43', '工单事件格式异常'],
    ['VERIFIED #42, synthetic-sensitive', '工单事件格式异常'],
    ['VERIFIED #9223372036854775808', '工单事件格式异常'],
  ])('按请求展示事务事件，不推断人工原因 %s', async (description, expected) => {
    const wrapper = openPage()
    await flushPromises()
    const row = { ...rowFixture, auditAction: 'REPAIR_EVENT', auditDescription: description }
    api.getLogById.mockResolvedValueOnce({ data: row })
    await (setupState(wrapper).openDetail as (row: typeof rowFixture) => Promise<void>)(row)
    const text = wrapper.get('[data-label="审计描述"]').text()
    expect(text).toContain(expected)
    expect(text).not.toContain('synthetic-sensitive')
  })

  it.each([
    ['INTERRUPTED', 'RECORDED', '传输中断', '已计入尝试'],
    ['WRITTEN', 'READ_ONLY', '服务端已写出', '只读未计数'],
    ['NOT_STARTED', 'UNCONFIRMED', '未开始写出', '计数未确认'],
  ])('hTTP 200 日志单独显示下载结果 %s', async (result, count, label, counter) => {
    const wrapper = openPage()
    await flushPromises()
    const row = { ...rowFixture, method: 'GET', auditAction: 'EXPORT_TRANSFER', auditDescription: `${result} offset=8 length=4 written=${result === 'WRITTEN' ? 4 : 0} count=${count}` }
    api.getLogById.mockResolvedValueOnce({ data: row })
    await (setupState(wrapper).openDetail as (row: typeof rowFixture) => Promise<void>)(row)
    const text = wrapper.get('[data-label="审计描述"]').text()
    expect(text).toContain(label)
    expect(text).toContain(counter)
    expect(text).toContain('偏移 8')
    expect(text).toContain('无法确认客户端收齐')
  })

  it.each([
    { ...rowFixture, requestId: '' },
    { ...rowFixture, accessTime: '2025-01-01 00:00:00' },
  ])('跨分区同 ID 的详情不能替换旧列表行', async (row) => {
    const wrapper = openPage()
    await flushPromises()
    const state = setupState(wrapper)
    api.getLogById.mockResolvedValueOnce({ data: rowFixture })
    await (state.openDetail as (item: typeof rowFixture) => Promise<void>)(row)
    expect(state.currentLog).toBeNull()
    expect(wrapper.get('.query-error').text()).toContain('无法读取访问日志详情')
  })

  it('错位详情及请求失败不以列表摘要冒充详情', async () => {
    const wrapper = openPage()
    await flushPromises()
    const state = setupState(wrapper)
    const open = state.openDetail as (row: typeof rowFixture) => Promise<void>
    await open(rowFixture)
    expect(state.currentLog).toBeNull()
    expect(wrapper.get('.query-error').text()).toContain('无法读取访问日志详情')
    api.getLogById.mockRejectedValueOnce(new Error('synthetic'))
    await open(rowFixture)
    expect(state.currentLog).toBeNull()
    api.getLogById.mockResolvedValueOnce({ data: rowFixture })
    await (state.retryDetail as () => void)()
    await flushPromises()
    expect(state.currentLog).toEqual(rowFixture)
  })

  it('关闭和切换路由后迟到详情不能恢复弹窗', async () => {
    const wrapper = openPage()
    await flushPromises()
    const state = setupState(wrapper)
    let finish!: (value: unknown) => void
    api.getLogById.mockReturnValueOnce(new Promise((resolve) => { finish = resolve }))
    const pending = (state.openDetail as (row: typeof rowFixture) => Promise<void>)(rowFixture)
    const signal = api.getLogById.mock.lastCall?.[1] as AbortSignal
    routeState.route!.path = '/runtime-errors'
    expect(signal.aborted).toBe(true)
    finish({ data: rowFixture })
    await pending
    expect(state.currentLog).toBeNull()
    expect(state.detailVisible).toBe(false)
  })

  it('失败请求详情可一键跳运行错误中心按 Request ID 检索', async () => {
    const wrapper = openPage()
    await flushPromises()
    await (setupState(wrapper).openDetail as (row: typeof failedRowFixture) => Promise<void>)(failedRowFixture)
    await flushPromises()

    const jumpButton = wrapper.findAll('button').find(item => item.text().trim() === '查看相关运行错误')!
    expect(jumpButton).toBeDefined()
    await jumpButton.trigger('click')
    expect(pushMock).toHaveBeenCalledWith({ path: '/runtime-errors', query: { requestId: 'req-500-001' } })
  })

  it('成功请求详情不显示跳错误中心入口', async () => {
    api.getLogById.mockResolvedValue({ data: rowFixture })
    const wrapper = openPage()
    await flushPromises()
    await (setupState(wrapper).openDetail as (row: typeof rowFixture) => Promise<void>)(rowFixture)
    await flushPromises()
    expect(wrapper.findAll('button').some(item => item.text().trim() === '查看相关运行错误')).toBe(false)
  })

  it('仅有日志权限时不显示运行错误跳转', async () => {
    access.permissions = ['log:read']
    const wrapper = openPage()
    await (setupState(wrapper).openDetail as (row: typeof failedRowFixture) => Promise<void>)(failedRowFixture)
    expect(wrapper.text()).not.toContain('查看相关运行错误')
  })
})
