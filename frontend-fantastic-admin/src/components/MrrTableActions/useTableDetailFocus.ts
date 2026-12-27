import type { Ref } from 'vue'
import { onDeactivated, onScopeDispose, watch } from 'vue'

/** 只用于每行只有一个详情操作的表格。行操作组件须以记录标识作 key，避免复用到另一条记录。 */
export function useTableDetailFocus(visible: Readonly<Ref<boolean>>, canReturn: () => boolean) {
  let origin: { button: HTMLButtonElement, group: HTMLElement } | undefined
  let frame: number | undefined

  function clear() {
    origin = undefined
    if (frame !== undefined) { cancelAnimationFrame(frame) }
    frame = undefined
  }

  watch(visible, (open) => {
    if (!open) { return }
    clear()
    const button = document.activeElement
    if (!(button instanceof HTMLButtonElement)) { return }
    const group = button.closest<HTMLElement>('.mrr-table-actions')
    if (group) { origin = { button, group } }
  }, { flush: 'sync' })
  onDeactivated(clear)
  onScopeDispose(clear)

  function restore() {
    const source = origin
    clear()
    // 原按钮仍在时由 Element Plus 还焦。只在断点切换替换了按钮时补位。
    if (!source || source.button.isConnected) { return }
    frame = requestAnimationFrame(() => {
      frame = undefined
      if (visible.value || !canReturn() || !source.group.isConnected) { return }
      const active = document.activeElement
      if (active && active !== document.body && active !== document.documentElement) {
        // Chrome 可能在这一帧之后才从已隐藏的弹窗移出焦点。保留用户切换到的新控件或新弹窗。
        const dialog = active.closest('.mrr-dialog-shell')
        if (!dialog || dialog.getClientRects().length) { return }
      }
      const buttons = source.group.querySelectorAll<HTMLButtonElement>('button.mrr-table-actions__button')
      if (buttons.length === 1 && !buttons[0].disabled) { buttons[0].focus() }
    })
  }

  return { restore, clear }
}
