// WebKit 点击按钮时不一定聚焦。打开弹窗或抽屉前交接真实触发点，关闭继续由 Element Plus 恢复焦点。
export function focusOverlayTrigger(event: MouseEvent) {
  if (event.currentTarget instanceof HTMLElement) {
    event.currentTarget.focus({ preventScroll: true })
  }
}
