import type { DialogDetail } from '@/ui/components/ActionDialog'
import { actionDialog, ActionDialogCancelled } from '@/ui/components/ActionDialog'

/**
 * 危险操作二次确认的分级封装，统一走自研 `actionDialog`（层级在影像查看器之上，
 * 不要改用 ElMessageBox，也不要再造第二套弹窗）。
 *
 * 分级策略：
 * - 危险级 `confirmDanger`：单次、影响明确的操作（删除单条记录、保存权限变更等）。
 *   只需看清文案/变更清单后点确认，点错代价可控。
 * - 关键级 `confirmCritical`：不可逆、批量或全量影响的操作（批量删除、权限全量变更等）。
 *   必须手动输入指定关键词才放行，避免习惯性连点确认。
 *
 * 两个函数都把用户取消（ActionDialogCancelled）统一成 `false`，不抛异常；
 * 调用方只需 `if (!await confirmDanger(...)) return`。
 */

export interface DangerConfirmOptions {
  confirmButtonText?: string
  cancelButtonText?: string
  /** 变更清单，透传给 ActionDialog 的 details 区域。 */
  details?: DialogDetail[]
  detailsCaption?: string
}

export interface CriticalConfirmOptions extends DangerConfirmOptions {
  /** 放行关键词：用户必须原样输入（如「确认」、对象名或数量文案中给定的词）。 */
  keyword: string
}

export async function confirmDanger(
  message: string,
  title: string,
  options: DangerConfirmOptions = {},
): Promise<boolean> {
  try {
    await actionDialog.confirm(message, title, {
      type: 'warning',
      confirmButtonType: 'danger',
      confirmButtonText: options.confirmButtonText ?? '确认',
      cancelButtonText: options.cancelButtonText ?? '取消',
      details: options.details,
      detailsCaption: options.detailsCaption,
      closeOnClickModal: false,
    })
    return true
  }
  catch (error) {
    if (error instanceof ActionDialogCancelled) { return false }
    throw error
  }
}

export async function confirmCritical(
  message: string,
  title: string,
  options: CriticalConfirmOptions,
): Promise<boolean> {
  const { keyword, ...rest } = options
  try {
    const { value } = await actionDialog.prompt(message, title, {
      type: 'warning',
      confirmButtonType: 'danger',
      confirmButtonText: rest.confirmButtonText ?? '确认执行',
      cancelButtonText: rest.cancelButtonText ?? '取消',
      details: rest.details,
      detailsCaption: rest.detailsCaption,
      closeOnClickModal: false,
      inputPlaceholder: `请输入「${keyword}」`,
      inputValidator: (input: string) =>
        input.trim() === keyword ? true : `输入不一致，请输入「${keyword}」后继续`,
    })
    // 真实弹窗里 validator 已拦截错误输入；这里再核对一次，防止绕过校验的返回值被放行。
    return value.trim() === keyword
  }
  catch (error) {
    if (error instanceof ActionDialogCancelled) { return false }
    throw error
  }
}

export function useDangerConfirm() {
  return { confirmDanger, confirmCritical }
}
