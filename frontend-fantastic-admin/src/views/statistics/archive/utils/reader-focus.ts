import { nextTick } from 'vue'

function isVisible(element: HTMLElement) {
  return element.getClientRects().length > 0 && getComputedStyle(element).visibility !== 'hidden'
}

/**
 * Return pointer-driven reading actions to the reader, not to document.body.
 * Keyboard and assistive-technology activation (click detail=0) retain focus.
 */
export function focusReadingSurface(reader: HTMLElement) {
  if (!reader.hasAttribute('data-mrr-reader-handoff')) {
    reader.setAttribute('data-mrr-reader-handoff', '')
    reader.addEventListener('blur', () => reader.removeAttribute('data-mrr-reader-handoff'), { once: true })
  }
  reader.focus({ preventScroll: true })
  if (document.activeElement !== reader) { reader.removeAttribute('data-mrr-reader-handoff') }
}

export function restoreReaderFocusAfterPointer(event: MouseEvent, controlClick = false) {
  if ((!controlClick && event.detail <= 0) || !(event.currentTarget instanceof HTMLElement)) {
    return
  }
  const source = event.currentTarget
  const fullscreen = source.closest<HTMLElement>('.el-image-viewer__wrapper')
  const owner = source.closest('.archive-page') || (fullscreen ? document.querySelector('.archive-page') : null)
  if (!owner) { return }

  void nextTick(() => {
    if (!owner.isConnected) { return }
    const active = document.activeElement
    // Never steal focus from a newly opened input, menu, or dialog.
    if (active && active !== document.body && !source.contains(active)) { return }
    if (Array.from(document.querySelectorAll<HTMLElement>('.el-dialog, .el-message-box')).some(isVisible)) { return }
    const viewer = fullscreen?.isConnected && isVisible(fullscreen) ? fullscreen : Array.from(document.querySelectorAll<HTMLElement>('.el-image-viewer__wrapper')).find(isVisible)
    const reader = viewer || owner.querySelector<HTMLElement>('.preview-panel, .archive-wall')
    if (reader && isVisible(reader)) {
      // The active image already indicates reading position. Mark only this
      // pointer handoff; subsequent keyboard navigation must not draw a UA ring
      // around the whole workspace. Clear the marker when focus leaves.
      focusReadingSurface(reader)
    }
  })
}
