import { flushPromises, shallowMount } from '@vue/test-utils'
import { ElMessage } from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import { getBackendRestartStatus, requestBackendRestart } from '@/api/modules/backend-restart'
import { getOssCredentialStatus, saveOssCredentials } from '@/api/modules/oss-credentials'
import OssCredentialDialog from './OssCredentialDialog.vue'

const session = vi.hoisted(() => ({ user: { sessionEpoch: 0 } }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => session.user }))
vi.mock('@/api/modules/backend-restart', () => ({ getBackendRestartStatus: vi.fn().mockResolvedValue({ data: { available: false, bootId: 'test', restarting: false } }), requestBackendRestart: vi.fn() }))
vi.mock('@/api/modules/oss-credentials', () => ({ getOssCredentialStatus: vi.fn(), saveOssCredentials: vi.fn() }))
vi.mock('element-plus', () => ({ ElMessage: { success: vi.fn(), error: vi.fn(), warning: vi.fn() } }))

interface Vm {
  open: () => Promise<void>
  submit: () => Promise<void>
  reset: () => void
  form: { endpoint: string, bucket: string, region: string, accessKeyId: string, accessKeySecret: string, currentPassword: string }
  visible: boolean
  close: () => void
  restart: () => Promise<void>
  restartAvailable: boolean
  restartPhase: string
  restartPassword: string
  saving: boolean
}

function setup() {
  const wrapper = shallowMount(OssCredentialDialog, { global: { stubs: ['MrrDialog', 'el-form', 'el-form-item', 'el-input', 'el-alert', 'el-button', 'el-progress'] } })
  return { wrapper, vm: wrapper.vm as unknown as Vm }
}

const target = { endpoint: 'https://oss.example.test', bucket: 'mrr-demo', region: 'cn-hangzhou' }

beforeEach(() => {
  session.user = reactive({ sessionEpoch: 1 })
  vi.clearAllMocks()
  vi.mocked(getOssCredentialStatus).mockResolvedValue({ data: { enabled: true, saved: false, pendingRestart: false, target, targetLocked: false } })
  vi.mocked(saveOssCredentials).mockResolvedValue({})
})

afterEach(() => {
  vi.useRealTimers()
})

describe('oSS 凭据管理', () => {
  it('提交成功后清空密钥和再次验证口令，不回显已保存凭据', async () => {
    const { wrapper, vm } = setup()
    await vm.open()
    vm.form.accessKeyId = 'synthetic-id'
    vm.form.accessKeySecret = 'synthetic-secret'
    vm.form.currentPassword = 'synthetic-password'
    await vm.submit()
    expect(saveOssCredentials).toHaveBeenCalledWith({ ...target, pathStyleAccess: true, accessKeyId: 'synthetic-id', accessKeySecret: 'synthetic-secret', currentPassword: 'synthetic-password' })
    expect(vm.form).toEqual({ ...target, pathStyleAccess: true, accessKeyId: '', accessKeySecret: '', currentPassword: '' })
    for (const value of ['synthetic-secret', 'synthetic-id', 'synthetic-password']) {
      expect(wrapper.text()).not.toContain(value)
    }
    wrapper.unmount()
  })

  it('失败后也清空敏感输入，不把错误对象中的请求内容显示出来', async () => {
    vi.mocked(saveOssCredentials).mockRejectedValueOnce(new Error('synthetic-secret'))
    const { wrapper, vm } = setup()
    await vm.open()
    Object.assign(vm.form, { accessKeyId: 'synthetic-id', accessKeySecret: 'synthetic-secret', currentPassword: 'synthetic-password' })
    await vm.submit()
    await flushPromises()
    expect(vm.form).toEqual({ ...target, pathStyleAccess: true, accessKeyId: '', accessKeySecret: '', currentPassword: '' })
    expect(wrapper.text()).not.toContain('synthetic-secret')
    wrapper.unmount()
  })
})

it('切换会话时关闭弹窗并清除输入', async () => {
  const { vm, wrapper } = setup()
  try {
    await vm.open()
    vm.form.accessKeySecret = 'synthetic-secret'
    vm.restartPassword = 'synthetic-password'
    session.user.sessionEpoch++
    await flushPromises()
    expect(vm.visible).toBe(false)
    expect(vm.restartPassword).toBe('')
    expect(vm.form.accessKeySecret).toBe('')
  }
  finally { wrapper.unmount() }
})

it('关闭重开后旧保存失败不得清空新输入或弹出旧错误', async () => {
  const { vm, wrapper } = setup()
  let fail!: () => void
  vi.mocked(saveOssCredentials).mockImplementationOnce(() => new Promise((_, reject) => {
    fail = () => reject(new Error('offline'))
  }))
  try {
    await vm.open()
    Object.assign(vm.form, { accessKeyId: 'synthetic-id', accessKeySecret: 'synthetic-secret', currentPassword: 'synthetic-password' })
    const pending = vm.submit()
    vm.close()
    await vm.open()
    vm.form.accessKeySecret = 'synthetic-next'
    fail()
    await pending
    expect(vm.form.accessKeySecret).toBe('synthetic-next')
    expect(vm.saving).toBe(false)
    expect(ElMessage.error).not.toHaveBeenCalled()
  }
  finally { wrapper.unmount() }
})

it.each([
  { enabled: true, saved: false, pendingRestart: false },
  { enabled: true, saved: true },
  { enabled: true, pendingRestart: false },
  { enabled: false, saved: true, pendingRestart: false },
  { enabled: true, saved: true, pendingRestart: true },
])('服务重启后不能将未保存或不完整回执报告为生效 %#', async (receipt) => {
  vi.useFakeTimers()
  const { vm, wrapper } = setup()
  const before = { data: { available: true, databaseCheck: 'IDLE', restarting: false, bootId: 'before' } }
  vi.mocked(getBackendRestartStatus).mockResolvedValueOnce(before).mockResolvedValueOnce(before).mockResolvedValueOnce({ data: { ...before.data, bootId: 'after' } })
  vi.mocked(getOssCredentialStatus).mockResolvedValueOnce({ data: { enabled: true, saved: true, pendingRestart: true } }).mockResolvedValueOnce({ data: receipt } as Awaited<ReturnType<typeof getOssCredentialStatus>>)
  try {
    await vm.open()
    vm.restartPhase = 'confirm'
    vm.restartPassword = 'synthetic-password'
    const pending = vm.restart()
    await vi.advanceTimersByTimeAsync(2001)
    await pending
    expect(requestBackendRestart).toHaveBeenCalledTimes(1)
    expect(ElMessage.success).not.toHaveBeenCalled()
    expect(vm.restartPhase).toBe('timeout')
    expect(vm.restartPassword).toBe('')
  }
  finally { wrapper.unmount() }
})

it('重启预检期间切换会话不能派发重启或清空新会话的输入', async () => {
  const { vm, wrapper } = setup()
  const before = { data: { available: true, databaseCheck: 'IDLE', restarting: false, bootId: 'before' } }
  let release!: () => void
  vi.mocked(getBackendRestartStatus).mockResolvedValueOnce(before).mockImplementationOnce(() => new Promise((resolve) => {
    release = () => resolve(before)
  }))
  vi.mocked(getOssCredentialStatus).mockResolvedValueOnce({ data: { enabled: true, saved: true, pendingRestart: true } })
  try {
    await vm.open()
    vm.restartPhase = 'confirm'
    vm.restartPassword = 'synthetic-password'
    const pending = vm.restart()
    session.user.sessionEpoch++
    await vm.open()
    vm.form.accessKeyId = 'synthetic-next'
    release()
    await pending
    expect(requestBackendRestart).not.toHaveBeenCalled()
    expect(vm.form.accessKeyId).toBe('synthetic-next')
    expect(vm.restartPassword).toBe('')
    expect(vm.restartPhase).toBe('idle')
  }
  finally { wrapper.unmount() }
})

it.each(['PREFLIGHT', 'RUNNING', 'CANCELLING', 'UNKNOWN', undefined])('确认时一键检查状态为 %s 时拦截重启并清空密码', async (databaseCheck) => {
  const { vm, wrapper } = setup()
  const service = { available: true, restarting: false, bootId: 'before' }
  vi.mocked(getBackendRestartStatus)
    .mockResolvedValueOnce({ data: { ...service, databaseCheck: 'IDLE' } })
    .mockResolvedValueOnce({ data: { ...service, databaseCheck } })
  vi.mocked(getOssCredentialStatus).mockResolvedValueOnce({ data: { enabled: true, saved: true, pendingRestart: true } })
  try {
    await vm.open()
    expect(vm.restartAvailable).toBe(true)
    vm.restartPhase = 'confirm'
    vm.restartPassword = 'synthetic-password'
    await vm.restart()
    expect(requestBackendRestart).not.toHaveBeenCalled()
    expect(vm.restartAvailable).toBe(false)
    expect(vm.restartPassword).toBe('')
  }
  finally { wrapper.unmount() }
})
