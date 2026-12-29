import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import { ActionDialogCancelled } from '@/ui/components/ActionDialog'
import ArchiveManifestCard from '../ArchiveManifestCard.vue'

const api = vi.hoisted(() => ({
  getLatestManifest: vi.fn(),
  getManifestHistory: vi.fn(),
  getManifestComparison: vi.fn(),
  getManifestVersion: vi.fn(),
  getManifestIssues: vi.fn(),
  getManifestReport: vi.fn(),
  startManifest: vi.fn(),
  resumeManifest: vi.fn(),
  cancelManifest: vi.fn(),
}))
const confirm = vi.hoisted(() => vi.fn())
vi.mock('@/ui/components/ActionDialog', async importOriginal => ({ ...await importOriginal<typeof import('@/ui/components/ActionDialog')>(), actionDialog: { confirm } }))
vi.mock('@/api/modules/archive-manifest', () => api)
vi.mock('@/api/modules/classification', () => ({ getReviewImage: vi.fn() }))
const access = reactive({ read: true, manage: true, token: 'synthetic-session', sessionEpoch: 1, sharedSessionIsCurrent: () => true })
vi.mock('@/utils/session', () => ({ hasPermission: (p: string) => p === 'system:manage' ? access.manage : access.read }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => access }))

function observation(id: number) {
  return { version: id + 100, archiveId: id, status: 'COMPLETED', processed: 3, verified: 2, anomalies: 1, completeDigestAvailable: false, createdAt: '2026-07-21T00:00:00Z', updatedAt: '2026-07-21T00:00:00Z' }
}

function card() {
  return mount(ArchiveManifestCard, {
    props: { archiveId: 1 },
    global: {
      stubs: {
        'MrrSectionCard': { template: '<section><slot name="actions" /><slot /></section>' },
        'AppEmpty': true,
        'AppError': { props: ['message'], template: '<div>{{ message }}</div>' },
        'el-button': { template: '<button><slot /></button>' },
        'el-table': { props: ['data'], template: '<div>{{ data.map(row => row.scanId).join(",") }}</div>' },
        'el-table-column': true,
        'el-select': { props: ['modelValue', 'ariaLabel'], emits: ['update:modelValue', 'change'], template: '<select :aria-label="ariaLabel" :value="modelValue" @change="$emit(\'update:modelValue\', Number($event.target.value)); $emit(\'change\')"><slot /></select>' },
        'el-option': { props: ['value', 'label'], template: '<option :value="value">{{ label }}</option>' },
        'el-progress': true,
        'MrrScanContentDialog': true,
        'el-alert': { props: ['title'], template: '<div>{{ title }}</div>' },
      },
    },
  })
}

describe('archiveManifestCard', () => {
  beforeEach(() => {
    access.read = true
    access.manage = true
    vi.resetAllMocks()
    api.getManifestHistory.mockResolvedValue({ data: [] })
    api.getManifestIssues.mockResolvedValue({ data: [{ cursor: 1, scanId: 123 }] })
  })

  it.each([51, 52, 53, 0, 1.5])('历史追加检查跨页严格递减的版本号 %i', async (version) => {
    const latest = observation(1)
    const first = Array.from({ length: 50 }, (_, i) => ({ ...latest, version: 101 - i }))
    api.getLatestManifest.mockResolvedValue({ data: { enabled: true, latest } })
    api.getManifestHistory.mockResolvedValueOnce({ data: first }).mockResolvedValueOnce({ data: [{ ...latest, version }] })
    const wrapper = card()
    await flushPromises()
    const vm = wrapper.vm as any
    await vm.load('history')
    expect(api.getManifestHistory).toHaveBeenLastCalledWith(1, 52)
    expect(vm.failed).toBe(version !== 51)
    expect(vm.history).toHaveLength(version === 51 ? 51 : 0)
    wrapper.unmount()
  })

  it.each(['缺段', '异常总数错误', '已处理数错误', '更新时间变化'])('拒绝导出不一致的核验报告 %s', async (fault) => {
    const latest = { ...observation(1), snapshotCount: 3 }
    api.getLatestManifest.mockResolvedValue({ data: { enabled: true, latest } })
    const segment = { number: 1, firstOrdinal: 1, lastOrdinal: 3, planned: 3, processed: fault === '已处理数错误' ? 2 : 3, verified: 2, anomalies: 1 }
    api.getManifestReport.mockResolvedValue({ data: {
      ...latest,
      updatedAt: fault === '更新时间变化' ? '2026-07-22T00:00:00Z' : latest.updatedAt,
      segments: fault === '缺段' ? [] : [segment],
      anomalyCounts: { TIMEOUT: fault === '异常总数错误' ? 2 : 1 },
    } })
    const wrapper = card()
    await flushPromises()
    const vm = wrapper.vm as any
    await vm.loadReport()
    expect(vm.reportFailed).toBe(true)
    expect(vm.report).toBeNull()
    wrapper.unmount()
  })

  it('同一会话撤销读取权限立即清空预览、历史与已加载的异常', async () => {
    const latest = { ...observation(1), snapshotCount: 3 }
    api.getLatestManifest.mockResolvedValue({ data: { enabled: true, latest } })
    api.getManifestHistory.mockResolvedValue({ data: [latest] })
    const wrapper = card()
    await flushPromises()
    const vm = wrapper.vm as any
    expect(vm.issues).toHaveLength(1)
    vm.scanPreview = 123
    access.read = false
    expect(vm.latest).toBeNull()
    expect(vm.history).toEqual([])
    expect(vm.issues).toEqual([])
    expect(vm.scanPreview).toBeNull()
    await vm.load()
    expect(api.getLatestManifest).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('摘要存在异常时空页不能当作读完', async () => {
    api.getLatestManifest.mockResolvedValue({ data: { enabled: true, latest: observation(1) } })
    api.getManifestIssues.mockResolvedValueOnce({ data: [] })
    const wrapper = card()
    await flushPromises()
    expect((wrapper.vm as any).failed).toBe(true)
    wrapper.unmount()
  })

  it('拒绝同版本不同进度的报告及导出', async () => {
    const latest = { ...observation(1), status: 'RUNNING', snapshotCount: 4 }
    api.getLatestManifest.mockResolvedValue({ data: { enabled: true, latest } })
    api.getManifestReport.mockResolvedValue({ data: { ...latest, processed: 4, verified: 3, segments: [], anomalyCounts: { TIMEOUT: 1 } } })
    const wrapper = card()
    await flushPromises()
    const vm = wrapper.vm as any
    await vm.loadReport()
    expect(vm.reportFailed).toBe(true)
    expect(vm.report).toBeNull()
    expect(wrapper.text()).not.toContain('下载完整性报告 JSON')
    wrapper.unmount()
  })

  it('拒绝首批异常中的重复游标', async () => {
    api.getLatestManifest.mockResolvedValue({ data: { enabled: true, latest: { ...observation(1), anomalies: 2, verified: 1 } } })
    api.getManifestIssues.mockResolvedValueOnce({ data: [{ cursor: 1, scanId: 5 }, { cursor: 1, scanId: 6 }] })
    const wrapper = card()
    await flushPromises()
    expect((wrapper.vm as any).failed).toBe(true)
    expect((wrapper.vm as any).issues).toEqual([])
    wrapper.unmount()
  })

  it.each(['denied', 'network', 'changed'])('切换主档后按会话处理旧报告错误 %s', async (kind) => {
    api.getLatestManifest.mockResolvedValueOnce({ data: { enabled: true, latest: { ...observation(1), snapshotCount: 3 } } })
      .mockResolvedValueOnce({ data: { enabled: true, latest: { ...observation(2), snapshotCount: 3 } } })
    const wrapper = card()
    try {
      await flushPromises()
      const vm = wrapper.vm as any
      let reject!: (error: unknown) => void
      api.getManifestReport.mockImplementationOnce(() => new Promise((_, fail) => { reject = fail }))
      const prior = vm.loadReport()
      if (kind === 'changed') { access.sessionEpoch++ }
      await wrapper.setProps({ archiveId: 2 })
      await flushPromises()
      expect(vm.latest.archiveId).toBe(2)
      vm.scanPreview = 123
      reject(kind === 'network' ? new Error('synthetic') : { response: { status: 403 } })
      await prior
      expect(vm.failed).toBe(kind === 'denied')
      expect(vm.latest?.archiveId).toBe(kind === 'denied' ? undefined : 2)
      expect(vm.scanPreview).toBe(kind === 'denied' ? null : 123)
      expect(vm.issues).toHaveLength(kind === 'denied' ? 0 : 1)
    }
    finally { wrapper.unmount() }
  })

  it('报告请求被拒时清除当前病案、历史和预览', async () => {
    const latest = { ...observation(1), snapshotCount: 3 }
    api.getLatestManifest.mockResolvedValue({ data: { enabled: true, latest } })
    api.getManifestHistory.mockResolvedValue({ data: [latest] })
    api.getManifestReport.mockRejectedValueOnce({ code: 403 })
    const wrapper = card()
    await flushPromises()
    const vm = wrapper.vm as any
    vm.scanPreview = 123
    await vm.loadReport()
    expect(api.getManifestReport).toHaveBeenCalledWith(1, 101)
    expect(vm.latest).toBeNull()
    expect(vm.history).toEqual([])
    expect(vm.scanPreview).toBeNull()
    expect(vm.issues).toEqual([])
    wrapper.unmount()
  })

  it('shows persisted observations while disabled and never offers start', async () => {
    api.getLatestManifest.mockResolvedValue({ data: { enabled: false, latest: observation(1) } })
    const wrapper = card()
    await flushPromises()
    expect(wrapper.text()).toContain('版本 #101')
    expect(wrapper.text()).toContain('123')
    expect(wrapper.text()).toContain('后台校验功能尚未启用')
    expect(wrapper.text()).not.toContain('开始校验')
    expect(api.startManifest).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it.each(['SAME', 'UNAVAILABLE'])('拒绝摘要不可用却判同或成员总数不一致的比较 %s', async (digestComparison) => {
    const latest = { ...observation(1), snapshotCount: 3 }
    api.getLatestManifest.mockResolvedValue({ data: { enabled: true, latest } })
    api.getManifestHistory.mockResolvedValue({ data: [latest, { ...latest, version: 100 }] })
    api.getManifestComparison.mockResolvedValue({ data: { archiveId: 1, baseVersion: 100, targetVersion: 101, baseCount: 3, targetCount: 3, added: 0, removed: 0, changed: 0, unchanged: digestComparison === 'SAME' ? 3 : 2, digestComparison } })
    const wrapper = card()
    await flushPromises()
    await wrapper.get('select[aria-label="完整性比较基准版本"]').setValue('100')
    await wrapper.findAll('button').find(button => button.text() === '比较版本')!.trigger('click')
    await flushPromises()
    expect((wrapper.vm as any).comparisonFailed).toBe(true)
    expect(wrapper.text()).not.toContain('下载比较摘要 JSON')
    wrapper.unmount()
  })

  it('确认框打开期间失去管理权限不能提交恢复操作', async () => {
    api.getLatestManifest.mockResolvedValue({ data: { enabled: true, latest: { ...observation(1), status: 'FAILED', snapshotCount: 4 } } })
    const wrapper = card()
    await flushPromises()
    let resolve!: () => void
    confirm.mockImplementationOnce(() => new Promise<void>((r) => { resolve = r }))
    await wrapper.findAll('button').find(b => b.text() === '恢复失败任务')!.trigger('click')
    access.manage = false
    resolve()
    await flushPromises()
    expect(api.resumeManifest).not.toHaveBeenCalled()
    expect((wrapper.vm as any).busy).toBe(false)
    wrapper.unmount()
  })

  it('compares fixed snapshots and rejects late results after an archive change', async () => {
    const latest = { ...observation(1), snapshotCount: 3 }
    api.getLatestManifest.mockResolvedValue({ data: { enabled: false, latest } })
    api.getManifestHistory.mockResolvedValue({ data: [latest, { ...latest, version: 100, snapshotCount: 2 }] })
    api.getManifestComparison.mockResolvedValue({ data: { archiveId: 1, baseVersion: 100, targetVersion: 101, baseCount: 2, targetCount: 3, added: 1, removed: 0, changed: 0, unchanged: 2, digestComparison: 'UNAVAILABLE' } })
    const wrapper = card()
    await flushPromises()
    await wrapper.get('select[aria-label="完整性比较基准版本"]').setValue('100')
    await wrapper.findAll('button').find(button => button.text() === '比较版本')!.trigger('click')
    await flushPromises()
    expect(api.getManifestComparison).toHaveBeenCalledWith(1, 100, 101)
    expect(wrapper.text()).toContain('新增成员')
    expect(wrapper.text()).toContain('完整摘要不可比较')
    let resolve!: (value: unknown) => void
    api.getManifestComparison.mockImplementationOnce(() => new Promise(r => resolve = r))
    await wrapper.findAll('button').find(button => button.text() === '比较版本')!.trigger('click')
    api.getLatestManifest.mockResolvedValue({ data: { enabled: false, latest: { ...observation(2), snapshotCount: 3 } } })
    api.getManifestHistory.mockResolvedValue({ data: [] })
    await wrapper.setProps({ archiveId: 2 })
    await flushPromises()
    resolve({ data: { archiveId: 1, baseVersion: 100, targetVersion: 101 } })
    await flushPromises()
    expect(wrapper.text()).not.toContain('新增成员')
    wrapper.unmount()
  })

  it('loads an explicit fixed-membership report and rejects late results from a previous archive', async () => {
    api.getLatestManifest.mockResolvedValue({ data: { enabled: false, latest: { ...observation(1), status: 'CANCELLED', snapshotCount: 4 } } })
    api.getManifestReport.mockResolvedValue({ data: { ...observation(1), status: 'CANCELLED', snapshotCount: 4, segments: [{ number: 1, firstOrdinal: 1, lastOrdinal: 4, planned: 4, processed: 3, verified: 2, anomalies: 1 }], anomalyCounts: { MISSING_OR_UNREADABLE: 1 } } })
    const wrapper = card()
    await flushPromises()
    const button = () => wrapper.findAll('button').find(b => b.text() === '查看完整性报告')!
    await button().trigger('click')
    await flushPromises()
    expect(api.getManifestReport).toHaveBeenCalledWith(1, 101)
    expect(wrapper.text()).toContain('未处理 1')
    expect(wrapper.text()).toContain('MISSING_OR_UNREADABLE 1')
    expect(wrapper.text()).toContain('下载完整性报告 JSON')
    let resolve!: (value: unknown) => void
    api.getManifestReport.mockImplementationOnce(() => new Promise(r => resolve = r))
    await button().trigger('click')
    api.getLatestManifest.mockResolvedValue({ data: { enabled: false, latest: { ...observation(2), snapshotCount: 4 } } })
    await wrapper.setProps({ archiveId: 2 })
    await flushPromises()
    resolve({ data: { ...observation(1), status: 'CANCELLED', snapshotCount: 4, segments: [], anomalyCounts: {} } })
    await flushPromises()
    expect(wrapper.text()).not.toContain('下载完整性报告 JSON')
    wrapper.unmount()
  })

  it('确认恢复过程中管理权限撤销后重新授予也不能恢复旧任务', async () => {
    const failed = { ...observation(1), status: 'FAILED', snapshotCount: 4, recoveryCount: 1 }
    api.getLatestManifest.mockResolvedValue({ data: { enabled: true, latest: failed } })
    const wrapper = card()
    await flushPromises()
    confirm.mockImplementationOnce(async () => {
      access.manage = false
      access.manage = true
    })
    await wrapper.findAll('button').find(b => b.text() === '恢复失败任务')!.trigger('click')
    await flushPromises()
    expect(confirm).toHaveBeenCalledOnce()
    expect(api.resumeManifest).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('resumes only explicitly confirmed failed latest fixed snapshots and preserves the version', async () => {
    const failed = { ...observation(1), status: 'FAILED', snapshotCount: 4, recoveryCount: 1 }
    api.getLatestManifest.mockResolvedValue({ data: { enabled: true, latest: failed } })
    const wrapper = card()
    await flushPromises()
    const button = () => wrapper.findAll('button').find(b => b.text() === '恢复失败任务')!
    confirm.mockRejectedValueOnce(new ActionDialogCancelled('cancel'))
    await button().trigger('click')
    await flushPromises()
    expect(api.resumeManifest).not.toHaveBeenCalled()
    confirm.mockResolvedValueOnce(undefined)
    api.resumeManifest.mockResolvedValue({ data: { ...failed, status: 'PENDING', recoveryCount: 2 } })
    api.getLatestManifest.mockResolvedValue({ data: { enabled: true, latest: { ...failed, status: 'PENDING', recoveryCount: 2 } } })
    await button().trigger('click')
    await flushPromises()
    expect(api.resumeManifest).toHaveBeenCalledExactlyOnceWith(1, 101)
    expect(wrapper.text()).toContain('已恢复 2 / 3 次')
    expect(wrapper.text()).not.toContain('恢复失败任务')
    wrapper.unmount()
  })

  it('病案切换后迟到的共享确认不能恢复旧版本', async () => {
    api.getLatestManifest.mockResolvedValue({ data: { enabled: true, latest: { ...observation(1), status: 'FAILED', snapshotCount: 4, recoveryCount: 1 } } })
    const wrapper = card()
    await flushPromises()
    let resolve!: () => void
    confirm.mockImplementationOnce(() => new Promise<void>((r) => { resolve = r }))
    await wrapper.findAll('button').find(b => b.text() === '恢复失败任务')!.trigger('click')
    await flushPromises()
    expect(confirm).toHaveBeenCalledTimes(1)
    api.getLatestManifest.mockResolvedValue({ data: { enabled: true, latest: observation(2) } })
    await wrapper.setProps({ archiveId: 2 })
    await flushPromises()
    resolve()
    await flushPromises()
    expect(api.resumeManifest).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('异常分页保留已加载报告与版本比较，不重新读取最新版本', async () => {
    const latest = { ...observation(1), snapshotCount: 150, processed: 150, anomalies: 101, verified: 49 }
    api.getLatestManifest.mockResolvedValue({ data: { enabled: false, latest } })
    api.getManifestHistory.mockResolvedValue({ data: [latest, { ...latest, version: 100 }] })
    api.getManifestIssues.mockResolvedValueOnce({ data: Array.from({ length: 100 }, (_, i) => ({ cursor: i + 1, scanId: i + 1000, status: 'TIMEOUT' })) })
      .mockResolvedValueOnce({ data: [{ cursor: 101, scanId: 1100, status: 'MISSING_OR_UNREADABLE' }] })
    api.getManifestReport.mockResolvedValue({ data: { ...latest, segments: [{ number: 1, firstOrdinal: 1, lastOrdinal: 150, planned: 150, processed: 150, verified: 49, anomalies: 101 }], anomalyCounts: { TIMEOUT: 100, MISSING_OR_UNREADABLE: 1 } } })
    api.getManifestComparison.mockResolvedValue({ data: { archiveId: 1, baseVersion: 100, targetVersion: 101, baseCount: 150, targetCount: 150, added: 0, removed: 0, changed: 0, unchanged: 150, digestComparison: 'UNAVAILABLE' } })
    const wrapper = card()
    await flushPromises()
    const button = (label: string) => wrapper.findAll('button').find(b => b.text() === label)!
    await button('查看完整性报告').trigger('click')
    await wrapper.get('select[aria-label="完整性比较基准版本"]').setValue('100')
    await button('比较版本').trigger('click')
    await flushPromises()
    await button('加载更多异常').trigger('click')
    await flushPromises()
    expect(api.getLatestManifest).toHaveBeenCalledTimes(1)
    expect(api.getManifestIssues).toHaveBeenLastCalledWith(101, 100)
    expect(wrapper.text()).toContain('下载完整性报告 JSON')
    expect(wrapper.text()).toContain('下载比较摘要 JSON')
    expect(wrapper.text()).toContain('1100')
    expect(wrapper.text()).not.toContain('加载更多异常')
    wrapper.unmount()
  })

  it('更多异常读取失败只影响异常分页，重试仍使用相同版本和游标', async () => {
    const latest = { ...observation(1), snapshotCount: 150, processed: 150, anomalies: 101, verified: 49 }
    api.getLatestManifest.mockResolvedValue({ data: { enabled: false, latest } })
    api.getManifestIssues.mockResolvedValueOnce({ data: Array.from({ length: 100 }, (_, i) => ({ cursor: i + 1, scanId: i + 1000, status: 'TIMEOUT' })) })
      .mockRejectedValueOnce(new Error('synthetic failure'))
      .mockResolvedValueOnce({ data: [{ cursor: 101, scanId: 1100, status: 'TIMEOUT' }] })
    api.getManifestReport.mockResolvedValue({ data: { ...latest, segments: [{ number: 1, firstOrdinal: 1, lastOrdinal: 150, planned: 150, processed: 150, verified: 49, anomalies: 101 }], anomalyCounts: { TIMEOUT: 101 } } })
    const wrapper = card()
    await flushPromises()
    const button = (label: string) => wrapper.findAll('button').find(b => b.text() === label)!
    await button('查看完整性报告').trigger('click')
    await flushPromises()
    await button('加载更多异常').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('更多异常读取失败')
    expect(wrapper.text()).toContain('下载完整性报告 JSON')
    expect(wrapper.text()).toContain('1099')
    await button('重试加载更多').trigger('click')
    await flushPromises()
    expect(api.getManifestIssues).toHaveBeenLastCalledWith(101, 100)
    expect(wrapper.text()).toContain('1100')
    expect(wrapper.text()).not.toContain('更多异常读取失败')
    wrapper.unmount()
  })

  it('异常分页拒绝不递增游标并隔离切换病案后的迟到结果', async () => {
    const latest = { ...observation(1), snapshotCount: 150, processed: 150, anomalies: 101, verified: 49 }
    api.getLatestManifest.mockResolvedValue({ data: { enabled: false, latest } })
    api.getManifestIssues.mockResolvedValueOnce({ data: Array.from({ length: 100 }, (_, i) => ({ cursor: i + 1, scanId: i + 1000, status: 'TIMEOUT' })) })
      .mockResolvedValueOnce({ data: [{ cursor: 100, scanId: 9999, status: 'TIMEOUT' }] })
    const wrapper = card()
    await flushPromises()
    const button = (label: string) => wrapper.findAll('button').find(b => b.text() === label)!
    await button('加载更多异常').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('更多异常读取失败')
    expect(wrapper.text()).not.toContain('9999')
    let resolve!: (value: unknown) => void
    api.getManifestIssues.mockImplementationOnce(() => new Promise((r) => { resolve = r }))
    await button('重试加载更多').trigger('click')
    api.getLatestManifest.mockResolvedValue({ data: { enabled: false, latest: observation(2) } })
    await wrapper.setProps({ archiveId: 2 })
    await flushPromises()
    resolve({ data: [{ cursor: 101, scanId: 9999, status: 'TIMEOUT' }] })
    await flushPromises()
    expect(wrapper.text()).toContain('版本 #102')
    expect(wrapper.text()).not.toContain('9999')
    expect(wrapper.text()).not.toContain('更多异常读取失败')
    wrapper.unmount()
  })

  it('ignores delayed results from the previous archive', async () => {
    let resolve!: (data: unknown) => void
    api.getLatestManifest.mockImplementationOnce(() => new Promise(r => resolve = r))
    api.getLatestManifest.mockResolvedValueOnce({ data: { enabled: false, latest: observation(2) } })
    const wrapper = card()
    await wrapper.setProps({ archiveId: 2 })
    await flushPromises()
    resolve({ data: { enabled: true, latest: observation(1) } })
    await flushPromises()
    expect(wrapper.text()).toContain('版本 #102')
    expect(wrapper.text()).not.toContain('版本 #101')
    expect(wrapper.text()).not.toContain('开始校验')
    wrapper.unmount()
  })
})
