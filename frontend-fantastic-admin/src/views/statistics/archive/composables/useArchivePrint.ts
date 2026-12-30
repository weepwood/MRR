import type { Ref } from 'vue'
import type { GalleryImage } from '../types'
import type { PrintPlan } from '../utils/print-document'
import { ElMessage } from 'element-plus'
import { getCurrentScope, onScopeDispose, ref, shallowRef } from 'vue'
import { ARCHIVE_PRINT_MAX_IMAGES } from '@/utils/archive-export-budget'
import { buildPrintDocument, createPrintPlan, defaultPrintSettings, preparePrintImages } from '../utils/print-document'
import { useArchivePdfExport } from './useArchivePdfExport'

export interface PrintPreparation {
  state: 'waiting' | 'timeout' | 'failed' | 'mismatch'
  ready: number
  total: number
  index: number | null
}

export function useArchivePrint(selectedImages?: Readonly<Ref<readonly GalleryImage[]>>) {
  const printing = ref(false)
  const printPreparation = shallowRef<PrintPreparation | null>(null)
  let disposed = false
  let stopWaiting: (() => void) | undefined
  let cleanupPrint: (() => void) | undefined

  function waitForImages(images: HTMLImageElement[], expectedCount: number): Promise<void> {
    return new Promise((resolve, reject) => {
      if (images.length !== expectedCount || !images.length) {
        printPreparation.value = { state: 'mismatch', ready: 0, total: expectedCount, index: null }
        reject(new Error('打印清单数量不符'))
        return
      }
      const waiting = new Set<number>()
      const listeners: Array<() => void> = []
      let settled = false
      let progressFrame: number | undefined
      let timer: ReturnType<typeof setTimeout> | undefined
      const finish = (error?: Error) => {
        if (settled) { return }
        settled = true
        clearTimeout(timer)
        if (progressFrame !== undefined) { cancelAnimationFrame(progressFrame) }
        listeners.forEach(remove => remove())
        stopWaiting = undefined
        if (error) { reject(error) }
        else { resolve() }
      }
      const report = (state: 'waiting' | 'timeout' | 'failed', index: number) => {
        printPreparation.value = { state, index, ready: expectedCount - waiting.size, total: expectedCount }
      }
      const fail = (index: number) => {
        if (!waiting.has(index) || settled) { return }
        report('failed', index)
        finish(new Error('影像未完整加载'))
      }
      const update = () => {
        if (settled) { return }
        const first = waiting.values().next()
        if (first.done) {
          printPreparation.value = null
          finish()
        }
        else { report('waiting', first.value) }
      }

      // 只跟踪输出帧里的位置，提示文字由工作台从冻结的来源序号生成。
      for (const [index, image] of images.entries()) {
        if (!image.complete || image.naturalWidth <= 0) { waiting.add(index) }
      }
      stopWaiting = () => {
        printPreparation.value = null
        finish(new DOMException('打印已取消', 'AbortError'))
      }
      timer = setTimeout(() => {
        const first = waiting.values().next()
        if (settled || first.done) { return }
        report('timeout', first.value)
        finish(new Error('影像加载超时'))
      }, 5000)
      for (const index of waiting) {
        const image = images[index]
        if (image.complete) {
          if (image.naturalWidth <= 0) { fail(index); return }
          waiting.delete(index)
          continue
        }
        const loaded = () => {
          if (image.naturalWidth <= 0) { fail(index); return }
          waiting.delete(index)
          // 每张立即核验，只合并等待提示。后台标签页可能暂停动画帧，结束和报错不能等它。
          if (!waiting.size) { update() }
          else if (progressFrame === undefined) {
            progressFrame = requestAnimationFrame(() => {
              progressFrame = undefined
              update()
            })
          }
        }
        const failed = () => fail(index)
        image.addEventListener('load', loaded, { once: true })
        image.addEventListener('error', failed, { once: true })
        listeners.push(() => {
          image.removeEventListener('load', loaded)
          image.removeEventListener('error', failed)
        })
      }
      update()
    })
  }

  async function printSelected(
    images: GalleryImage[],
    confirmedPlan?: PrintPlan,
    stillAllowed: () => boolean = () => true,
    revalidate?: () => Promise<boolean>,
  ): Promise<void> {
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
    printPreparation.value = null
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
      const pages = Array.from(doc.images)
      const sources = pages.map(image => image.getAttribute('src'))
      const current = () => !disposed && cleanupPrint === cleanup && iframe.isConnected && stillAllowed()
      await waitForImages(pages, plan.images.length)
      if (!current()) { cleanup(); return }
      // An image may have loaded under an earlier role. Check again before opening the native dialog.
      if (revalidate) {
        const valid = await revalidate()
        if (!current()) { cleanup(); return }
        if (!valid) { throw new Error('当前打印授权未确认') }
      }
      preparePrintImages(doc, plan)
      win.addEventListener('afterprint', cleanup, { once: true })
      win.focus()
      // focus 可能触发页面关闭或权限变化。只允许刚才完成加载的同一批节点按原顺序送印。
      if (!current()) { cleanup(); return }
      if (win.document !== doc || doc.images.length !== pages.length || pages.some((page, index) =>
        doc.images[index] !== page || page.naturalWidth <= 0 || page.getAttribute('src') !== sources[index])) {
        printPreparation.value = { state: 'mismatch', ready: 0, total: plan.images.length, index: null }
        throw new Error('送印前影像清单发生变化')
      }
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
      const current = !release || cleanupPrint === release
      if (release) { release() }
      else { printing.value = false }
      if (current && !disposed && stillAllowed() && !(error instanceof DOMException && error.name === 'AbortError')) { ElMessage.error('影像未完整加载或打印未完成，请重试或减少选页分批打印') }
    }
  }

  if (getCurrentScope()) {
    onScopeDispose(() => {
      disposed = true
      printPreparation.value = null
      cleanupPrint?.()
    })
  }
  return {
    printing,
    printSelected,
    printPreparation,
    cancelPrint() {
      printPreparation.value = null
      cleanupPrint?.()
    },
    ...useArchivePdfExport(selectedImages),
  }
}
