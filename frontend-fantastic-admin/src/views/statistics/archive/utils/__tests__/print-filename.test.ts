import { describe, expect, it } from 'vitest'
import { archivePrintFilename } from '../print-filename'

describe('archive print filename', () => {
  it('preserves actual shelf number and leading zeros', () => {
    expect(archivePrintFilename([{ bah: '00800001', sjh: '00001234' }], [{ bah: '800001', name: '测试甲' }]))
      .toBe('00001234-00800001-测试甲')
  })
  it('uses the original bah for an empty shelf only below ten million', () => {
    expect(archivePrintFilename([{ bah: '09999999', sjh: ' ' }], [{ bah: '9999999', name: '测试甲' }]))
      .toBe('09999999-09999999-测试甲')
    expect(archivePrintFilename([{ bah: '10000000', sjh: '' }]))
      .toBe('上架号未知-10000000-姓名未知')
    expect(archivePrintFilename([{ bah: '90000001', sjh: '26070000' }], [{ bah: '90000001', name: '测试甲' }]))
      .toBe('26070000-90000001-测试甲')
  })
  it('does not assign a different patient or an ambiguous name', () => {
    expect(archivePrintFilename([{ bah: '123' }], [{ bah: '456', name: '测试乙' }]))
      .toBe('123-123-姓名未知')
    expect(archivePrintFilename([{ bah: '123' }], [{ bah: '123', name: '甲' }, { bah: '123', name: '乙' }]))
      .toBe('123-123-姓名未知')
  })
  it('sanitizes invalid filename characters', () => {
    expect(archivePrintFilename([{ bah: '123' }], [{ bah: '123', name: '甲/乙:丙?' }]))
      .toBe('123-123-甲_乙_丙_')
  })
})
