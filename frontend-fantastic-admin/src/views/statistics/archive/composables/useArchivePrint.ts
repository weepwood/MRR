import type { Ref } from 'vue'
import type { GalleryImage } from '../types'
import type { PrintPlan } from '../utils/print-document'
import { ElMessage } from 'element-plus'
import { getCurrentScope, onScopeDispose, ref } from 'vue'
import { ARCHIVE_PRINT_MAX_IMAGES } from '@/utils/archive-export-budget'
import { buildPrintDocument, createPrintPlan, defaultPrintSettings, preparePrintImages } from '../utils/print-document'
import { useArchivePdfExport } from './useArchivePdfExport'

export function useArchivePrint(selectedImages?: Readonly<Ref<readonly GalleryImage[]>>) {
  const printing = ref(false)
  let disposed = false
  let stopWaiting: (() => void) | undefined
  let cleanupPrint: (() => void) | undefined

  function waitForImages(doc: Document, expectedCount: number): Promise<void> {
    return new Promise((resolve, reject) => {
      const images = Array.from(doc.images)
      const listeners: Array<() => void> = []
      let remaining = images.filter(image => !image.complete).length
      let settled = false
      let timer: ReturnType<typeof setTimeout> | undefined
      const finish = (error?: Error) => {
        if (settled) { return }
        settled = true
        clearTimeout(timer)
        listeners.forEach(remove => remove())
        stopWaiting = undefined
        if (error) { reject(error) }
        else { resolve() }
      }
      const failed = () => finish(new Error('影像未完整加载'))
      stopWaiting = () => finish(new DOMException('打印已取消', 'AbortError'))
      timer = setTimeout(failed, 5000)
      if (!images.length || images.length !== expectedCount) { failed(); return }
      for (const image of images) {
        if (image.complete) {
          if (image.naturalWidth <= 0) { failed(); return }
          continue
        }
        const loaded = () => {
          if (image.naturalWidth <= 0) { failed(); return }
          remaining--
          if (remaining === 0) { finish() }
        }
        image.addEventListener('load', loaded, { once: true })
        image.addEventListener('error', failed, { once: true })
        listeners.push(() => {
          image.removeEventListener('load', loaded)
          image.removeEventListener('error', failed)
        })
      }
      if (remaining === 0) { finish() }
    })
  }

  async function printSelected(images: GalleryImage[], confirmedPlan?: PrintPlan, stillAllowed: () => boolean = () => true): Promise<void> {
    if (disposed || printing.value || cleanupPrint || !stillAllowed()) { return }
    if (!images.length) {
      ElMessage.warning('请先选择要打印的影像')
      return
    }
    if (images.length > ARCHIVE_PRINT_MAX_IMAGES) {
      ElMessage.warning(`单次最多打印 ${ARCHIVE_PRINT_MAX_IMAGES} 张影像，请减少选页并分批打印`)
      return
    }
    if (images.some(image => !image.imageUrl?.trim())) {
      ElMessage.warning('部分影像缺少访问地址，请刷新后重试')
      return
    }
    let release: (() => void) | undefined
    printing.value = true
    try {
      const iframe = document.createElement('iframe')
      iframe.style.cssText = 'position:fixed;right:0;bottom:0;width:0;height:0;border:0;'
      let cleanupTimer: ReturnType<typeof setTimeout> | undefined
      let win: Window | null = null
      let restoreTitle: (() => void) | undefined
      const cleanup = () => {
        if (cleanupPrint !== cleanup) { return }
        clearTimeout(cleanupTimer)
        stopWaiting?.()
        restoreTitle?.()
        win?.removeEventListener('afterprint', cleanup)
        iframe.remove()
        cleanupPrint = undefined
        printing.value = false
      }
      release = cleanup
      cleanupPrint = cleanup
      document.body.appendChild(iframe)
      win = iframe.contentWindow
      const doc = win?.document
      if (!win || !doc) { throw new Error('无法创建打印窗口') }
      doc.open()
      // Revalidate the exact confirmed snapshot; never read a mutable selection
      // after waiting for images. Preserve the original direct-call defaults.
      const plan = confirmedPlan
        ? createPrintPlan(images, confirmedPlan.settings, confirmedPlan.securityMark, confirmedPlan.securityOpacity, confirmedPlan.filename)
        : createPrintPlan(images, { ...defaultPrintSettings(), margins: { top: 0, bottom: 0, left: 0, right: 0 }, pageNumbers: false, borderEnabled: false })
      doc.write(buildPrintDocument(plan))
      doc.close()
      await waitForImages(doc, plan.images.length)
      if (disposed || !stillAllowed() || !iframe.isConnected) { cleanup(); return }
      preparePrintImages(doc, plan)
      win.addEventListener('afterprint', cleanup, { once: true })
      win.focus()
      // Some native Save-as-PDF dialogs use the top-level title instead
      // of the iframe title. Set it only at the native boundary and restore
      // on every cleanup path, without overriding a later route title.
      if (confirmedPlan) {
        const previous = document.title
        document.title = plan.filename
        restoreTitle = () => {
          if (document.title === plan.filename) { document.title = previous }
          restoreTitle = undefined
        }
      }
      try { win.print() }
      finally { restoreTitle?.() }
      // 保留原有打印返回后的2秒兜底；afterprint/离页/异常会提前清理。
      if (iframe.isConnected) { cleanupTimer = setTimeout(cleanup, 2000) }
    }
    catch (error) {
      if (release) { release() }
      else { printing.value = false }
      if (!disposed && stillAllowed() && !(error instanceof DOMException && error.name === 'AbortError')) { ElMessage.error('影像未完整加载或打印未完成，请重试或减少选页分批打印') }
    }
  }

  if (getCurrentScope()) {
    onScopeDispose(() => {
      disposed = true
      cleanupPrint?.()
    })
  }
  return {
    printing,
    printSelected,
    cancelPrint: () => cleanupPrint?.(),
    ...useArchivePdfExport(selectedImages),
  }
}
