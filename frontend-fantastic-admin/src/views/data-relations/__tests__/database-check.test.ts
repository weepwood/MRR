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
  findings: [{ source: '主档', item: '总行数', scope: '全部', detail: '合计', count: 1 }],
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

  it('无系统管理权限不查询', async () => {
    session.permitted = false
    const { wrapper } = panel()
    await flushPromises()
    expect(api.getDatabaseCheck).not.toHaveBeenCalled()
    wrapper.unmount()
  })
})
