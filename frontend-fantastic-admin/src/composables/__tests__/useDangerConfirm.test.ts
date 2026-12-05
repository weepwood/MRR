import { beforeEach, describe, expect, it, vi } from 'vitest'
import { ActionDialogCancelled } from '@/ui/components/ActionDialog'
import { confirmCritical, confirmDanger } from '../useDangerConfirm'

const { confirm, prompt } = vi.hoisted(() => ({ confirm: vi.fn(), prompt: vi.fn() }))
vi.mock('@/ui/components/ActionDialog', () => ({
  actionDialog: { confirm, prompt },
  ActionDialogCancelled: class ActionDialogCancelled extends Error {},
}))

beforeEach(() => {
  confirm.mockReset()
  prompt.mockReset()
})

describe('confirmDanger（危险级）', () => {
  it('确认后返回 true，并以 warning + danger 按钮弹出且透传 details', async () => {
    confirm.mockResolvedValue(undefined)
    const details = [{ label: '权限数量', before: '3 项', after: '5 项' }]
    await expect(confirmDanger('保存后重新登录生效', '确认保存权限变更', {
      confirmButtonText: '确认保存',
      details,
      detailsCaption: '共 1 项修改',
    })).resolves.toBe(true)
    expect(confirm).toHaveBeenCalledExactlyOnceWith('保存后重新登录生效', '确认保存权限变更', expect.objectContaining({
      type: 'warning',
      confirmButtonType: 'danger',
      confirmButtonText: '确认保存',
      closeOnClickModal: false,
      details,
      detailsCaption: '共 1 项修改',
    }))
  })

  it('用户取消返回 false，不抛异常', async () => {
    confirm.mockRejectedValue(new ActionDialogCancelled('弹窗操作已取消'))
    await expect(confirmDanger('删除后不可恢复', '确认删除？')).resolves.toBe(false)
  })
})

describe('confirmCritical（关键级）', () => {
  it('输入关键词正确返回 true', async () => {
    prompt.mockResolvedValue({ value: '确认' })
    await expect(confirmCritical('将删除全部 12 条记录', '确认批量删除', { keyword: '确认' })).resolves.toBe(true)
    expect(prompt).toHaveBeenCalledExactlyOnceWith('将删除全部 12 条记录', '确认批量删除', expect.objectContaining({
      type: 'warning',
      confirmButtonType: 'danger',
      closeOnClickModal: false,
    }))
  })

  it('validator 拒绝错误关键词并给出错误文案，放行正确关键词', async () => {
    prompt.mockResolvedValue({ value: '病案组 A' })
    await confirmCritical('将删除病案组 A 的全部记录', '确认删除', { keyword: '病案组 A' })
    const options = prompt.mock.calls[0][2] as { inputValidator: (value: string) => true | string }
    expect(options.inputValidator('病案组 B')).toBe('输入不一致，请输入「病案组 A」后继续')
    expect(options.inputValidator('')).toBe('输入不一致，请输入「病案组 A」后继续')
    expect(options.inputValidator('病案组 A')).toBe(true)
  })

  it('用户取消返回 false，不抛异常', async () => {
    prompt.mockRejectedValue(new ActionDialogCancelled('弹窗操作已取消'))
    await expect(confirmCritical('不可逆操作', '确认执行', { keyword: '确认' })).resolves.toBe(false)
  })
})
