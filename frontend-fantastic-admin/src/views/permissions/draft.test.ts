import { describe, expect, it } from 'vitest'
import { PERMISSION_DEFINITIONS } from '@/utils/permission'
import { compareGrants, matchesPermission } from './draft'

describe('角色权限草稿', () => {
  it('直接转继承不误报撤权，跨组展开按实际能力计数', () => {
    const diff = compareGrants(['record:read'], ['record:manage'])
    expect(diff.removed).toEqual([])
    expect(diff.added.sort()).toEqual(['record:download', 'record:edit', 'record:manage', 'record:pdf:export'])
    expect(diff.changed.has('record:read')).toBe(true)
  })

  it('多来源保留查看能力，未登记代码不丢失', () => {
    const diff = compareGrants(['record:edit', 'record:download', 'custom'], ['record:download', 'custom'])
    expect(diff.removed).toEqual(['record:edit'])
    expect(diff.changed.has('record:read')).toBe(false)
    expect(diff.current.has('custom')).toBe(true)
  })

  it('支持业务组、说明和代码查找', () => {
    const pdf = PERMISSION_DEFINITIONS.find(item => item.value === 'record:pdf:export')!
    for (const query of ['  PDF:EXPORT ', '病案输出', '导出病案']) {
      expect(matchesPermission(pdf, query)).toBe(true)
    }
  })
})
