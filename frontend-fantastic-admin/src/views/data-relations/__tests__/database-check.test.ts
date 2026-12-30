import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import DatabaseCheckPanel from '../components/DatabaseCheckPanel.vue'

const api = vi.hoisted(() => ({
  getDatabaseCheck: vi.fn(),
  startDatabaseCheck: vi.fn(),
  cancelDatabaseCheck: vi.fn(),
  exportDatabaseCheck: vi.fn(),
}))
const save = vi.hoisted(() => vi.fn())
const session = reactive({ token: 'stub', sessionEpoch: 1, sharedSessionIsCurrent: () => true, permitted: true })
vi.mock('@/store/modules/user', () => ({ useUserStore: () => session }))
vi.mock('@/utils/session', () => ({ hasPermission: () => session.permitted }))
vi.mock('@/api/modules/database-check', () => api)
vi.mock('@/utils/file-download', () => ({ downloadBlob: save }))
const completed = {
  id: 'check-a',
  status: 'SUCCESS',
  completedAt: '2026-12-30T12:00:00Z',
  guards: [{ item: '只读事务', result: '通过' }],
  findings: [
    ...['主档', '住院', '扫描', '装箱', '统计'].map(source => ({ source, item: '总行数', scope: '全部', detail: '合计', count: 0 })),
    ...['同一上架号不同证件', '缺少证件', '证件格式待核', '同一主档多条登记', '已挂主档无有效扫描'].map(detail => ({ source: '证件', item: '交叉检查', scope: '住院行', detail, count: 0 })),
  ],
}
const running = { ...completed, status: 'RUNNING', completedAt: undefined, findings: [] }

function panel() {
  const wrapper = mount(DatabaseCheckPanel, {
    global: {
      stubs: {
        FaIcon: true,
        MrrInfoTip: true,
        MrrStatusTag: { props: ['label'], template: '<span>{{ label }}</span>' },
        ElButton: { template: '<button><slot /></button>' },
        ElTable: true,
        ElTableColumn: true,
      },
    },
  })
  const button = (name: string) => wrapper.findAll('button').find(b => b.text().includes(name))!
  return { wrapper, button }
}

describe('数据库检查与脱敏导出', () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    vi.resetAllMocks()
    session.permitted = true
    api.getDatabaseCheck.mockResolvedValue({ data: { status: 'IDLE', guards: [], findings: [] } })
  })
  afterEach(() => vi.useRealTimers())

  it('只在点击后执行，轮询完成后按同一批次下载', async () => {
    const { wrapper, button } = panel()
    await flushPromises()
    expect(api.startDatabaseCheck).not.toHaveBeenCalled()
    expect(button('导出').attributes('disabled')).toBeDefined()
    api.startDatabaseCheck.mockResolvedValue({ data: running })
    await button('一键检查').trigger('click')
    await flushPromises()
    expect(button('导出').attributes('disabled')).toBeDefined()
    api.getDatabaseCheck.mockResolvedValue({ data: completed })
    await vi.advanceTimersByTimeAsync(2000)
    await flushPromises()
    const csv = new Blob(['汇总'])
    api.exportDatabaseCheck.mockResolvedValue(csv)
    await button('导出').trigger('click')
    await flushPromises()
    expect(api.exportDatabaseCheck).toHaveBeenCalledWith('check-a')
    expect(save).toHaveBeenCalledWith(csv, 'MRR-数据库检查-脱敏汇总-2026-12-30.csv', 1000)
    wrapper.unmount()
  })

  it('重进时接续进行中的批次，取消后不再轮询', async () => {
    api.getDatabaseCheck.mockResolvedValue({ data: running })
    api.cancelDatabaseCheck.mockResolvedValue({ data: { ...running, status: 'CANCELLED' } })
    const { wrapper, button } = panel()
    await flushPromises()
    await button('取消检查').trigger('click')
    await flushPromises()
    expect(api.cancelDatabaseCheck).toHaveBeenCalledWith('check-a')
    await vi.advanceTimersByTimeAsync(3000)
    expect(api.getDatabaseCheck).toHaveBeenCalledTimes(1)
    expect(button('导出').attributes('disabled')).toBeDefined()
    wrapper.unmount()
  })

  it('批次变化或权限被拒时撤下旧结果', async () => {
    api.getDatabaseCheck.mockResolvedValue({ data: completed })
    const { wrapper, button } = panel()
    await flushPromises()
    api.exportDatabaseCheck.mockRejectedValue({ response: { status: 403 } })
    await button('导出').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('权限已变化')
    expect(wrapper.text()).not.toContain('查看结果')
    expect(save).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('换账号后丢弃迟到的下载', async () => {
    api.getDatabaseCheck.mockResolvedValue({ data: completed })
    let finish!: (file: Blob) => void
    api.exportDatabaseCheck.mockReturnValue(new Promise((resolve) => { finish = resolve }))
    const { wrapper, button } = panel()
    await flushPromises()
    await button('导出').trigger('click')
    session.sessionEpoch++
    finish(new Blob(['old']))
    await flushPromises()
    expect(save).not.toHaveBeenCalled()
    expect(wrapper.text()).not.toContain('查看结果')
    wrapper.unmount()
  })

  it.each([
    completed.findings.slice(1),
    completed.findings.slice(0, -1),
    [...completed.findings, completed.findings[0]],
    [...completed.findings, { source: '扫描', item: '未关联', scope: '有效', detail: '无候选', count: 1 }],
  ].map(findings => ({ findings })))('残缺、重复或合计不符的成功响应不能下载 %#', async ({ findings }) => {
    api.getDatabaseCheck.mockResolvedValue({ data: { ...completed, findings } })
    const { wrapper, button } = panel()
    await flushPromises()
    expect(button('导出').attributes('disabled')).toBeDefined()
    expect(wrapper.text()).not.toContain('检查完成')
    expect(wrapper.text()).not.toContain('查看结果')
    wrapper.unmount()
  })

  it('轮询期间被另一批次替换时不自动采用新批次', async () => {
    api.getDatabaseCheck.mockResolvedValueOnce({ data: running }).mockResolvedValue({ data: { ...completed, id: 'check-b' } })
    const { wrapper, button } = panel()
    await flushPromises()
    await vi.advanceTimersByTimeAsync(2000)
    expect(wrapper.text()).toContain('批次已变化')
    expect(button('导出').attributes('disabled')).toBeDefined()
    await button('刷新状态').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('检查完成')
    wrapper.unmount()
  })

  it('核对失败只展示原因和预检，禁止继续导出', async () => {
    api.getDatabaseCheck.mockResolvedValue({ data: { ...completed, status: 'FAILED', message: '汇总核对失败', findings: [] } })
    const { wrapper, button } = panel()
    await flushPromises()
    expect(wrapper.text()).toContain('检查未完成')
    expect(wrapper.text()).toContain('汇总核对失败')
    await button('查看结果').trigger('click')
    expect(wrapper.find('table').exists()).toBe(false)
    expect(button('导出').attributes('disabled')).toBeDefined()
    wrapper.unmount()
  })

  it('无系统管理权限不查询', async () => {
    session.permitted = false
    const { wrapper } = panel()
    await flushPromises()
    expect(api.getDatabaseCheck).not.toHaveBeenCalled()
    wrapper.unmount()
  })
})
