import type { ArchiveExportJob } from '@/api/modules/archive-export'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { ArchiveExportIntegrityError } from '@/utils/archive-export-budget'
import { downloadExportJobToBrowser, downloadExportJobWithResume } from '../resumable-export-download'

const api = vi.hoisted(() => ({
  downloadArchiveExportJob: vi.fn(),
}))

vi.mock('@/api/modules/archive-export', () => api)

function job(outputBytes = 10): ArchiveExportJob {
  return {
    id: '12345678-abcd',
    format: 'ZIP',
    scope: 'WHOLE_ARCHIVE',
    status: 'SUCCESS',
    plannedCount: 2,
    processedCount: 2,
    failedCount: 0,
    estimatedBytes: outputBytes,
    outputBytes,
    cancelRequested: false,
    fileName: '00789508.zip',
  }
}

function mockBlobDownloadDom() {
  Object.defineProperty(URL, 'createObjectURL', {
    configurable: true,
    value: vi.fn(() => 'blob:test'),
  })
  Object.defineProperty(URL, 'revokeObjectURL', {
    configurable: true,
    value: vi.fn(),
  })
  vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
}

describe('resumable archive export download', () => {
  afterEach(() => {
    vi.restoreAllMocks()
    vi.useRealTimers()
    api.downloadArchiveExportJob.mockReset()
    delete (window as Window & { showSaveFilePicker?: unknown }).showSaveFilePicker
  })

  it.each([0, -1, Number.NaN, Number.POSITIVE_INFINITY, 1.5, 128 * 1024 * 1024 + 1])('refuses automatic downloads with unknown or over-budget size %s before fetching', async (size) => {
    mockBlobDownloadDom()
    api.downloadArchiveExportJob.mockResolvedValue(new Blob(['synthetic']))
    await expect(downloadExportJobToBrowser(job(size))).rejects.toThrow()
    expect(api.downloadArchiveExportJob).not.toHaveBeenCalled()
    expect(URL.createObjectURL).not.toHaveBeenCalled()
  })

  it('does not open the picker or fall back to Blob for an over-budget job', async () => {
    const picker = vi.fn()
    ;(window as Window & { showSaveFilePicker?: unknown }).showSaveFilePicker = picker
    await expect(downloadExportJobWithResume(job(128 * 1024 * 1024 + 1))).rejects.toThrow('分批')
    expect(picker).not.toHaveBeenCalled()
    expect(api.downloadArchiveExportJob).not.toHaveBeenCalled()
  })

  it('批量下载将连续 16 MiB 合并为一个受校验的 Range', async () => {
    const bytes = 16 * 1024 * 1024
    const write = vi.fn()
    ;(window as Window & { showSaveFilePicker?: unknown }).showSaveFilePicker = vi.fn().mockResolvedValue({
      getFile: vi.fn().mockResolvedValue(new File([], 'empty.zip')),
      createWritable: async () => ({ write, truncate: vi.fn(), close: vi.fn() }),
    })
    api.downloadArchiveExportJob.mockResolvedValueOnce(new Blob([new Uint8Array(bytes)]))
    await expect(downloadExportJobWithResume(job(bytes))).resolves.toBe('resumable')
    expect(write).toHaveBeenCalledOnce()
    expect(api.downloadArchiveExportJob).toHaveBeenCalledExactlyOnceWith(job(bytes).id, 'bytes=0-16777215', { bytes, sha256: undefined })
  })

  it.each(['撤权', '换档'])('下载文件已返回但复核期间%s，不创建浏览器下载', async (change) => {
    mockBlobDownloadDom()
    let current = true
    api.downloadArchiveExportJob.mockResolvedValue(new Blob([new Uint8Array(10)]))
    const check = vi.fn(async () => {
      if (change === '撤权') { throw new Error('无权限') }
      current = false
    })
    await expect(downloadExportJobToBrowser(job(), () => current, check)).rejects.toThrow()
    expect(check).toHaveBeenCalledOnce()
    expect(URL.createObjectURL).not.toHaveBeenCalled()
  })

  it.each(['撤权', '换档', '正常'])('断点下载写入后、提交前%s，复核失败回滚且不重复下载', async (change) => {
    mockBlobDownloadDom()
    const stream = { write: vi.fn(), truncate: vi.fn(), close: vi.fn(), abort: vi.fn() }
    ;(window as Window & { showSaveFilePicker?: unknown }).showSaveFilePicker = vi.fn().mockResolvedValue({
      getFile: vi.fn().mockResolvedValue(new File([], 'empty.zip')),
      createWritable: async () => stream,
    })
    let current = true
    api.downloadArchiveExportJob.mockResolvedValue(new Blob([new Uint8Array(10)]))
    const check = vi.fn(async () => {
      expect(stream.write).toHaveBeenCalledOnce()
      expect(stream.close).not.toHaveBeenCalled()
      if (change === '撤权') { throw new Error('无权限') }
      if (change === '换档') { current = false }
    })
    const task = downloadExportJobWithResume(job(), () => current, check)
    if (change === '正常') { await expect(task).resolves.toBe('resumable') }
    else { await expect(task).rejects.toThrow() }
    expect(check).toHaveBeenCalledOnce()
    expect(stream.abort).toHaveBeenCalledTimes(change === '正常' ? 0 : 1)
    expect(stream.close).toHaveBeenCalledTimes(change === '正常' ? 1 : 0)
    expect(api.downloadArchiveExportJob).toHaveBeenCalledOnce()
    expect(URL.createObjectURL).not.toHaveBeenCalled()
  })

  it('keeps small downloads usable without the file system API', async () => {
    mockBlobDownloadDom()
    api.downloadArchiveExportJob.mockResolvedValue(new Blob([new Uint8Array(10)]))
    await expect(downloadExportJobWithResume(job())).resolves.toBe('blob')
    expect(api.downloadArchiveExportJob).toHaveBeenCalledOnce()
  })

  it('releases the temporary download link and URL even when click throws', async () => {
    mockBlobDownloadDom()
    vi.useFakeTimers()
    vi.mocked(HTMLAnchorElement.prototype.click).mockImplementationOnce(() => { throw new Error('synthetic click failure') })
    api.downloadArchiveExportJob.mockResolvedValueOnce(new Blob([new Uint8Array(10)]))
    await expect(downloadExportJobToBrowser(job())).rejects.toThrow('synthetic click failure')
    expect(document.querySelector('a[href="blob:test"]')).toBeNull()
    vi.runAllTimers()
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:test')
  })

  it('accepts the exact 128 MiB boundary but rejects a mismatching response', async () => {
    mockBlobDownloadDom()
    const boundary = 128 * 1024 * 1024
    const blob = new Blob(['synthetic'])
    Object.defineProperty(blob, 'size', { value: boundary })
    api.downloadArchiveExportJob.mockResolvedValueOnce(blob)
    await expect(downloadExportJobToBrowser(job(boundary))).resolves.toBe('blob')
    api.downloadArchiveExportJob.mockResolvedValueOnce(new Blob(['short']))
    await expect(downloadExportJobToBrowser(job(10))).rejects.toThrow('长度不一致')
    expect(URL.createObjectURL).toHaveBeenCalledOnce()
  })

  it.each([401, 403, 404, 410])('does not retry a rejected Range request as a full Blob download (HTTP %s)', async (status) => {
    const truncate = vi.fn().mockResolvedValue(undefined)
    const close = vi.fn().mockResolvedValue(undefined)
    ;(window as Window & { showSaveFilePicker?: unknown }).showSaveFilePicker = vi.fn().mockResolvedValue({
      getFile: vi.fn().mockResolvedValue(new File([], 'synthetic.zip')),
      createWritable: vi.fn().mockResolvedValue({ write: vi.fn(), truncate, close }),
    })
    const error = Object.assign(new Error('rejected'), { response: { status } })
    api.downloadArchiveExportJob.mockRejectedValue(error)
    await expect(downloadExportJobWithResume(job())).rejects.toBe(error)
    expect(api.downloadArchiveExportJob).toHaveBeenCalledOnce()
    expect(truncate).toHaveBeenCalledWith(0)
    expect(close).toHaveBeenCalledOnce()
  })

  it('continues from the existing file length after the prefix matches', async () => {
    const write = vi.fn().mockResolvedValue(undefined)
    const truncate = vi.fn().mockResolvedValue(undefined)
    const close = vi.fn().mockResolvedValue(undefined)
    const existingBytes = new Uint8Array([1, 2, 3, 4])
    const existing = new File([existingBytes], 'archive-job.zip')
    ;(window as Window & { showSaveFilePicker?: unknown }).showSaveFilePicker = vi.fn().mockResolvedValue({
      getFile: vi.fn().mockResolvedValue(existing),
      createWritable: vi.fn().mockResolvedValue({ write, truncate, close }),
    })
    api.downloadArchiveExportJob
      .mockResolvedValueOnce(new Blob([existingBytes]))
      .mockResolvedValueOnce(new Blob([new Uint8Array(6)]))
    const currentJob = job()

    await expect(downloadExportJobWithResume(currentJob)).resolves.toBe('resumable')

    expect(api.downloadArchiveExportJob).toHaveBeenNthCalledWith(1, currentJob.id, 'bytes=0-3', { bytes: 10, sha256: undefined })
    expect(api.downloadArchiveExportJob).toHaveBeenNthCalledWith(2, currentJob.id, 'bytes=4-9', { bytes: 10, sha256: undefined })
    expect(write).toHaveBeenCalledWith(expect.objectContaining({
      type: 'write',
      position: 4,
    }))
    expect(truncate).toHaveBeenLastCalledWith(10)
    expect(close).toHaveBeenCalled()
  })

  it('does not modify a selected file whose prefix belongs to another export', async () => {
    mockBlobDownloadDom()
    const write = vi.fn().mockResolvedValue(undefined)
    const truncate = vi.fn().mockResolvedValue(undefined)
    const close = vi.fn().mockResolvedValue(undefined)
    const createWritable = vi.fn().mockResolvedValue({ write, truncate, close })
    const existing = new File([new Uint8Array([9, 9, 9, 9])], 'wrong.zip')
    ;(window as Window & { showSaveFilePicker?: unknown }).showSaveFilePicker = vi.fn().mockResolvedValue({
      getFile: vi.fn().mockResolvedValue(existing),
      createWritable,
    })
    api.downloadArchiveExportJob
      .mockResolvedValueOnce(new Blob([new Uint8Array([1, 2, 3, 4])]))
      .mockResolvedValueOnce(new Blob([new Uint8Array(10)]))
    const currentJob = job()

    await expect(downloadExportJobWithResume(currentJob)).resolves.toBe('blob')

    expect(createWritable).not.toHaveBeenCalled()
    expect(truncate).not.toHaveBeenCalled()
    expect(write).not.toHaveBeenCalled()
    expect(api.downloadArchiveExportJob).toHaveBeenNthCalledWith(2, currentJob.id, undefined, { bytes: 10, sha256: undefined })
  })

  it('refuses to append to a file with matching first 8 MiB but corrupted later bytes', async () => {
    mockBlobDownloadDom()
    const chunk = 8 * 1024 * 1024
    const first = new Uint8Array(chunk)
    const existing = new File([first, new Uint8Array([9, 9])], 'partial.zip')
    const createWritable = vi.fn()
    ;(window as Window & { showSaveFilePicker?: unknown }).showSaveFilePicker = vi.fn().mockResolvedValue({
      getFile: vi.fn().mockResolvedValue(existing),
      createWritable,
    })
    const currentJob = { ...job(chunk + 4), sha256: 'a'.repeat(64) }
    api.downloadArchiveExportJob.mockResolvedValueOnce(new Blob([first]))
      .mockResolvedValueOnce(new Blob([new Uint8Array([1, 2])]))
      .mockResolvedValueOnce(new Blob([new Uint8Array(chunk + 4)]))
    await expect(downloadExportJobWithResume(currentJob)).resolves.toBe('blob')
    expect(createWritable).not.toHaveBeenCalled()
    expect(api.downloadArchiveExportJob).toHaveBeenNthCalledWith(2, currentJob.id, `bytes=${chunk}-${chunk + 1}`, { bytes: chunk + 4, sha256: currentJob.sha256 })
  })

  it.each([{ response: { status: 403 } }, { code: 401 }, { code: 'ERR_NETWORK' }])('恢复文件失败时保留拒绝访问的判定 %j', async (failure) => {
    const abort = vi.fn().mockRejectedValue(new Error('synthetic abort failure'))
    const truncate = vi.fn().mockRejectedValue(new Error('synthetic disk failure'))
    ;(window as Window & { showSaveFilePicker?: unknown }).showSaveFilePicker = vi.fn().mockResolvedValue({
      getFile: vi.fn().mockResolvedValue(new File([], 'partial.zip')),
      createWritable: async () => ({ truncate, abort }),
    })
    api.downloadArchiveExportJob.mockRejectedValueOnce(failure)
    await expect(downloadExportJobWithResume(job())).rejects.toMatchObject({
      message: expect.stringContaining('原文件恢复失败'),
      accessDenied: failure.code !== 'ERR_NETWORK',
    })
    expect(truncate).toHaveBeenCalledWith(0)
    expect(abort).toHaveBeenCalledOnce()
    expect(api.downloadArchiveExportJob).toHaveBeenCalledOnce()
  })

  it('does not fall back when the downloaded representation changes mid-transfer', async () => {
    const write = vi.fn()
    const truncate = vi.fn().mockResolvedValue(undefined)
    const close = vi.fn().mockResolvedValue(undefined)
    ;(window as Window & { showSaveFilePicker?: unknown }).showSaveFilePicker = vi.fn().mockResolvedValue({
      getFile: vi.fn().mockResolvedValue(new File([], 'partial.zip')),
      createWritable: vi.fn().mockResolvedValue({ write, truncate, close }),
    })
    api.downloadArchiveExportJob.mockRejectedValueOnce(new ArchiveExportIntegrityError('版本已变化'))
    await expect(downloadExportJobWithResume(job())).rejects.toThrow('版本已变化')
    expect(write).not.toHaveBeenCalled()
    expect(truncate).toHaveBeenCalledWith(0)
    expect(api.downloadArchiveExportJob).toHaveBeenCalledOnce()
  })

  it.each(['ERR_NETWORK', 'ECONNABORTED', 'ETIMEDOUT'])('does not repeat an interrupted first Range as a full GET (%s)', async (code) => {
    const truncate = vi.fn()
    const close = vi.fn()
    ;(window as Window & { showSaveFilePicker?: unknown }).showSaveFilePicker = vi.fn().mockResolvedValue({
      getFile: vi.fn().mockResolvedValue(new File([], 'partial.zip')),
      createWritable: async () => ({ truncate, close }),
    })
    const error = Object.assign(new Error('interrupted'), { code })
    api.downloadArchiveExportJob.mockRejectedValueOnce(error)
    await expect(downloadExportJobWithResume(job())).rejects.toBe(error)
    expect(api.downloadArchiveExportJob).toHaveBeenCalledTimes(1)
    expect(truncate).toHaveBeenCalledWith(0)
    expect(close).toHaveBeenCalledOnce()
  })

  it('restores an empty target when the proxy rejects the first Range request', async () => {
    mockBlobDownloadDom()
    const write = vi.fn().mockResolvedValue(undefined)
    const truncate = vi.fn().mockResolvedValue(undefined)
    const close = vi.fn().mockResolvedValue(undefined)
    const existing = new File([], 'archive-job.zip')
    ;(window as Window & { showSaveFilePicker?: unknown }).showSaveFilePicker = vi.fn().mockResolvedValue({
      getFile: vi.fn().mockResolvedValue(existing),
      createWritable: vi.fn().mockResolvedValue({ write, truncate, close }),
    })
    api.downloadArchiveExportJob
      .mockRejectedValueOnce(new Error('Range unsupported'))
    const currentJob = job()

    await expect(downloadExportJobWithResume(currentJob)).rejects.toThrow('Range unsupported')
    expect(api.downloadArchiveExportJob).toHaveBeenCalledTimes(1)
    expect(api.downloadArchiveExportJob).toHaveBeenCalledWith(currentJob.id, 'bytes=0-9', { bytes: 10, sha256: undefined })
    expect(truncate).toHaveBeenCalledWith(0)
    expect(close).toHaveBeenCalled()
  })

  it('restores the original valid prefix when a later Range chunk fails', async () => {
    mockBlobDownloadDom()
    const chunkSize = 16 * 1024 * 1024
    const totalBytes = chunkSize + 10
    const write = vi.fn().mockResolvedValue(undefined)
    const truncate = vi.fn().mockResolvedValue(undefined)
    const close = vi.fn().mockResolvedValue(undefined)
    const existingBytes = new Uint8Array([1, 2, 3, 4])
    const existing = new File([existingBytes], 'partial.zip')
    ;(window as Window & { showSaveFilePicker?: unknown }).showSaveFilePicker = vi.fn().mockResolvedValue({
      getFile: vi.fn().mockResolvedValue(existing),
      createWritable: vi.fn().mockResolvedValue({ write, truncate, close }),
    })
    api.downloadArchiveExportJob
      .mockResolvedValueOnce(new Blob([existingBytes]))
      .mockResolvedValueOnce(new Blob([new Uint8Array(chunkSize)]))
      .mockRejectedValueOnce(new Error('second range failed'))

    await expect(downloadExportJobWithResume(job(totalBytes))).rejects.toThrow('second range failed')

    expect(truncate).toHaveBeenCalledWith(existing.size)
    expect(close).toHaveBeenCalled()
    expect(api.downloadArchiveExportJob).toHaveBeenCalledTimes(3)
  })
})
