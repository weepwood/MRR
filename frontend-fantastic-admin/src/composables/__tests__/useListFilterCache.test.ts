import { beforeEach, describe, expect, it } from 'vitest'
import { clearListFilterCache, restoreListFilterCache, saveListFilterCache, useListFilterCache } from '../useListFilterCache'

interface Filters { keyword: string, range: string[], nested: { type: string } }
const sample = (): Filters => ({ keyword: '007', range: ['2026-01-01', '2026-01-31'], nested: { type: '1' } })

describe('useListFilterCache 筛选快照', () => {
  beforeEach(() => clearListFilterCache())

  it('无缓存时 restore 返回 undefined', () => {
    expect(restoreListFilterCache('records')).toBeUndefined()
    expect(useListFilterCache('records').restore()).toBeUndefined()
  })

  it('save 后 restore 读回等值快照，后保存覆盖先保存', () => {
    const cache = useListFilterCache<Filters>('records')
    cache.save(sample())
    expect(cache.restore()).toEqual(sample())
    cache.save({ ...sample(), keyword: '008' })
    expect(cache.restore()?.keyword).toBe('008')
  })

  it('保存与读回都是深拷贝：改原对象或改读回值都不污染缓存', () => {
    const original = sample()
    saveListFilterCache('patients', original)
    original.keyword = 'mutated'
    original.range.push('2026-02-01')
    original.nested.type = '9'
    const restored = restoreListFilterCache<Filters>('patients')!
    expect(restored).toEqual(sample())
    restored.keyword = 'restored-mutated'
    restored.nested.type = '8'
    expect(restoreListFilterCache<Filters>('patients')).toEqual(sample())
  })

  it('不同 key 互相隔离，clear(key) 只清自己，clear() 清全部', () => {
    saveListFilterCache('records', sample())
    saveListFilterCache('patients', { ...sample(), keyword: 'patient' })
    expect(restoreListFilterCache<Filters>('records')?.keyword).toBe('007')
    expect(restoreListFilterCache<Filters>('patients')?.keyword).toBe('patient')
    clearListFilterCache('records')
    expect(restoreListFilterCache('records')).toBeUndefined()
    expect(restoreListFilterCache<Filters>('patients')?.keyword).toBe('patient')
    clearListFilterCache()
    expect(restoreListFilterCache('patients')).toBeUndefined()
  })
})
