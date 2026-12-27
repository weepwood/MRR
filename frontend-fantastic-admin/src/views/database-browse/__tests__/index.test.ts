import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import DatabaseBrowsePage from '../index.vue'

const api = vi.hoisted(() => ({ getBrowseTables: vi.fn(), getBrowseSchema: vi.fn(), getBrowseRows: vi.fn() }))
const session = vi.hoisted(() => ({ store: null as null | { token: string, allowed: boolean, permissions: string[], profile: { roleCode: string } } }))
vi.mock('@/store/modules/user', async () => {
  const { reactive } = await import('vue')
  session.store = reactive({ token: 'synthetic', allowed: true, permissions: [] as string[], profile: { roleCode: 'USER' } })
  return { useUserStore: () => session.store }
})
vi.mock('@/utils/session', () => ({ hasPermission: () => session.store!.allowed }))
vi.mock('@/api/modules/database-browse', () => ({ ...api, describeBrowseError: (error: unknown) => ({ message: String(error), featureDisabled: false }) }))

const summary = (key: string) => ({ tableKey: key, label: key, estimatedRows: 2, estimated: false })
const schema = (key: string) => ({ tableKey: key, columns: [], maxPageSize: 50, requireFilter: false })
const result = (key: string, page = 1) => ({ tableKey: key, page, columns: [], rows: [{ id: key }], hasMore: true, nextCursor: 'next', tookMs: 1 })
const wrappers: ReturnType<typeof mount>[] = []
function open() {
  const wrapper = mount(DatabaseBrowsePage, { global: { stubs: {
    'MrrPageShell': { template: '<main><slot /></main>' },
    'MrrPageHeader': true,
    'MrrSectionCard': { template: '<section><slot /></section>' },
    'FaIcon': true,
    'el-select': true,
    'el-option': true,
    'el-tag': true,
    'el-alert': true,
    'el-input': true,
    'el-button': true,
    'el-table': true,
    'el-table-column': true,
  }, directives: { loading: {} } } })
  wrappers.push(wrapper)
  return (wrapper.vm as any).$.setupState
}
beforeEach(() => {
  vi.resetAllMocks()
  session.store!.allowed = true
  session.store!.profile.roleCode = 'USER'
  session.store!.permissions = ['system:db:browse', 'record:read']
  session.store!.token = 'synthetic'
  api.getBrowseTables.mockResolvedValue([summary('scan'), summary('patients')])
  api.getBrowseSchema.mockImplementation(async key => schema(key))
  api.getBrowseRows.mockImplementation(async (key, params) => result(key, params.page))
})
afterEach(() => { while (wrappers.length) { wrappers.pop()?.unmount() } })
describe('数据表浏览请求生命周期', () => {
  it('超过五个非空条件时阻止整次提交，修正后保留掩码等值与逗号编码', async () => {
    const fields = ['bah', 'sjh', 'box_no', 'status', 'created_at', 'updated_at']
    const columns = fields.map((name, index) => ({
      name,
      label: name,
      type: index >= 4 ? 'DATETIME' : 'TEXT',
      mask: index < 2 ? 'CODE' : 'NONE',
      filterable: true,
      allowedOps: index === 2 ? ['EQ', 'PREFIX'] : ['EQ'],
    }))
    api.getBrowseSchema.mockResolvedValueOnce({ ...schema('scan'), columns })
    const state = open()
    await flushPromises()
    await state.selectTable('scan')
    await state.jumpToPage(2)
    const page = state.page
    const draft = { bah: 'demo-1', sjh: 'demo-2', box_no: 'box,a', status: 'NORMAL', created_at: '2026-01-01T00:00:00', updated_at: '2026-01-02T00:00:00' }
    Object.assign(state.filterValues, draft)
    await state.search()
    expect(api.getBrowseRows).toHaveBeenCalledTimes(2)
    expect(state.page).toBe(page)
    expect(state.pageIndex).toBe(2)
    expect(state.filterValues).toEqual(draft)
    state.filterValues.created_at = '   '
    await state.search()
    expect(api.getBrowseRows).toHaveBeenLastCalledWith('scan', {
      page: 1,
      size: 50,
      cursor: undefined,
      filter: 'bah:EQ:demo-1,sjh:EQ:demo-2,box_no:PREFIX:box%2Ca,status:EQ:NORMAL,updated_at:EQ:2026-01-02T00:00:00',
    }, expect.any(AbortSignal))
    expect(state.pageIndex).toBe(1)
  })

  it('第二页重新查询或重置失败应在筛选区重试，翻页和切换条数失败应在页脚重试', async () => {
    const state = open()
    await flushPromises()
    await state.selectTable('scan')
    await state.jumpToPage(2)
    for (const action of [() => state.search(), () => state.resetFilters()]) {
      api.getBrowseRows.mockRejectedValueOnce(new Error('synthetic failure'))
      await action()
      expect(state.pageIndex).toBe(2)
      expect(state.errorMessage).toContain('synthetic failure')
      expect(state.retryAtFooter).toBe(false)
    }
    api.getBrowseRows.mockRejectedValueOnce(new Error('synthetic failure'))
    await state.jumpToPage(1)
    expect(state.retryAtFooter).toBe(true)
    await state.retryAction()
    expect(state.retryAtFooter).toBe(false)
    expect(state.pageIndex).toBe(1)
    api.getBrowseRows.mockRejectedValueOnce(new Error('synthetic failure'))
    await state.changePageSize(10)
    expect(state.retryAtFooter).toBe(true)
  })

  it('迟到的表结构不能替换新选择', async () => {
    const state = open()
    await flushPromises()
    let finish!: (value: unknown) => void
    api.getBrowseSchema.mockReturnValueOnce(new Promise((resolve) => { finish = resolve }))
    const old = state.selectTable('scan')
    const signal = api.getBrowseSchema.mock.lastCall?.[1]
    await state.selectTable('patients')
    expect(signal.aborted).toBe(true)
    finish(schema('scan'))
    await old
    expect(state.tableKey).toBe('patients')
    expect(state.schema.tableKey).toBe('patients')
    expect(state.rows).toEqual([{ id: 'patients' }])
  })
  it('分页失败保留上次成功结果，重试成功后才提交游标', async () => {
    const state = open()
    await flushPromises()
    await state.selectTable('scan')
    api.getBrowseRows.mockRejectedValueOnce(new Error('synthetic failure'))
    await state.jumpToPage(state.pageIndex + 1)
    expect(state.pageIndex).toBe(1)
    expect(state.cursorStack).toEqual([])
    expect(state.rows).toEqual([{ id: 'scan' }])
    expect(state.errorMessage).toContain('synthetic failure')
    await state.retryAction()
    expect(state.pageIndex).toBe(2)
    expect(state.cursorStack).toEqual(['next'])
    expect(state.errorMessage).toBe('')
  })
  it('仅跳转已知游标且条数变化成功后才提交新页大小', async () => {
    const state = open()
    await flushPromises()
    await state.selectTable('scan')
    const count = api.getBrowseRows.mock.calls.length
    await state.jumpToPage(99)
    expect(api.getBrowseRows).toHaveBeenCalledTimes(count)
    await state.jumpToPage(2)
    expect(state.pageIndex).toBe(2)
    api.getBrowseRows.mockRejectedValueOnce(new Error('synthetic failure'))
    await state.changePageSize(20)
    expect(state.pageIndex).toBe(2)
    expect(state.pageSize).toBe(50)
    await state.retryAction()
    expect(state.pageIndex).toBe(1)
    expect(state.pageSize).toBe(20)
    expect(state.cursorStack).toEqual([])
    expect(api.getBrowseRows.mock.lastCall?.[1]).toMatchObject({ page: 1, size: 20 })
  })
  it.each(['permission', 'role'])('保留入口但表访问范围变化时清除旧行并丢弃在途分页 %s', async (change) => {
    if (change === 'role') {
      session.store!.profile.roleCode = 'ADMIN'
      session.store!.permissions = ['system:db:browse']
    }
    const state = open()
    await flushPromises()
    await state.selectTable('scan')
    state.filterValues.id = 'synthetic'
    let finish!: (value: unknown) => void
    api.getBrowseRows.mockReturnValueOnce(new Promise((resolve) => { finish = resolve }))
    const pending = state.jumpToPage(2)
    const signal = api.getBrowseRows.mock.lastCall?.[2]
    api.getBrowseTables.mockResolvedValueOnce([summary('dictionary')])
    if (change === 'role') { session.store!.profile.roleCode = 'USER' }
    else { session.store!.permissions = ['system:db:browse'] }
    expect(signal.aborted).toBe(true)
    expect(state.rows).toEqual([])
    expect(state.filterValues).toEqual({})
    expect(state.tableKey).toBe('')
    finish(result('scan', 2))
    await pending
    await flushPromises()
    expect(state.rows).toEqual([])
    expect(state.tables).toEqual([summary('dictionary')])
  })
  it('相同权限仅顺序变化保留已加载页面', async () => {
    const state = open()
    await flushPromises()
    await state.selectTable('scan')
    session.store!.permissions = ['record:read', 'system:db:browse']
    await flushPromises()
    expect(state.rows).toEqual([{ id: 'scan' }])
    expect(api.getBrowseTables).toHaveBeenCalledTimes(1)
  })
  it('权限撤销清除行与过滤条件，拒绝迟到结果', async () => {
    const state = open()
    await flushPromises()
    await state.selectTable('scan')
    let finish!: (value: unknown) => void
    api.getBrowseRows.mockReturnValueOnce(new Promise((resolve) => { finish = resolve }))
    const pending = state.jumpToPage(state.pageIndex + 1)
    const signal = api.getBrowseRows.mock.lastCall?.[2]
    session.store!.allowed = false
    expect(signal.aborted).toBe(true)
    finish(result('scan', 2))
    await pending
    expect(state.tables).toEqual([])
    expect(state.rows).toEqual([])
    expect(state.tableKey).toBe('')
    expect(state.loading).toBe(false)
  })
  it.each([{ response: { status: 403 } }, { response: { status: 404, data: { code: 3001 } } }])('错表响应不显示为当前结果，禁止时清空旧数据（%j）', async (denied) => {
    const state = open()
    await flushPromises()
    await state.selectTable('scan')
    api.getBrowseRows.mockResolvedValueOnce(result('patients', 2))
    await state.jumpToPage(state.pageIndex + 1)
    expect(state.pageIndex).toBe(1)
    expect(state.errorMessage).toContain('不匹配')
    api.getBrowseRows.mockRejectedValueOnce(denied)
    await state.jumpToPage(state.pageIndex + 1)
    expect(state.rows).toEqual([])
    expect(state.tables).toEqual([])
  })
})
