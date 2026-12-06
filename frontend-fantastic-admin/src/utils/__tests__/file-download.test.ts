import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  createCsvBlob,
  downloadBlob,
  getResponseHeader,
  resolveDownloadFileName,
} from '../file-download'

describe('file download utilities', () => {
  beforeEach(() => {
    vi.stubGlobal('URL', {
      createObjectURL: vi.fn(() => 'blob:test-download'),
      revokeObjectURL: vi.fn(),
    })
  })

  afterEach(() => {
    vi.restoreAllMocks()
    vi.useRealTimers()
    vi.unstubAllGlobals()
  })

  it('reads axios-style headers and resolves RFC 5987 filenames', () => {
    const headers = {
      get: (name: string) => name === 'content-disposition'
        ? 'attachment; filename*=UTF-8\'\'mr_%E7%97%85%E6%A1%88.csv'
        : undefined,
    }

    expect(getResponseHeader(headers, 'content-disposition')).toContain('filename*=')
    expect(resolveDownloadFileName(headers, 'fallback.csv')).toBe('mr_病案.csv')
  })

  it('sanitizes unsafe response filenames', () => {
    expect(resolveDownloadFileName(
      { 'content-disposition': 'attachment; filename="../mr:patient.csv"' },
      'fallback.csv',
    )).toBe('..-mr-patient.csv')
  })

  it('creates spreadsheet-safe UTF-8 BOM CSV reports', async () => {
    const blob = createCsvBlob(
      ['rowNumber', 'message', 'value'],
      [
        [2, '字段包含,逗号', '=SUM(1,1)'],
        [3, '包含"引号"', '普通值'],
        [4, '保留前导零', '001234'],
        [5, '保留长整数', '1234567890123456'],
      ],
    )
    const bytes = new Uint8Array(await readBlobBuffer(blob))
    const text = await readBlobText(blob.slice(3))

    expect(Array.from(bytes.slice(0, 3))).toEqual([0xEF, 0xBB, 0xBF])
    expect(text.startsWith('rowNumber,message,value\r\n')).toBe(true)
    expect(text).toContain('"字段包含,逗号","\'=SUM(1,1)"')
    expect(text).toContain('"包含""引号""",普通值')
    expect(text).toContain('4,保留前导零,\'001234')
    expect(text).toContain('5,保留长整数,\'1234567890123456')
  })

  it('defers object URL cleanup until after the click', () => {
    vi.useFakeTimers()
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})

    downloadBlob(new Blob(['data']), 'report.csv')

    expect(click).toHaveBeenCalledOnce()
    expect(URL.revokeObjectURL).not.toHaveBeenCalled()
    vi.runAllTimers()
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:test-download')
  })

  it('preserves the explicit delayed cleanup window for archive downloads', () => {
    vi.useFakeTimers()
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    downloadBlob(new Blob(['data']), 'archive.zip', 1000)
    vi.advanceTimersByTime(999)
    expect(URL.revokeObjectURL).not.toHaveBeenCalled()
    vi.advanceTimersByTime(1)
    expect(URL.revokeObjectURL).toHaveBeenCalledExactlyOnceWith('blob:test-download')
  })

  it('releases the URL when creation of the anchor fails', () => {
    vi.useFakeTimers()
    vi.spyOn(document, 'createElement').mockImplementationOnce(() => { throw new Error('synthetic create failure') })
    expect(() => downloadBlob(new Blob(['data']), 'archive.zip')).toThrow('synthetic create failure')
    vi.runAllTimers()
    expect(URL.revokeObjectURL).toHaveBeenCalledExactlyOnceWith('blob:test-download')
  })

  it('点击异常也移除临时链接并释放 URL', () => {
    vi.useFakeTimers()
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => { throw new Error('synthetic') })
    expect(() => downloadBlob(new Blob(['data']), 'report.csv')).toThrow('synthetic')
    expect(document.querySelector('a[href="blob:test-download"]')).toBeNull()
    vi.runAllTimers()
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:test-download')
  })
})

function readBlobText(blob: Blob) {
  return new Promise<string>((resolve, reject) => {
    const reader = new FileReader()
    reader.onerror = () => reject(reader.error)
    reader.onload = () => resolve(String(reader.result ?? ''))
    reader.readAsText(blob)
  })
}

function readBlobBuffer(blob: Blob) {
  return new Promise<ArrayBuffer>((resolve, reject) => {
    const reader = new FileReader()
    reader.onerror = () => reject(reader.error)
    reader.onload = () => resolve(reader.result as ArrayBuffer)
    reader.readAsArrayBuffer(blob)
  })
}
