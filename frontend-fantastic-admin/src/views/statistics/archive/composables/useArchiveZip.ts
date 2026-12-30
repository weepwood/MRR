import type { Ref } from 'vue'
import type { GalleryImage } from '../types'
import type { ExternalArchiveSession } from '@/api/modules/external-archive'
import { ElMessage } from 'element-plus'
import { onScopeDispose, ref, watch } from 'vue'
import { downloadExternalArchive } from '@/api/modules/external-archive'
import { archiveAccessMode } from '@/utils/archive-access-mode'
import useAuth from '@/utils/composables/useAuth'
import { downloadBlob } from '@/utils/file-download'
import { normalizeMedicalRecordCode } from '@/utils/medical-record-code'
import { allowsExternalZip } from '../utils/reader-access'
import { useArchiveExportJob } from './useArchiveExportJob'

type Lookup = Readonly<Ref<{ bah: string, sjh: string } | null>>

/** 整案 ZIP 只接收已提交和已载入的范围，不读取搜索草稿。 */
export function useArchiveZip(input: {
  images: Readonly<Ref<GalleryImage[]>>
  loading: Readonly<Ref<boolean>>
  idCardLoading: Readonly<Ref<boolean>>
  loadedImageQuery: Lookup
  submittedImageQuery: Lookup
  currentExternalSession: () => Pick<ExternalArchiveSession, 'allowDownload' | 'history'> | null
}) {
  const { images, loading, idCardLoading, loadedImageQuery, submittedImageQuery, currentExternalSession } = input
  const isExternalTicketMode = () => archiveAccessMode.value === 'external-ticket'
  const { auth } = useAuth()
  const exportJob = useArchiveExportJob('ZIP')
  const downloading = ref(false)
  let disposed = false
  let generation = 0
  let downloadArchiveKey = ''

  let externalRequest: AbortController | undefined
  function resetDownload() {
    generation++
    externalRequest?.abort()
    externalRequest = undefined
    downloading.value = false
  }

  // A single external session can cover several stays, including the same BAH.
  // Cancel even if the user switches back before the original promise resolves.
  watch([archiveAccessMode, currentExternalSession, loadedImageQuery, images], () => {
    if (externalRequest) { resetDownload() }
  }, { flush: 'sync' })

  function resetArchiveDownload(keepWhole = false) {
    if (disposed) { return }
    if (isExternalTicketMode()) { resetDownload(); return }
    if (keepWhole || !downloadArchiveKey) { return }
    // 清空、无效输入和身份证改查都可能没有下一次 bind，必须在旧结果移除时失效。
    downloadArchiveKey = ''
    resetDownload()
    void exportJob.discard()
  }

  function dismissDownloadJob() {
    downloadArchiveKey = ''
    resetDownload()
    exportJob.dismiss()
  }

  onScopeDispose(() => {
    disposed = true
    resetDownload()
  })

  function bindDownloadArchive(bah: string, sjh: string) {
    const nextKey = `${normalizeMedicalRecordCode(bah)}|${normalizeMedicalRecordCode(sjh)}`
    if (downloadArchiveKey && downloadArchiveKey !== nextKey) {
      resetDownload()
      void exportJob.discard()
    }
    downloadArchiveKey = nextKey
  }

  async function handleDownload(): Promise<void> {
    if (archiveAccessMode.value === 'archive-legacy') { return }
    if (disposed || downloading.value || loading.value || idCardLoading.value) { return }
    const externalSession = currentExternalSession()
    const firstImage = images.value[0]
    // Only the accepted result identifies the export. Search fields may contain a different draft.
    const source = isExternalTicketMode() ? loadedImageQuery.value ?? firstImage : firstImage
    const bah = normalizeMedicalRecordCode(source?.bah)
    const sjh = isExternalTicketMode()
      ? normalizeMedicalRecordCode(source?.sjh)
      : submittedImageQuery.value?.sjh || ''

    if (isExternalTicketMode()) {
      if (!externalSession) {
        ElMessage.warning('外部影像会话已失效，请重新发起访问')
        return
      }
      if (!allowsExternalZip(externalSession)) {
        ElMessage.warning('外部系统未授予批量下载权限')
        return
      }
      if (!images.value.length) {
        ElMessage.warning('当前档案没有可下载的影像')
        return
      }
      const version = generation
      const request = new AbortController()
      externalRequest = request
      const current = () => !disposed && version === generation && !request.signal.aborted && isExternalTicketMode()
        && currentExternalSession() === externalSession && allowsExternalZip(externalSession)
      downloading.value = true
      try {
        const response = await downloadExternalArchive(bah, sjh || undefined, { signal: request.signal })
        if (!current()) { return }
        const archiveBlob = response.data
        if (!(archiveBlob instanceof Blob) || archiveBlob.size <= 0) {
          throw new Error('服务器返回的 ZIP 文件为空')
        }
        downloadBlob(archiveBlob, `${bah || 'archive'}${sjh ? `-${sjh}` : ''}.zip`, 1000)
        ElMessage.success('外部档案袋已开始下载')
      }
      catch (err: unknown) {
        if (current()) { ElMessage.error((err as { message?: string })?.message || '档案下载失败') }
      }
      finally {
        if (externalRequest === request) {
          externalRequest = undefined
          downloading.value = false
        }
      }
      return
    }

    if (!auth('record:download')) {
      ElMessage.warning('当前账号没有病案下载权限')
      return
    }
    if (!images.value.length) {
      ElMessage.warning('当前档案没有可下载的影像')
      return
    }
    bindDownloadArchive(bah, sjh)
    const version = generation

    downloading.value = true
    try {
      // The server always plans internal ZIP exports as BACKEND_JOB; avoid preparing
      // the entire archive once more merely to obtain that constant routing decision.
      await exportJob.start({ format: 'ZIP', bah: bah || undefined, sjh: sjh || undefined })
    }
    catch (err: unknown) {
      if (version === generation) { ElMessage.error((err as { message?: string })?.message || '下载失败') }
    }
    finally {
      if (version === generation) { downloading.value = false }
    }
  }

  return {
    bindDownloadArchive,
    resetArchiveDownload,
    downloading,
    downloadJob: exportJob.job,
    downloadPollIssue: exportJob.pollIssue,
    retryDownloadStatus: exportJob.retryStatus,
    downloadJobCancelling: exportJob.cancelling,
    downloadJobDownloading: exportJob.downloading,
    handleDownload,
    cancelDownloadJob: exportJob.cancel,
    downloadPreparedArchive: exportJob.download,
    dismissDownloadJob,
  }
}
