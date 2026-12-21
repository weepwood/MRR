import { flushPromises, shallowMount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import * as api from '@/api/modules/operations'
import Page from '../index.vue'

const { session, route, prompt, confirm, success, warning } = vi.hoisted(() => ({
  session: { current: undefined as unknown as { token: string, sessionEpoch: number, isSessionVerified: boolean, manage: boolean, roles: boolean } },
  route: { query: { tab: 'maintenance' } },
  prompt: vi.fn(),
  confirm: vi.fn(),
  success: vi.fn(),
  warning: vi.fn(),
}))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => session.current }))
vi.mock('@/utils/session', () => ({
  hasPermission: (p: string) => session.current.isSessionVerified && (p === 'system:manage' ? session.current.manage : p === 'role:read' ? session.current.roles : true),
  hasAnyPermission: () => true,
}))
vi.mock('vue-router', () => ({ useRoute: () => route, useRouter: () => ({ replace: vi.fn().mockResolvedValue(undefined), resolve: () => ({ meta: { auth: [] } }), push: vi.fn() }) }))
vi.mock('@/ui/components/ActionDialog', () => ({ actionDialog: { prompt, confirm } }))
vi.mock('element-plus', () => ({ ElMessage: { success, warning, error: vi.fn() } }))
vi.mock('@/api/modules/operations', () => ({
  diagnoseImageSource: vi.fn(),
  disableMaintenanceMode: vi.fn(),
  enableMaintenanceMode: vi.fn(),
  getDeploymentReadiness: vi.fn(),
  getExportCenter: vi.fn(),
  getIntegritySummary: vi.fn(),
  getMaintenanceStatus: vi.fn(),
  getOperationAudit: vi.fn(),
  getOperationsDiagnosticReport: vi.fn(),
  getOperationsOverview: vi.fn(),
  getPermissionMatrix: vi.fn(),
  runOperationsDiagnostics: vi.fn(),
  savePermissionMatrixSnapshot: vi.fn(),
  verifyImageContent: vi.fn(),
}))
function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (error: Error) => void
  const promise = new Promise<T>((yes, no) => { resolve = yes; reject = no })
  return { promise, resolve, reject }
}
const readiness = { mode: 'READ_WRITE', automaticReadOnly: false, checks: [] } as unknown as api.ReadinessSnapshot
const snapshot = { readiness, runtime: {}, taskSummary: { counts: {} } } as api.OperationsOverview
interface State {
  imageForm: { imageId?: number, bah: string }
  imageDiagnosis?: api.ImageSourceDiagnosis
  runImageDiagnosis: () => Promise<void>
  loadTasks: () => Promise<void>
  maintenance?: api.MaintenanceStatus
  maintenanceError: string
  permissionError: string
  operationPending: boolean
  overview?: api.OperationsOverview
  overviewFailed: boolean
  taskFailed: boolean
  exportJobs: api.ExportCenterJob[]
  loading: { maintenance: boolean, tasks: boolean }
  enableMaintenance: () => Promise<void>
  disableMaintenance: (event: MouseEvent) => Promise<void>
  loadMaintenance: (refresh?: boolean) => Promise<void>
  savePermissionSnapshot: () => Promise<void>
  selectTab: (tab: string) => Promise<void>
}
const wrappers: { unmount: () => void }[] = []
async function setup(tab = 'maintenance') {
  route.query.tab = tab
  const wrapper = shallowMount(Page, { global: { directives: { loading: () => {} }, stubs: Object.fromEntries(['el-button', 'el-tabs', 'el-tab-pane', 'el-alert', 'el-tag', 'el-table', 'el-table-column', 'el-input', 'el-form', 'el-form-item', 'el-input-number', 'el-select', 'el-option', 'el-progress', 'FaIcon', 'MrrMetricCard'].map(name => [name, true])) } })
  wrappers.push(wrapper)
  await flushPromises()
  return wrapper.vm as unknown as State
}
beforeEach(() => {
  vi.resetAllMocks()
  session.current = reactive({ token: 'synthetic', sessionEpoch: 1, isSessionVerified: true, manage: true, roles: true })
  prompt.mockResolvedValue({ value: 'synthetic' })
  confirm.mockResolvedValue(undefined)
  vi.mocked(api.getOperationsOverview).mockResolvedValue(snapshot)
  vi.mocked(api.getMaintenanceStatus).mockResolvedValue({ enabled: false })
  vi.mocked(api.getDeploymentReadiness).mockResolvedValue(readiness)
  vi.mocked(api.enableMaintenanceMode).mockResolvedValue({ enabled: true })
  vi.mocked(api.disableMaintenanceMode).mockResolvedValue({ enabled: false })
  vi.mocked(api.getPermissionMatrix).mockResolvedValue({ endpoints: [], roles: [], diff: { available: false, changes: [] } } as unknown as api.PermissionMatrix)
})
afterEach(() => wrappers.splice(0).forEach(w => w.unmount()))
describe('运维操作归属', () => {
  it('会话切换后，旧统计不得覆盖新任务的全局快照', async () => {
    const pending = deferred<api.OperationsOverview>()
    vi.mocked(api.getOperationsOverview).mockReturnValueOnce(pending.promise)
    const vm = await setup('overview')
    session.current.sessionEpoch++
    vi.mocked(api.getExportCenter).mockResolvedValue([])
    const refresh = vm.selectTab('tasks')
    await flushPromises()
    pending.resolve({ ...snapshot, generatedAt: 'previous' })
    await refresh
    expect(api.getOperationsOverview).toHaveBeenCalledTimes(2)
    expect(vm.overview).toEqual(snapshot)
  })

  it('任务只查最近 200 条，列表与全局刷新失败分别保留最近成功结果', async () => {
    const jobs = Array.from({ length: 201 }, (_, i) => ({ id: String(i), status: 'SUCCESS' }) as api.ExportCenterJob)
    vi.mocked(api.getExportCenter).mockImplementation(async limit => jobs.slice(0, limit))
    const vm = await setup('tasks')
    expect(api.getExportCenter).toHaveBeenCalledWith(200)
    expect(vm.exportJobs).toHaveLength(200)
    vi.mocked(api.getOperationsOverview).mockRejectedValueOnce(new Error('synthetic'))
    await vm.loadTasks()
    expect(vm.overviewFailed).toBe(true)
    expect(vm.overview).toEqual(snapshot)
    expect(vm.taskFailed).toBe(false)
    vi.mocked(api.getExportCenter).mockRejectedValueOnce(new Error('synthetic'))
    await vm.loadTasks()
    expect(vm.taskFailed).toBe(true)
    expect(vm.exportJobs).toHaveLength(200)
  })

  it('确认期间重复进入只执行一次', async () => {
    const vm = await setup()
    const gate = deferred<{ value: string }>()
    prompt.mockReturnValue(gate.promise)
    const a = vm.enableMaintenance()
    const b = vm.enableMaintenance()
    gate.resolve({ value: 'synthetic' })
    await Promise.all([a, b])
    expect(prompt).toHaveBeenCalledTimes(1)
    expect(api.enableMaintenanceMode).toHaveBeenCalledTimes(1)
  })
  it('会话切换使未完成的维护确认失效', async () => {
    const vm = await setup()
    const gate = deferred<{ value: string }>()
    prompt.mockReturnValueOnce(gate.promise)
    const task = vm.enableMaintenance()
    session.current.sessionEpoch++
    gate.resolve({ value: 'synthetic' })
    await task
    expect(api.enableMaintenanceMode).not.toHaveBeenCalled()
  })
  it('权限撤销后不执行旧退出确认', async () => {
    vi.mocked(api.getMaintenanceStatus).mockResolvedValue({ enabled: true })
    const vm = await setup()
    const gate = deferred<void>()
    confirm.mockReturnValueOnce(gate.promise)
    const task = vm.disableMaintenance(new MouseEvent('click'))
    session.current.manage = false
    gate.resolve()
    await task
    expect(api.disableMaintenanceMode).not.toHaveBeenCalled()
  })
  it('维护状态回读期间不启动变更', async () => {
    const vm = await setup()
    const gate = deferred<api.MaintenanceStatus>()
    vi.mocked(api.getMaintenanceStatus).mockReturnValueOnce(gate.promise)
    const read = vm.loadMaintenance()
    await vm.enableMaintenance()
    gate.resolve({ enabled: false })
    await read
    expect(prompt).not.toHaveBeenCalled()
    expect(api.enableMaintenanceMode).not.toHaveBeenCalled()
  })
  it('权限快照重复确认只提交一次', async () => {
    const vm = await setup('permissions')
    const gate = deferred<{ value: string }>()
    prompt.mockReturnValue(gate.promise)
    const a = vm.savePermissionSnapshot()
    const b = vm.savePermissionSnapshot()
    gate.resolve({ value: 'synthetic' })
    await Promise.all([a, b])
    expect(prompt).toHaveBeenCalledTimes(1)
    expect(api.savePermissionMatrixSnapshot).toHaveBeenCalledTimes(1)
  })
  it('离开权限页后不接受旧快照确认', async () => {
    const vm = await setup('permissions')
    const gate = deferred<{ value: string }>()
    prompt.mockReturnValueOnce(gate.promise)
    const task = vm.savePermissionSnapshot()
    await vm.selectTab('overview')
    gate.resolve({ value: 'synthetic' })
    await task
    expect(api.savePermissionMatrixSnapshot).not.toHaveBeenCalled()
  })
  it('读取失败不冒充正常状态，重试后才能启用', async () => {
    const vm = await setup()
    vi.mocked(api.getMaintenanceStatus).mockRejectedValueOnce(new Error('synthetic unavailable'))
    await vm.loadMaintenance()
    expect(vm.maintenance).toBeUndefined()
    expect(vm.maintenanceError).toContain('读取失败')
    await vm.enableMaintenance()
    expect(api.enableMaintenanceMode).not.toHaveBeenCalled()
    await vm.loadMaintenance()
    expect(vm.maintenanceError).toBe('')
    await vm.enableMaintenance()
    expect(api.enableMaintenanceMode).toHaveBeenCalledExactlyOnceWith('synthetic')
    expect(vm.maintenance?.enabled).toBe(true)
    expect(vm.operationPending).toBe(false)
  })
  it('写入结果未知后禁止重复变更，重新检查恢复', async () => {
    const vm = await setup()
    vi.mocked(api.enableMaintenanceMode).mockRejectedValueOnce(new Error('synthetic write failure'))
    await vm.enableMaintenance()
    expect(vm.maintenance).toBeUndefined()
    expect(vm.maintenanceError).toContain('未核对')
    await vm.enableMaintenance()
    expect(api.enableMaintenanceMode).toHaveBeenCalledTimes(1)
    await vm.loadMaintenance()
    await vm.enableMaintenance()
    expect(api.enableMaintenanceMode).toHaveBeenCalledTimes(2)
  })
  it('退出取消不写入，正常确认只写一次', async () => {
    vi.mocked(api.getMaintenanceStatus).mockResolvedValue({ enabled: true })
    const vm = await setup()
    confirm.mockRejectedValueOnce(new Error('synthetic cancel'))
    await vm.disableMaintenance(new MouseEvent('click'))
    expect(api.disableMaintenanceMode).not.toHaveBeenCalled()
    expect(vm.operationPending).toBe(false)
    await vm.disableMaintenance(new MouseEvent('click'))
    expect(api.disableMaintenanceMode).toHaveBeenCalledTimes(1)
    expect(vm.maintenance?.enabled).toBe(false)
  })
  it('权限快照保存失败后先刷新，再允许确认', async () => {
    const vm = await setup('permissions')
    vi.mocked(api.savePermissionMatrixSnapshot).mockRejectedValueOnce(new Error('synthetic write failure'))
    await vm.savePermissionSnapshot()
    expect(vm.permissionError).toContain('未核对')
    await vm.savePermissionSnapshot()
    expect(api.savePermissionMatrixSnapshot).toHaveBeenCalledTimes(1)
  })
  it('离开再返回维护页不使用旧确认', async () => {
    const vm = await setup()
    const gate = deferred<{ value: string }>()
    prompt.mockReturnValueOnce(gate.promise)
    const task = vm.enableMaintenance()
    await vm.selectTab('overview')
    await vm.selectTab('maintenance')
    gate.resolve({ value: 'synthetic' })
    await task
    expect(api.enableMaintenanceMode).not.toHaveBeenCalled()
    expect(vm.maintenance).toBeUndefined()
    await vm.loadMaintenance()
    expect(vm.maintenance?.enabled).toBe(false)
  })

  it('切换后台任务页后，首次请求迟到不得覆盖当前结果', async () => {
    const vm = await setup('overview')
    const first = deferred<api.ExportCenterJob[]>()
    const second = deferred<api.ExportCenterJob[]>()
    vi.mocked(api.getExportCenter).mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise)
    const initial = vm.selectTab('tasks')
    await flushPromises()
    await vm.selectTab('overview')
    const latest = vm.selectTab('tasks')
    await flushPromises()
    expect(api.getExportCenter).toHaveBeenCalledTimes(2)
    second.resolve([{ id: 'latest', status: 'SUCCESS' } as api.ExportCenterJob])
    await latest
    expect(vm.exportJobs[0].id).toBe('latest')
    first.resolve([{ id: 'previous', status: 'PROCESSING' } as api.ExportCenterJob])
    await initial
    expect(vm.exportJobs[0].id).toBe('latest')
  })

  it('后台任务页二次查询中，旧请求的 finally 不会提前解除加载', async () => {
    const vm = await setup('overview')
    const first = deferred<api.ExportCenterJob[]>()
    const second = deferred<api.ExportCenterJob[]>()
    vi.mocked(api.getExportCenter).mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise)
    const initial = vm.selectTab('tasks')
    await flushPromises()
    await vm.selectTab('overview')
    const latest = vm.selectTab('tasks')
    await flushPromises()
    first.resolve([])
    await initial
    expect(vm.loading.tasks).toBe(true)
    second.resolve([])
    await latest
    expect(vm.loading.tasks).toBe(false)
  })

  it.each(['角色变化', '会话切换'])('读取后台任务期间%s，丢弃迟到结果，释放原加载态', async (change) => {
    const vm = await setup('overview')
    const request = deferred<api.ExportCenterJob[]>()
    vi.mocked(api.getExportCenter).mockReturnValueOnce(request.promise)
    const pending = vm.selectTab('tasks')
    await flushPromises()
    expect(vm.loading.tasks).toBe(true)
    if (change === '角色变化') { session.current.manage = false }
    else { session.current.sessionEpoch++ }
    request.resolve([{ id: 'previous', status: 'PROCESSING' } as api.ExportCenterJob])
    await pending
    expect(vm.exportJobs).toEqual([])
    expect(vm.loading.tasks).toBe(false)
  })
})

it('更改诊断条件后拒绝迟到结果，撤权时清除上次结果且不再请求', async () => {
  const vm = await setup('image')
  const response = deferred<api.ImageSourceDiagnosis>()
  vi.mocked(api.diagnoseImageSource).mockReturnValueOnce(response.promise)
  vm.imageForm.imageId = 1
  const first = vm.runImageDiagnosis()
  vm.imageForm.imageId = 2
  response.resolve({ found: true } as api.ImageSourceDiagnosis)
  await first
  expect(vm.imageDiagnosis).toBeUndefined()
  vi.mocked(api.diagnoseImageSource).mockResolvedValue({ found: false } as api.ImageSourceDiagnosis)
  await vm.runImageDiagnosis()
  expect(vm.imageDiagnosis?.found).toBe(false)
  vm.imageForm.bah = '123'
  expect(vm.imageDiagnosis).toBeUndefined()
  session.current.manage = false
  await vm.runImageDiagnosis()
  expect(api.diagnoseImageSource).toHaveBeenCalledTimes(2)
})
it('任务刷新同时读取全局统计与最近任务', async () => {
  vi.mocked(api.getExportCenter).mockResolvedValue([])
  const vm = await setup('tasks')
  await vm.loadTasks()
  expect(api.getExportCenter).toHaveBeenCalledTimes(2)
  expect(api.getOperationsOverview).toHaveBeenCalledTimes(2)
})

it.each([true, false])('维护响应未确认目标状态 %s 时要求重新核对', async (enabled) => {
  vi.mocked(api.getMaintenanceStatus).mockResolvedValue({ enabled: !enabled })
  const vm = await setup()
  if (enabled) {
    prompt.mockResolvedValueOnce({ value: 'synthetic' })
    vi.mocked(api.enableMaintenanceMode).mockResolvedValueOnce({ enabled: false })
    await vm.enableMaintenance()
  }
  else {
    vi.mocked(api.disableMaintenanceMode).mockResolvedValueOnce({ enabled: true })
    await vm.disableMaintenance(new MouseEvent('click'))
  }
  expect(vm.maintenance).toBeUndefined()
  expect(vm.maintenanceError).toContain('重新检查')
})
