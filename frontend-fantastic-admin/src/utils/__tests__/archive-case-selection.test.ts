import { describe, expect, it } from 'vitest'
import { canSelectArchiveCase, chooseArchiveCase } from '../archive-case-selection'

describe('住院候选选择', () => {
  const linked = { bah: '10000001', sjh: '20000001', relationState: 'LINKED' as const, archiveId: '42' }
  it('高位仅外键关联且具备有效上架号才可选', () => {
    expect(canSelectArchiveCase(linked)).toBe(true)
    expect(canSelectArchiveCase({ ...linked, relationState: undefined })).toBe(false)
    expect(canSelectArchiveCase({ ...linked, relationState: 'REVIEW_REQUIRED' })).toBe(false)
    expect(canSelectArchiveCase({ ...linked, archiveId: undefined })).toBe(false)
  })
  it('关联ID必须是有效bigint字符串，低位矛盾上架号同样拒绝', () => {
    expect(canSelectArchiveCase({ ...linked, archiveId: '9223372036854775808' })).toBe(false)
    expect(canSelectArchiveCase({ ...linked, archiveId: 42 as unknown as string })).toBe(false)
    expect(canSelectArchiveCase({ bah: '123', sjh: '456' })).toBe(false)
    expect(canSelectArchiveCase({ bah: '123', sjh: '00000123' })).toBe(true)
  })
  it('恢复显式编号不匹配时不回退首项', () => {
    expect(chooseArchiveCase([linked], '10000001', '20000002')).toBeUndefined()
    expect(chooseArchiveCase([linked])).toBe(linked)
  })
  it('重复低位候选含前导零时不选择任意一个', () => {
    expect(chooseArchiveCase([{ bah: '123' }, { bah: '00000123', sjh: '123' }])).toBeUndefined()
  })
  it('外部会话保留独立票据范围语义', () => {
    const external = { bah: '10000001', sjh: '20000001' }
    expect(chooseArchiveCase([external], '10000001', '20000001', true)).toBe(external)
  })
})
