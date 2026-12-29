import { flushPromises, shallowMount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import Page from './index.vue'

const { api, copy, message, prompt } = vi.hoisted(() => ({
  api: { getUsers: vi.fn(), getRoles: vi.fn(), resetUserPassword: vi.fn(), createUser: vi.fn(), approveRegistration: vi.fn(), rejectRegistration: vi.fn(), reopenRegistration: vi.fn(), updateUser: vi.fn(), disableUser: vi.fn() },
  prompt: vi.fn(),
  copy: vi.fn(),
  message: { error: vi.fn(), warning: vi.fn(), success: vi.fn() },
}))
const user = reactive({ token: 'synthetic', sessionEpoch: 1, isSessionVerified: true, profile: { id: 1, roleCode: 'ADMIN' }, permissions: [] as string[], sharedSessionIsCurrent: () => true })
vi.mock('@/store/modules/user', () => ({ useUserStore: () => user }))
vi.mock('@/utils/composables/useAuth', () => ({ default: () => ({ auth: () => true }) }))
vi.mock('@/api/modules/user', () => ({ default: api }))
vi.mock('@/utils/copy-text', () => ({ copyText: copy }))
vi.mock('@/ui/components/ActionDialog', () => ({ actionDialog: { prompt }, ActionDialogCancelled: class extends Error {} }))
vi.mock('element-plus', () => ({ ElMessage: message }))
const row = { id: 7, username: 'synthetic-target', status: 'active', roleCode: 'DOCTOR' }
const result = { user: row, temporaryPassword: 'synthetic-temporary', temporaryPasswordExpiresAt: '2099-01-01T00:00:00Z' }
function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((r) => { resolve = r })
  return { promise, resolve }
}
interface State {
  users: typeof row[]
  editVisible: boolean
  editSaving: boolean
  editForm: { displayName: string, roleCode: string, status: string }
  editFormRef: { validate: () => Promise<unknown> }
  disableVisible: boolean
  disableTarget: typeof row | null
  openEdit: (r: typeof row) => void
  handleSaveEdit: () => Promise<void>
  openDisable: (r: typeof row) => void
  handleDisable: () => Promise<void>
  registrationVisible: boolean
  approveForm: { roleCode: string }
  approveFormRef: { validate: () => Promise<unknown> }
  approveSaving: boolean
  openApprove: (r: typeof row) => void
  openReopen: (r: typeof row) => void
  handleApprove: () => Promise<void>
  handleReject: (r: typeof row) => Promise<void>
  handleReopen: () => Promise<void>
  resetVisible: boolean
  resetSaving: boolean
  resetForm: { administratorPassword: string }
  resetFormRef: { validate: () => Promise<unknown> }
  credentialResult: typeof result | null
  credentialVisible: boolean
  createVisible: boolean
  createFormRef: { validate: () => Promise<unknown> }
  createForm: { username: string, roleCode: string }
  openReset: (r: typeof row) => void
  handleResetPassword: () => Promise<void>
  openCreate: () => void
  handleCreate: () => Promise<void>
  copyCredentialSummary: () => void
  loadData: () => Promise<void>
}
const wrappers: ReturnType<typeof shallowMount>[] = []
async function setup() {
  const wrapper = shallowMount(Page, { global: { stubs: { 'el-form': { template: '<div/>', methods: { validate: async () => true } } } } })
  wrappers.push(wrapper)
  await flushPromises()
  return { wrapper, vm: wrapper.vm as unknown as State }
}
beforeEach(() => {
  Object.assign(user, { token: 'synthetic', sessionEpoch: 1, isSessionVerified: true, profile: { id: 1, roleCode: 'ADMIN' }, permissions: [], sharedSessionIsCurrent: () => true })
  vi.clearAllMocks()
  api.getUsers.mockReset().mockResolvedValue({ data: { list: [row], total: 1 } })
  api.getRoles.mockReset().mockResolvedValue({ data: [{ code: 'DOCTOR' }] })
  api.resetUserPassword.mockReset().mockResolvedValue({ data: result })
  prompt.mockReset()
  api.approveRegistration.mockReset().mockResolvedValue({ data: { ...row, status: 'active' } })
  api.rejectRegistration.mockReset().mockResolvedValue({ data: { ...row, status: 'rejected' } })
  api.reopenRegistration.mockReset().mockResolvedValue({ data: { ...row, status: 'pending' } })
  api.updateUser.mockReset().mockResolvedValue({ data: row })
  api.disableUser.mockReset().mockResolvedValue({})
  api.createUser.mockReset().mockResolvedValue({ data: result })
})
afterEach(() => { wrappers.splice(0).forEach(w => w.unmount()) })
describe('管理员凭据生命周期', () => {
  it('关闭重置窗口立即清除管理员密码', async () => {
    const { vm } = await setup()
    vm.openReset(vm.users[0])
    vm.resetForm.administratorPassword = 'synthetic-admin'
    vm.resetVisible = false
    expect(vm.resetForm.administratorPassword).toBe('')
  })
  it('重置请求提交后清空管理员密码并阻止重复提交', async () => {
    const { vm } = await setup()
    const pending = deferred<{ data: typeof result }>()
    api.resetUserPassword.mockReturnValueOnce(pending.promise)
    vm.openReset(vm.users[0])
    vm.resetForm.administratorPassword = 'synthetic-admin'
    const first = vm.handleResetPassword()
    const second = vm.handleResetPassword()
    await flushPromises()
    expect(api.resetUserPassword).toHaveBeenCalledTimes(1)
    expect(vm.resetForm.administratorPassword).toBe('')
    pending.resolve({ data: result })
    await Promise.all([first, second])
    expect(vm.credentialResult).toEqual(result)
  })
  it('撤权再恢复不得交付迟到密码', async () => {
    const { vm } = await setup()
    const pending = deferred<{ data: typeof result }>()
    api.resetUserPassword.mockReturnValueOnce(pending.promise)
    vm.openReset(vm.users[0])
    vm.resetForm.administratorPassword = 'synthetic-admin'
    const task = vm.handleResetPassword()
    await flushPromises()
    user.profile.roleCode = 'DOCTOR'
    user.profile.roleCode = 'ADMIN'
    pending.resolve({ data: result })
    await task
    expect(vm.credentialResult).toBeNull()
    expect(vm.credentialVisible).toBe(false)
    expect(vm.resetForm.administratorPassword).toBe('')
  })
  it('会话切换清理已展示临时凭据及用户列表', async () => {
    const { vm } = await setup()
    vm.openReset(vm.users[0])
    vm.resetForm.administratorPassword = 'synthetic-admin'
    await vm.handleResetPassword()
    expect(vm.credentialResult).toEqual(result)
    user.sessionEpoch++
    expect(vm.credentialResult).toBeNull()
    expect(vm.credentialVisible).toBe(false)
    expect(vm.users).toEqual([])
  })
  it('共享会话已更换但事件未到达时禁止复制', async () => {
    const { vm } = await setup()
    vm.openReset(vm.users[0])
    vm.resetForm.administratorPassword = 'synthetic-admin'
    await vm.handleResetPassword()
    user.sharedSessionIsCurrent = () => false
    vm.copyCredentialSummary()
    expect(copy).not.toHaveBeenCalled()
    expect(vm.credentialResult).toBeNull()
  })
  it('离页后迟到创建响应不显示凭据或刷新列表', async () => {
    const { wrapper, vm } = await setup()
    const pending = deferred<{ data: typeof result }>()
    api.createUser.mockReturnValueOnce(pending.promise)
    vm.openCreate()
    vm.createForm.username = 'synthetic-target'
    vm.createForm.roleCode = 'DOCTOR'
    const task = vm.handleCreate()
    await flushPromises()
    expect(api.createUser).toHaveBeenCalledOnce()
    wrappers.splice(wrappers.indexOf(wrapper), 1)
    wrapper.unmount()
    api.getUsers.mockClear()
    pending.resolve({ data: result })
    await task
    expect(vm.credentialResult).toBeNull()
    expect(api.getUsers).not.toHaveBeenCalled()
  })
  it('列表拒绝清理已展示凭据及敏感输入', async () => {
    const { vm } = await setup()
    vm.openReset(vm.users[0])
    vm.resetForm.administratorPassword = 'synthetic-admin'
    await vm.handleResetPassword()
    api.getUsers.mockRejectedValueOnce({ response: { status: 403 } })
    await vm.loadData()
    expect(vm.credentialResult).toBeNull()
    expect(vm.credentialVisible).toBe(false)
    expect(vm.users).toEqual([])
  })
  it('异步校验期间密码输入改变不得提交未校验快照', async () => {
    const { vm } = await setup()
    vm.openReset(vm.users[0])
    vm.resetForm.administratorPassword = 'synthetic-admin'
    const validation = deferred<boolean>()
    vm.resetFormRef = { validate: () => validation.promise }
    const task = vm.handleResetPassword()
    vm.resetForm.administratorPassword = 'synthetic-changed'
    validation.resolve(true)
    await task
    expect(api.resetUserPassword).not.toHaveBeenCalled()
    expect(vm.resetSaving).toBe(false)
  })
  it.each(['disabled', 'self'])('异步校验期间重置目标变为 %s 时清理密码并停止提交', async (reason) => {
    const { vm } = await setup()
    vm.openReset(vm.users[0])
    vm.resetForm.administratorPassword = 'synthetic-admin'
    const validation = deferred<boolean>()
    vm.resetFormRef = { validate: () => validation.promise }
    const task = vm.handleResetPassword()
    if (reason === 'disabled') {
      api.getUsers.mockResolvedValue({ data: { list: [{ ...row, status: 'disabled' }], total: 1 } })
      await vm.loadData()
    }
    else { user.profile.id = row.id }
    validation.resolve(true)
    await task
    expect(api.resetUserPassword).not.toHaveBeenCalled()
    expect(vm.resetVisible).toBe(false)
    expect(vm.resetForm.administratorPassword).toBe('')
  })

  it('重置后刷新发现目标已禁用，不交付迟到的临时密码', async () => {
    const { vm } = await setup()
    vm.openReset(vm.users[0])
    vm.resetForm.administratorPassword = 'synthetic-admin'
    const pending = deferred<{ data: typeof result }>()
    api.resetUserPassword.mockReturnValueOnce(pending.promise)
    const running = vm.handleResetPassword()
    await flushPromises()
    expect(api.resetUserPassword).toHaveBeenCalledOnce()
    api.getUsers.mockResolvedValue({ data: { list: [{ ...row, status: 'disabled' }], total: 1 } })
    await vm.loadData()
    pending.resolve({ data: result })
    await running
    expect(vm.credentialResult).toBeNull()
    expect(vm.resetVisible).toBe(false)
    expect(vm.resetForm.administratorPassword).toBe('')
  })

  it('创建校验期间角色授权变化时不提交旧选择', async () => {
    const { vm } = await setup()
    vm.openCreate()
    vm.createForm.username = 'synthetic-target'
    vm.createForm.roleCode = 'DOCTOR'
    const validation = deferred<boolean>()
    vm.createFormRef = { validate: () => validation.promise }
    const task = vm.handleCreate()
    api.getRoles.mockResolvedValue({ data: [{ code: 'DOCTOR', permissions: 'record:edit' }] })
    await vm.loadData()
    validation.resolve(true)
    await task
    expect(api.createUser).not.toHaveBeenCalled()
    expect(vm.createForm.roleCode).toBe('')
  })

  it('乱序列表不覆盖当前结果', async () => {
    const { vm } = await setup()
    const pending = deferred<{ data: { list: typeof row[], total: number } }>()
    api.getUsers.mockReturnValueOnce(pending.promise)
    const first = vm.loadData()
    api.getUsers.mockResolvedValueOnce({ data: { list: [{ ...row, id: 9 }], total: 1 } })
    await vm.loadData()
    pending.resolve({ data: { list: [row], total: 1 } })
    await first
    expect(vm.users[0].id).toBe(9)
  })
})

describe('注册审核竞争', () => {
  async function pendingPage(status = 'pending') {
    api.getUsers.mockResolvedValue({ data: { list: [{ ...row, status }], total: 1 } })
    api.getRoles.mockResolvedValue({ data: [{ code: 'DOCTOR', editVersion: 'a' }, { code: 'READER', editVersion: 'b' }] })
    return setup()
  }
  it('校验开始即锁定审核，拒绝不能抢占', async () => {
    const { vm } = await pendingPage()
    vm.openApprove(vm.users[0])
    const validation = deferred<boolean>()
    vm.approveFormRef = { validate: () => validation.promise }
    const task = vm.handleApprove()
    expect(vm.approveSaving).toBe(true)
    await vm.handleReject(vm.users[0])
    expect(prompt).not.toHaveBeenCalled()
    validation.resolve(true)
    await task
    expect(api.approveRegistration).toHaveBeenCalledTimes(1)
  })
  it('异步校验中改变授予角色不提交', async () => {
    const { vm } = await pendingPage()
    vm.openApprove(vm.users[0])
    const validation = deferred<boolean>()
    vm.approveFormRef = { validate: () => validation.promise }
    const task = vm.handleApprove()
    vm.approveForm.roleCode = 'READER'
    validation.resolve(true)
    await task
    expect(api.approveRegistration).not.toHaveBeenCalled()
  })
  it('拒绝原因确认期间刷新到已审核申请不提交', async () => {
    const { vm } = await pendingPage()
    const input = deferred<{ value: string }>()
    prompt.mockReturnValueOnce(input.promise)
    const task = vm.handleReject(vm.users[0])
    api.getUsers.mockResolvedValue({ data: { list: [{ ...row, status: 'active' }], total: 1 } })
    await vm.loadData()
    input.resolve({ value: 'synthetic reason' })
    await task
    expect(api.rejectRegistration).not.toHaveBeenCalled()
  })
  it('恢复窗口中的旧拒绝申请不能覆盖刷新后的状态', async () => {
    const { vm } = await pendingPage('rejected')
    vm.openReopen(vm.users[0])
    api.getUsers.mockResolvedValue({ data: { list: [{ ...row, status: 'pending' }], total: 1 } })
    await vm.loadData()
    await vm.handleReopen()
    expect(api.reopenRegistration).not.toHaveBeenCalled()
  })
  it('409关闭失效审核并重新读取，不自动重试写操作', async () => {
    const { vm } = await pendingPage()
    vm.openApprove(vm.users[0])
    api.approveRegistration.mockRejectedValueOnce({ response: { status: 409 } })
    api.getUsers.mockResolvedValue({ data: { list: [{ ...row, status: 'active' }], total: 1 } })
    await vm.handleApprove()
    expect(api.approveRegistration).toHaveBeenCalledTimes(1)
    expect(vm.registrationVisible).toBe(false)
    expect(vm.users[0].status).toBe('active')
  })
  it('只剩管理员角色时不自动赋予管理员权限', async () => {
    api.getUsers.mockResolvedValue({ data: { list: [{ ...row, status: 'pending' }], total: 1 } })
    api.getRoles.mockResolvedValue({ data: [{ code: 'ADMIN' }] })
    const { vm } = await setup()
    vm.openApprove(vm.users[0])
    expect(vm.approveForm.roleCode).toBe('')
    await vm.handleApprove()
    expect(api.approveRegistration).not.toHaveBeenCalled()
  })
})

describe('账号修改与禁用竞争', () => {
  it('异步编辑校验开始即互斥且改变角色不能提交', async () => {
    const { vm } = await setup()
    vm.openEdit(vm.users[0])
    const validation = deferred<boolean>()
    vm.editFormRef = { validate: () => validation.promise }
    const task = vm.handleSaveEdit()
    expect(vm.editSaving).toBe(true)
    vm.openDisable(vm.users[0])
    expect(vm.disableVisible).toBe(false)
    vm.editForm.roleCode = 'ADMIN'
    validation.resolve(true)
    await task
    expect(api.updateUser).not.toHaveBeenCalled()
  })
  it('刷新后目标已修改时不发送旧编辑', async () => {
    const { vm } = await setup()
    vm.openEdit(vm.users[0])
    api.getUsers.mockResolvedValue({ data: { list: [{ ...row, roleCode: 'READER' }], total: 1 } })
    await vm.loadData()
    await vm.handleSaveEdit()
    expect(api.updateUser).not.toHaveBeenCalled()
    expect(vm.editVisible).toBe(false)
  })
  it('刷新后目标已经禁用时不重复提交', async () => {
    const { vm } = await setup()
    vm.openDisable(vm.users[0])
    api.getUsers.mockResolvedValue({ data: { list: [{ ...row, status: 'disabled' }], total: 1 } })
    await vm.loadData()
    await vm.handleDisable()
    expect(api.disableUser).not.toHaveBeenCalled()
    expect(vm.disableVisible).toBe(false)
  })
  it('禁用确认时重新核对当前账号身份', async () => {
    const { vm } = await setup()
    vm.openDisable(vm.users[0])
    user.profile.id = row.id
    await vm.handleDisable()
    expect(api.disableUser).not.toHaveBeenCalled()
  })
  it('迟到禁用结果不能覆盖刷新后已变化的目标', async () => {
    const { vm } = await setup()
    const pending = deferred<object>()
    api.disableUser.mockReturnValueOnce(pending.promise)
    vm.openDisable(vm.users[0])
    const task = vm.handleDisable()
    api.getUsers.mockResolvedValue({ data: { list: [{ ...row, roleCode: 'READER' }], total: 1 } })
    await vm.loadData()
    pending.resolve({})
    await task
    expect(vm.users[0].status).toBe('active')
    expect(vm.users[0].roleCode).toBe('READER')
  })
  it('关闭禁用确认立即清理目标，不依赖动画结束', async () => {
    const { vm } = await setup()
    vm.openDisable(vm.users[0])
    vm.disableVisible = false
    expect(vm.disableTarget).toBeNull()
  })
  it('账号编辑409关闭过期窗口并刷新而非重复更新', async () => {
    const { vm } = await setup()
    vm.openEdit(vm.users[0])
    api.updateUser.mockRejectedValueOnce({ response: { status: 409 } })
    await vm.handleSaveEdit()
    expect(api.updateUser).toHaveBeenCalledTimes(1)
    expect(vm.editVisible).toBe(false)
    expect(api.getUsers).toHaveBeenCalledTimes(2)
  })
  it.each(['edit', 'disable'] as const)('最后有效管理员保护保留明确原因提示：%s', async (operation) => {
    const { vm } = await setup()
    const failure = { response: { status: 409, data: { meta: { reasonCode: 'LAST_ACTIVE_ADMIN_REQUIRED' } } } }
    if (operation === 'edit') {
      vm.openEdit(vm.users[0])
      api.updateUser.mockRejectedValueOnce(failure)
      await vm.handleSaveEdit()
      expect(vm.editVisible).toBe(false)
      expect(api.updateUser).toHaveBeenCalledTimes(1)
    }
    else {
      vm.openDisable(vm.users[0])
      api.disableUser.mockRejectedValueOnce(failure)
      await vm.handleDisable()
      expect(vm.disableVisible).toBe(false)
      expect(api.disableUser).toHaveBeenCalledTimes(1)
    }
    expect(message.warning).toHaveBeenCalledWith('不能停用或降级最后一个有效管理员')
    expect(vm.users[0].status).toBe('active')
  })
})
