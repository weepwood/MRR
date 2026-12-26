import type { Ref } from 'vue'
import type { GalleryImage } from '../types'
import { ElMessage } from 'element-plus'
import { getCurrentScope, onScopeDispose, ref, watch } from 'vue'
import { downloadSelectedImagesPdf, getSelectedImagesPdfExportPlan } from '@/api/modules/archive-export'
import { archiveAccessMode } from '@/utils/archive-access-mode'
import { requireArchiveExportBlob } from '@/utils/archive-export-budget'
import { createPdfFromImageUrls } from '@/utils/client-pdf'
import useAuth from '@/utils/composables/useAuth'
import { downloadBlob } from '@/utils/file-download'
import { selectedExportIds } from '../utils/export-selection'
import { useArchiveExportJob } from './useArchiveExportJob'

function saveBlob(blob: Blob, fileName: string) {
  requireArchiveExportBlob(blob)
  downloadBlob(blob, fileName, 1000)
}

function selectionSignature(images: readonly GalleryImage[]): string {
  return images.map(image => String(image.id || image.filename || '').trim()).filter(Boolean).sort().join(',')
}

/** 只编排选页 PDF；后台任务状态、轮询和取消继续由 useArchiveExportJob 管理。 */
export function useArchivePdfExport(selectedImages?: Readonly<Ref<readonly GalleryImage[]>>) {
  const exportingPdf = ref(false)
  const { auth } = useAuth()
  const exportJob = useArchiveExportJob('PDF')
  let boundSelection: string | null = null
  let generation = 0
  let disposed = false
  let clientPdfController: AbortController | undefined

  function invalidate(localOnly = false) {
    generation++
    clientPdfController?.abort()
    clientPdfController = undefined
    boundSelection = null
    exportingPdf.value = false
    if (localOnly) { exportJob.dismiss() }
    else { void exportJob.discard() }
  }

  if (selectedImages) {
    watch(() => selectionSignature(selectedImages.value), (nextSignature) => {
      if (boundSelection !== null && boundSelection !== nextSignature) { invalidate() }
    }, { flush: 'sync' })
  }

  async function exportSelectedPdf(selection: GalleryImage[]): Promise<void> {
    if (disposed) { return }
    if (archiveAccessMode.value !== 'internal' || !auth('record:pdf:export')) {
      ElMessage.warning(archiveAccessMode.value === 'internal' ? '当前账号没有病案 PDF 导出权限' : '当前访问模式不支持选页 PDF 导出')
      return
    }
    if (!selection.length) {
      ElMessage.warning('请先选择要导出的影像')
      return
    }

    // 规划、执行与保存使用同一次选择快照，不读取等待期间被修改的原对象。
    const images = selection.map(image => ({ ...image }))
    const nextSignature = selectionSignature(images)
    if (boundSelection !== null && boundSelection !== nextSignature) { invalidate() }
    if (exportingPdf.value) { return }

    const archiveKey = (image: GalleryImage) => `${String(image.bah || '').trim()}|${String(image.sjh || '').trim()}`
    if (images.some(image => archiveKey(image) !== archiveKey(images[0]))) {
      ElMessage.warning('选中的影像不属于同一个档案袋')
      return
    }
    const ids = selectedExportIds(images)
    if (!ids) {
      ElMessage.warning('部分影像 ID 缺失、无效或重复，请刷新选择后重试')
      return
    }

    const bah = String(images[0].bah || '').trim()
    const sjh = String(images[0].sjh || '').trim()
    const fileName = `${bah || 'archive'}${sjh ? `-${sjh}` : ''}-selected.pdf`
    boundSelection = nextSignature
    const token = ++generation
    const isCurrent = () => !disposed && token === generation
    exportingPdf.value = true
    try {
      const response = await getSelectedImagesPdfExportPlan(ids)
      if (!isCurrent()) { return }
      const plan = response?.data
      const mode = plan?.executionMode
      if (!plan || plan.format !== 'PDF' || plan.wholeArchive !== false || plan.selectedCount !== ids.length
        || (mode !== 'BACKEND_JOB' && mode !== 'CLIENT_PDF' && mode !== 'BACKEND_STREAM')) {
        throw new Error('PDF 导出规划与当前选择不一致，请重新选择后再试')
      }

      if (mode === 'CLIENT_PDF') {
        exportJob.dismiss()
        const imageUrls = images.map(image => String(image.imageUrl || '').trim())
        if (imageUrls.some(url => !url)) {
          ElMessage.warning('部分影像缺少访问地址，无法导出 PDF')
          return
        }
        clientPdfController = new AbortController()
        const pdfBlob = await createPdfFromImageUrls(imageUrls, undefined, clientPdfController.signal)
        if (!isCurrent()) { return }
        saveBlob(pdfBlob, fileName)
        ElMessage.success(`已在浏览器中合成并导出 ${images.length} 张影像`)
        return
      }

      if (mode === 'BACKEND_JOB') {
        await exportJob.start({ format: 'PDF', bah: bah || undefined, sjh: sjh || undefined, ids })
        return
      }

      exportJob.dismiss()
      const pdfBlob = await downloadSelectedImagesPdf(ids)
      if (!isCurrent()) { return }
      saveBlob(pdfBlob, fileName)
      ElMessage.success(`已由服务器生成并导出 ${images.length} 张影像`)
    }
    catch (err: unknown) {
      if (!isCurrent()) { return }
      const message = (err as { message?: string })?.message || 'PDF 导出失败'
      ElMessage.error(message.includes('Failed to fetch') ? '影像获取失败，请检查图片服务配置' : message)
    }
    finally {
      if (isCurrent()) {
        clientPdfController = undefined
        exportingPdf.value = false
      }
    }
  }

  if (getCurrentScope()) {
    watch(archiveAccessMode, (mode) => {
      if (mode !== 'internal' && exportingPdf.value) { invalidate(true) }
    }, { flush: 'sync' })
    onScopeDispose(() => {
      disposed = true
      invalidate()
    })
  }

  return {
    exportingPdf,
    pdfJob: exportJob.job,
    pdfJobCancelling: exportJob.cancelling,
    pdfJobDownloading: exportJob.downloading,
    exportSelectedPdf,
    cancelPdfJob: exportJob.cancel,
    downloadPreparedPdf: exportJob.download,
    dismissPdfJob: () => invalidate(true),
  }
}
