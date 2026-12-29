import { useEventListener } from '@vueuse/core'
import { archiveAccessMode } from '@/utils/archive-access-mode'

// 全屏影像挂在 body 下。仅在外部阅读期间限制原生图片操作，不干扰输入框和工具栏排序。
const media = '.archive-page img, .archive-page canvas, .el-image-viewer__wrapper img, .el-image-viewer__wrapper canvas'
const surface = '.thumb-media, .archive-wall-image-stage, .long-image-viewport, .long-image-map, .el-image-viewer__canvas'

export function useExternalReaderProtection(exit: () => void) {
  function protectImage(event: Event) {
    if (archiveAccessMode.value === 'internal' || !(event.target instanceof Element)) { return }
    if (event.target.closest(media) || event.target.closest(surface)) { event.preventDefault() }
  }

  useEventListener(document, 'contextmenu', protectImage, true)
  useEventListener(document, 'dragstart', protectImage, true)
  useEventListener(document, 'copy', (event) => {
    if (archiveAccessMode.value === 'internal') { return }
    protectImage(event)
    const selection = document.getSelection()
    if (!selection || selection.isCollapsed || event.defaultPrevented) { return }
    // 全选后复制时，事件目标可能是 body。
    for (const node of document.querySelectorAll(media)) {
      if (selection.containsNode(node, true)) {
        event.preventDefault()
        return
      }
    }
  }, true)

  useEventListener(window, 'keydown', (event) => {
    if (archiveAccessMode.value === 'internal' || event.isComposing || event.defaultPrevented) { return }
    if (event.ctrlKey || event.metaKey) {
      if (['s', 'p'].includes(event.key.toLowerCase())) { event.preventDefault() }
      return
    }
    if (archiveAccessMode.value === 'external-ticket' && event.altKey && event.shiftKey && event.code === 'KeyX' && !event.repeat) {
      event.preventDefault()
      exit()
    }
  }, true)
}
