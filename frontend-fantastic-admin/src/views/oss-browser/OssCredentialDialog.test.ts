import { flushPromises, shallowMount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { getOssCredentialStatus, saveOssCredentials } from '@/api/modules/oss-credentials'
import OssCredentialDialog from './OssCredentialDialog.vue'

vi.mock('@/api/modules/backend-restart', () => ({ getBackendRestartStatus: vi.fn().mockResolvedValue({ data: { available: false, bootId: 'test', restarting: false } }), requestBackendRestart: vi.fn() }))
vi.mock('@/api/modules/oss-credentials', () => ({ getOssCredentialStatus: vi.fn(), saveOssCredentials: vi.fn() }))
vi.mock('element-plus', () => ({ ElMessage: { success: vi.fn(), error: vi.fn(), warning: vi.fn() } }))

interface Vm {
  open: () => Promise<void>
  submit: () => Promise<void>
  reset: () => void
  form: { endpoint: string, bucket: string, region: string, accessKeyId: string, accessKeySecret: string, currentPassword: string }
  visible: boolean
}

function setup() {
  const wrapper = shallowMount(OssCredentialDialog, { global: { stubs: ['MrrDialog', 'el-form', 'el-form-item', 'el-input', 'el-alert', 'el-button', 'el-progress'] } })
  return { wrapper, vm: wrapper.vm as unknown as Vm }
}

const target = { endpoint: 'https://oss.example.test', bucket: 'mrr-demo', region: 'cn-hangzhou' }

beforeEach(() => {
  vi.clearAllMocks()
  vi.mocked(getOssCredentialStatus).mockResolvedValue({ data: { enabled: true, saved: false, pendingRestart: false, target, targetLocked: false } })
  vi.mocked(saveOssCredentials).mockResolvedValue({})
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
