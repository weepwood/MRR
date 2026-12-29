import type { AuthRole } from '@/api/types'
import { flushPromises, shallowMount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import Page from './index.vue'

/**
 * 挂载方式：shallowMount 自动 stub 全部子组件（含 Element Plus 与 Mrr 组件），
 * 只驱动页面 script-setup 暴露的状态与 saveEdit 流程，参考 archive-boxes 的页面测试。
 * useDangerConfirm 被 mock，因此本文件只验证「确认结果如何影响保存」，不重复测弹窗本身。
 */
const { getRoles, updateRole, confirmDanger, success, error } = vi.hoisted(() => ({
  getRoles: vi.fn(),
  updateRole: vi.fn(),
  confirmDanger: vi.fn(),
  success: vi.fn(),
  error: vi.fn(),
}))
vi.mock('@/api/modules/user', () => ({ default: { getRoles, updateRole } }))
vi.mock('@/composables/useDangerConfirm', () => ({ confirmDanger }))
const session = vi.hoisted(() => ({ sessionEpoch: 1, isSessionVerified: true, sharedSessionIsCurrent: () => true }))
vi.mock('@/utils/session', () => ({ hasPermission: (key: string) => key === 'role:manage' || key === 'role:read' }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => session }))
vi.mock('element-plus', () => ({ ElMessage: { success, error } }))

interface State {
  loadPermissions: () => Promise<void>
  roles: AuthRole[]
  editingCode: string | null
  saving: boolean
  togglePermission: (key: string) => void
  editForm: { name: string, description: string, permissions: string[] }
  startEdit: (role: AuthRole) => void
  saveEdit: (code: string) => Promise<void>
}

const role: AuthRole = {
  code: 'DOCTOR',
  name: '医生',
  description: '临床医生',
  permissions: 'record:read',
  sortOrder: 1,
  editVersion: 'a'.repeat(64),
}

const wrappers: ReturnType<typeof shallowMount>[] = []
async function setup() {
  const wrapper = shallowMount(Page)
  wrappers.push(wrapper)
  await flushPromises()
  return wrapper.vm as unknown as State
}

beforeEach(() => {
  getRoles.mockReset().mockResolvedValue({ data: [role] })
  updateRole.mockReset().mockResolvedValue({ data: role })
  confirmDanger.mockReset()
  session.sharedSessionIsCurrent = () => true
  session.sessionEpoch = 1
  session.isSessionVerified = true
  success.mockClear()
  error.mockClear()
})
afterEach(() => {
  wrappers.splice(0).forEach(wrapper => wrapper.unmount())
})

describe('permissions saveEdit 二次确认', () => {
  it('草稿不可被切换角色覆盖，继承项锁定并保留目录外代码', async () => {
    const state = await setup()
    state.startEdit({ ...role, permissions: 'record:read,custom:legacy' })
    state.togglePermission('record:download')
    state.togglePermission('record:read')
    state.startEdit({ ...role, code: 'OTHER' })
    expect(state.editingCode).toBe('DOCTOR')
    expect(updateRole).not.toHaveBeenCalled()
    confirmDanger.mockResolvedValue(true)
    await state.saveEdit('DOCTOR')
    expect(confirmDanger.mock.calls[0][2].details).toContainEqual({
      label: '取消直接授权',
      before: '病案查看',
      after: '病案查看（转为继承）',
    })
    expect(updateRole).toHaveBeenCalledExactlyOnceWith('DOCTOR', expect.objectContaining({ permissions: 'custom:legacy,record:download' }))
  })

  it('取消确认时不调用 updateRole，并保持编辑态', async () => {
    confirmDanger.mockResolvedValue(false)
    const state = await setup()
    state.startEdit(role)
    state.editForm.name = '主治医生'
    await state.saveEdit('DOCTOR')
    expect(confirmDanger).toHaveBeenCalledExactlyOnceWith(
      expect.stringContaining('更新角色'),
      '确认保存权限变更',
      expect.objectContaining({ confirmButtonText: '确认保存' }),
    )
    expect(updateRole).not.toHaveBeenCalled()
    expect(state.editingCode).toBe('DOCTOR')
    expect(state.saving).toBe(false)
  })

  it('确认后正常调用 updateRole 并退出编辑态', async () => {
    confirmDanger.mockResolvedValue(true)
    const state = await setup()
    state.startEdit(role)
    await state.saveEdit('DOCTOR')
    expect(updateRole).toHaveBeenCalledExactlyOnceWith('DOCTOR', {
      expectedVersion: role.editVersion,
      name: '医生',
      description: '临床医生',
      permissions: 'record:read',
    })
    expect(success).toHaveBeenCalledWith('角色更新成功')
    expect(state.editingCode).toBeNull()
    expect(state.saving).toBe(false)
  })

  it('清空全部权限和描述时显式发送空字符串，而非省略字段', async () => {
    confirmDanger.mockResolvedValue(true)
    const state = await setup()
    state.startEdit(role)
    state.editForm.description = ''
    state.editForm.permissions = []
    await state.saveEdit('DOCTOR')
    expect(updateRole).toHaveBeenCalledExactlyOnceWith('DOCTOR', {
      expectedVersion: role.editVersion,
      name: '医生',
      description: '',
      permissions: '',
    })
  })

  it('确认弹窗的 details 含角色名称变更与权限数量 before→after', async () => {
    confirmDanger.mockResolvedValue(false)
    const state = await setup()
    state.startEdit(role)
    state.editForm.name = '主治医生'
    state.editForm.permissions = ['record:read', 'record:download']
    await state.saveEdit('DOCTOR')
    const options = confirmDanger.mock.calls[0][2] as { details: { label: string, before?: string, after: string }[] }
    expect(options.details).toEqual(expect.arrayContaining([
      { label: '角色名称', before: '医生', after: '主治医生' },
      // record:download 继承 record:read，展开后仍为 2 项。
      { label: '权限数量', before: '1 项', after: '2 项' },
    ]))
  })
  it('确认期间表单变化或会话更换不会发送旧确认的请求', async () => {
    let resolve!: (value: boolean) => void
    confirmDanger.mockImplementation(() => new Promise<boolean>((done) => { resolve = done }))
    const state = await setup()
    state.startEdit(role)
    const first = state.saveEdit('DOCTOR')
    state.editForm.permissions.push('record:download')
    resolve(true)
    await first
    expect(updateRole).not.toHaveBeenCalled()
    const second = state.saveEdit('DOCTOR')
    session.sessionEpoch++
    resolve(true)
    await second
    expect(updateRole).not.toHaveBeenCalled()
  })

  it('并发点击保存仅产生一个确认，取消后不写入', async () => {
    let resolve!: (value: boolean) => void
    confirmDanger.mockImplementation(() => new Promise<boolean>((done) => { resolve = done }))
    const state = await setup()
    state.startEdit(role)
    const first = state.saveEdit('DOCTOR')
    await state.saveEdit('DOCTOR')
    expect(confirmDanger).toHaveBeenCalledTimes(1)
    resolve(false)
    await first
    expect(updateRole).not.toHaveBeenCalled()
  })

  it('共享账号在确认期间切换后不得提交角色修改', async () => {
    const state = await setup()
    state.startEdit(role)
    state.editForm.name = 'changed'
    confirmDanger.mockImplementationOnce(async () => {
      session.sharedSessionIsCurrent = () => false
      return true
    })
    await state.saveEdit('DOCTOR')
    expect(updateRole).not.toHaveBeenCalled()
  })

  it('读取被拒后撤销编辑并清空角色草稿', async () => {
    const state = await setup()
    state.startEdit(role)
    state.editForm.name = 'sensitive'
    getRoles.mockRejectedValueOnce({ response: { status: 403 } })
    await state.loadPermissions()
    expect(state.editingCode).toBeNull()
    expect(state.editForm.name).toBe('')
    expect(state.roles).toEqual([])
  })
})
