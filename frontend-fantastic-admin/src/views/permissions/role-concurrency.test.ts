import { flushPromises, shallowMount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import Page from './index.vue'

const { getRoles, updateRole, success, error, confirmDanger } = vi.hoisted(() => ({
  confirmDanger: vi.fn(),
  getRoles: vi.fn(),
  updateRole: vi.fn(),
  success: vi.fn(),
  error: vi.fn(),
}))
vi.mock('@/api/modules/user', () => ({ default: { getRoles, updateRole } }))
vi.mock('@/composables/useDangerConfirm', () => ({ confirmDanger }))
const access = vi.hoisted(() => ({ manage: true }))
vi.mock('@/utils/session', () => ({ hasPermission: (key: string) => key === 'role:manage' && access.manage }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => ({ sessionEpoch: 1, isSessionVerified: true }) }))
vi.mock('element-plus', () => ({ ElMessage: { success, error } }))

const initial = { code: 'DOCTOR', name: '医生', description: '原始描述', permissions: 'record:read', sortOrder: 1, editVersion: 'a'.repeat(64) }
const newer = { ...initial, description: '另一管理员的修改', editVersion: 'b'.repeat(64) }

describe('角色编辑前置条件', () => {
  beforeEach(() => {
    access.manage = true
    vi.resetAllMocks()
    confirmDanger.mockResolvedValue(true)
    getRoles.mockResolvedValue({ data: [initial] })
  })

  it('变更角色描述时保留未知历史权限，不把继承项改成直接授权', async () => {
    const role = { ...initial, permissions: 'record:edit,legacy:unlisted' }
    getRoles.mockResolvedValue({ data: [role] })
    updateRole.mockResolvedValue({ data: role })
    const wrapper = shallowMount(Page)
    try {
      await flushPromises()
      const vm = wrapper.vm as any
      vm.startEdit(role)
      vm.editForm.description = '修改说明'
      await vm.saveEdit('DOCTOR')
      expect(updateRole).toHaveBeenCalledExactlyOnceWith('DOCTOR', expect.objectContaining({
        permissions: 'record:edit,legacy:unlisted',
      }))
    }
    finally { wrapper.unmount() }
  })

  it('只读角色不能启动编辑或提交更新', async () => {
    access.manage = false
    const wrapper = shallowMount(Page)
    try {
      await flushPromises()
      const vm = wrapper.vm as any
      vm.startEdit(initial)
      expect(vm.editingCode).toBeNull()
      await vm.saveEdit('DOCTOR')
      expect(updateRole).not.toHaveBeenCalled()
    }
    finally { wrapper.unmount() }
  })

  it('旧版本冲突后保留草稿、禁止自动重复写入，显式放弃并刷新才可重新编辑', async () => {
    const wrapper = shallowMount(Page)
    try {
      await flushPromises()
      const vm = wrapper.vm as any
      vm.startEdit(initial)
      vm.editForm.description = '本地修改'
      updateRole.mockRejectedValueOnce({ response: { status: 409, data: { message: '角色已被其他操作修改，请刷新后重新编辑' } } })
      await vm.saveEdit('DOCTOR')
      expect(updateRole).toHaveBeenCalledExactlyOnceWith('DOCTOR', {
        expectedVersion: initial.editVersion,
        name: initial.name,
        description: '本地修改',
        permissions: 'record:read',
      })
      expect(vm.editingCode).toBe('DOCTOR')
      expect(vm.editForm.description).toBe('本地修改')
      expect(vm.editConflict).toBe(true)
      expect(success).not.toHaveBeenCalled()
      await vm.saveEdit('DOCTOR')
      expect(updateRole).toHaveBeenCalledTimes(1)
      getRoles.mockResolvedValue({ data: [newer] })
      await vm.reloadRoleEdit()
      expect(vm.editingCode).toBeNull()
      vm.startEdit(newer)
      vm.editForm.description = ''
      vm.editForm.permissions = []
      updateRole.mockResolvedValueOnce({ data: newer })
      await vm.saveEdit('DOCTOR')
      expect(updateRole).toHaveBeenLastCalledWith('DOCTOR', {
        expectedVersion: newer.editVersion,
        name: newer.name,
        description: '',
        permissions: '',
      })
      expect(vm.editingCode).toBeNull()
    }
    finally {
      wrapper.unmount()
    }
  })

  it('无编辑版本的角色不能启动写入', async () => {
    const wrapper = shallowMount(Page)
    try {
      await flushPromises()
      const vm = wrapper.vm as any
      vm.startEdit({ ...initial, editVersion: undefined })
      await vm.saveEdit('DOCTOR')
      expect(updateRole).not.toHaveBeenCalled()
      expect(error).toHaveBeenCalled()
    }
    finally {
      wrapper.unmount()
    }
  })
})
