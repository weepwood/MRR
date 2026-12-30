import type { ArchiveExportJob } from '@/api/modules/archive-export'
import { downloadArchiveExportJob } from '@/api/modules/archive-export'
import { ArchiveExportBudgetError, ArchiveExportIntegrityError, requireArchiveExportSize } from '@/utils/archive-export-budget'
import { downloadBlob } from '@/utils/file-download'
import { isRequestCanceled } from '@/utils/request-retry'
import { isSessionAccessDenied } from '@/utils/session-access-denied'

export class ArchiveFileRecoveryError extends Error {
  readonly accessDenied: boolean

  constructor(accessDenied: boolean) {
    super(accessDenied
      ? '导出访问已被拒绝，原文件恢复失败，请检查所选文件并重新确认权限'
      : '断点下载中断且原文件恢复失败，请检查所选文件后重试')
    this.accessDenied = accessDenied
  }
}

// Prefix comparison reads two buffers. Keep that budget small and coalesce only new data.
const PREFIX_CHUNK_BYTES = 8 * 1024 * 1024
const DOWNLOAD_CHUNK_BYTES = 16 * 1024 * 1024

interface FileSystemWritableFileStreamLike {
  write: (data: Blob | { type: 'write', position: number, data: Blob }) => Promise<void>
  truncate: (size: number) => Promise<void>
  close: () => Promise<void>
  abort?: () => Promise<void>
}

interface FileSystemFileHandleLike {
  getFile: () => Promise<File>
  createWritable: (options?: { keepExistingData?: boolean }) => Promise<FileSystemWritableFileStreamLike>
}

interface FilePickerWindow extends Window {
  showSaveFilePicker?: (options: {
    suggestedName: string
    types?: Array<{ description: string, accept: Record<string, string[]> }>
  }) => Promise<FileSystemFileHandleLike>
}

function uniqueFileName(job: ArchiveExportJob): string {
  const fallback = `archive-export.${job.format.toLowerCase()}`
  const source = job.fileName || fallback
  const extensionIndex = source.lastIndexOf('.')
  const suffix = job.id.slice(0, 8)
  if (extensionIndex <= 0) {
    return `${source}-${suffix}`
  }
  return `${source.slice(0, extensionIndex)}-${suffix}${source.slice(extensionIndex)}`
}

function readBlobAsArrayBuffer(blob: Blob): Promise<ArrayBuffer> {
  if (typeof blob.arrayBuffer === 'function') {
    return blob.arrayBuffer()
  }
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.addEventListener('load', () => resolve(reader.result as ArrayBuffer), { once: true })
    reader.addEventListener('error', () => reject(reader.error || new Error('读取文件内容失败')), { once: true })
    reader.readAsArrayBuffer(blob)
  })
}

function assertCurrent(isCurrent: () => boolean) {
  if (!isCurrent()) {
    throw new DOMException('导出下载已失效', 'AbortError')
  }
}

function representation(job: ArchiveExportJob) {
  return { bytes: job.outputBytes, sha256: job.sha256 }
}

async function hasMatchingPrefix(job: ArchiveExportJob, existingFile: File, isCurrent: () => boolean): Promise<boolean> {
  // Verify every existing byte, not just the first block. At most two 8 MiB
  // buffers are compared at once, without changing the selected local file.
  for (let offset = 0; offset < existingFile.size; offset += PREFIX_CHUNK_BYTES) {
    assertCurrent(isCurrent)
    const end = Math.min(existingFile.size, offset + PREFIX_CHUNK_BYTES)
    const [localBuffer, remoteBlob] = await Promise.all([
      readBlobAsArrayBuffer(existingFile.slice(offset, end)),
      downloadArchiveExportJob(job.id, `bytes=${offset}-${end - 1}`, representation(job)),
    ])
    assertCurrent(isCurrent)
    if (remoteBlob.size !== end - offset) { throw new ArchiveExportIntegrityError('导出前缀响应长度不一致') }
    const local = new Uint8Array(localBuffer)
    const remote = new Uint8Array(await readBlobAsArrayBuffer(remoteBlob))
    assertCurrent(isCurrent)
    if (local.length !== remote.length) { return false }
    for (let index = 0; index < local.length; index++) {
      if (local[index] !== remote[index]) { return false }
    }
  }
  return true
}

async function downloadAsBlob(job: ArchiveExportJob, fileName: string, isCurrent: () => boolean, revalidate?: () => Promise<void>): Promise<'blob'> {
  assertCurrent(isCurrent)
  const expectedBytes = requireArchiveExportSize(job.outputBytes)
  const blob = await downloadArchiveExportJob(job.id, undefined, representation(job))
  assertCurrent(isCurrent)
  if (!(blob instanceof Blob) || blob.size <= 0) {
    throw new Error('服务器返回的导出文件为空')
  }
  if (blob.size !== expectedBytes) {
    throw new Error(`导出文件长度不一致：期望 ${expectedBytes}，实际 ${blob.size}`)
  }
  if (revalidate) {
    await revalidate()
    assertCurrent(isCurrent)
  }
  downloadBlob(blob, fileName, 1000)
  return 'blob'
}

/** 后台任务完成后直接交给浏览器下载，避免额外弹出文件保存对话框。 */
export function downloadExportJobToBrowser(job: ArchiveExportJob, isCurrent: () => boolean = () => true, revalidate?: () => Promise<void>): Promise<'blob'> {
  const snapshot = { ...job }
  return downloadAsBlob(snapshot, uniqueFileName(snapshot), isCurrent, revalidate)
}

export async function downloadExportJobWithResume(job: ArchiveExportJob, isCurrent: () => boolean = () => true, revalidate?: () => Promise<void>): Promise<'resumable' | 'blob'> {
  assertCurrent(isCurrent)
  job = { ...job }
  const fileName = uniqueFileName(job)
  const totalBytes = requireArchiveExportSize(job.outputBytes)
  const picker = (window as FilePickerWindow).showSaveFilePicker
  if (!picker) {
    return downloadAsBlob(job, fileName, isCurrent, revalidate)
  }

  let writable: FileSystemWritableFileStreamLike | undefined
  let originalSize = 0
  let closeStarted = false
  let rangeRequested = false
  let restoreUnsafe = false

  async function restoreWritable(): Promise<boolean> {
    if (!writable) { return true }
    const stream = writable
    writable = undefined
    // close 已开始提交后，abort 只能尽力释放，不能证明提交失败已恢复。
    if (closeStarted) {
      try { await stream.abort?.() }
      catch { /* 文件提交结果不明，禁止普通下载回退掩盖失败。 */ }
      return false
    }
    if (stream.abort) {
      try {
        await stream.abort()
        return true
      }
      catch { /* 暂存放弃失败时，仅在原文件仍可信时尝试恢复。 */ }
    }
    if (restoreUnsafe) { return false }
    let restoreCloseStarted = false
    try {
      await stream.truncate(originalSize)
      restoreCloseStarted = true
      await stream.close()
      return true
    }
    catch {
      try {
        if (restoreCloseStarted && stream.abort) {
          await stream.abort()
        }
      }
      catch { /* 交由调用方报告恢复失败；禁止以普通下载成功掩盖。 */ }
      return false
    }
  }
  try {
    const mimeType = job.format === 'PDF' ? 'application/pdf' : 'application/zip'
    const extension = job.format === 'PDF' ? '.pdf' : '.zip'
    const handle = await picker({
      suggestedName: fileName,
      types: [{
        description: `${job.format} 病案导出文件`,
        accept: { [mimeType]: [extension] },
      }],
    })
    assertCurrent(isCurrent)
    const existingFile = await handle.getFile()
    assertCurrent(isCurrent)
    originalSize = existingFile.size

    // 文件不是当前任务的有效前缀时，不修改用户选择的原文件，直接走普通下载。
    rangeRequested = originalSize > 0 && originalSize <= totalBytes
    if (originalSize > totalBytes || !(await hasMatchingPrefix(job, existingFile, isCurrent))) {
      return downloadAsBlob(job, fileName, isCurrent, revalidate)
    }

    assertCurrent(isCurrent)
    let offset = originalSize
    writable = await handle.createWritable({ keepExistingData: true })
    restoreUnsafe = true
    assertCurrent(isCurrent)
    // Opening the writer can race another local editor. Detect observable
    // changes before writing; metadata checks are not an exclusive file lock.
    const latestFile = await handle.getFile()
    if (latestFile.size !== existingFile.size || latestFile.lastModified !== existingFile.lastModified) {
      throw new ArchiveExportIntegrityError('所选本地文件已变化，请重新选择后重试')
    }
    restoreUnsafe = false
    assertCurrent(isCurrent)
    while (offset < totalBytes) {
      assertCurrent(isCurrent)
      const end = Math.min(totalBytes - 1, offset + DOWNLOAD_CHUNK_BYTES - 1)
      const expectedLength = end - offset + 1
      rangeRequested = true
      const chunk = await downloadArchiveExportJob(job.id, `bytes=${offset}-${end}`, representation(job))
      assertCurrent(isCurrent)
      if (!(chunk instanceof Blob) || chunk.size !== expectedLength) {
        throw new ArchiveExportIntegrityError(`断点下载区间长度不一致：期望 ${expectedLength}，实际 ${chunk instanceof Blob ? chunk.size : 0}`)
      }
      await writable.write({ type: 'write', position: offset, data: chunk })
      assertCurrent(isCurrent)
      offset += chunk.size
    }
    await writable.truncate(totalBytes)
    assertCurrent(isCurrent)
    // 文件先暂存。等待权限复核期间仍可能撤权、切换病案或任务。
    if (revalidate) {
      await revalidate()
      assertCurrent(isCurrent)
    }
    closeStarted = true
    await writable.close()
    writable = undefined
    assertCurrent(isCurrent)
    return 'resumable'
  }
  catch (error: unknown) {
    const restored = await restoreWritable()
    // 普通网络错误也可能在操作失效后返回；恢复等待期间同样可能切页。
    assertCurrent(isCurrent)
    if (!restored) {
      throw new ArchiveFileRecoveryError(isSessionAccessDenied(error))
    }
    // A dropped response can already have consumed a full request on the server.
    if (rangeRequested) { throw error }
    if (error instanceof ArchiveExportBudgetError || error instanceof ArchiveExportIntegrityError || (error as { name?: string })?.name === 'AbortError' || isRequestCanceled(error)
      || (error as { response?: { status?: number } })?.response?.status !== undefined) {
      throw error
    }
    return downloadAsBlob(job, fileName, isCurrent, revalidate)
  }
  finally {
    await restoreWritable()
  }
}
