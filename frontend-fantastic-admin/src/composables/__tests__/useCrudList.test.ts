import { mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import { defineComponent, effectScope, h, KeepAlive, nextTick, ref } from 'vue'
import { useCrudList } from '../useCrudList'

function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (error: unknown) => void
  const promise = new Promise<T>((done, fail) => { resolve = done; reject = fail })
  return { promise, resolve, reject }
}
const result = (value: string) => ({ list: [value], total: 1, page: 1, size: 20 })

describe('cRUD列表结果代次', () => {
  it('非静默请求写入结果后递增，静默轮询与过期响应不递增', async () => {
    const old = deferred<ReturnType<typeof result>>()
    const fetchApi = vi.fn()
      .mockResolvedValueOnce(result('first'))
      .mockResolvedValueOnce(result('polled'))
      .mockReturnValueOnce(old.promise)
      .mockResolvedValue(result('current'))
    const scope = effectScope()
    const list = scope.run(() => useCrudList({ fetchApi, defaultQuery: {}, immediate: false }))!
    try {
      expect(list.resultVersion.value).toBe(0)
      await list.loadData()
      expect(list.resultVersion.value).toBe(1)

      await list.loadData({ silent: true })
      expect(list.list.value).toEqual(['polled'])
      expect(list.resultVersion.value).toBe(1)

      const stale = list.loadData()
      await list.handleSearch()
      old.resolve(result('stale'))
      await stale
      expect(list.list.value).toEqual(['current'])
      expect(list.resultVersion.value).toBe(2)
    }
    finally { scope.stop() }
  })
})

describe('cRUD列表请求归属', () => {
  it.each(['handleSearch', 'resetFilters', 'handlePageChange', 'handleSizeChange'] as const)('%s后旧响应不覆盖当前结果', async (action) => {
    const old = deferred<ReturnType<typeof result>>()
    const fetchApi = vi.fn().mockReturnValueOnce(old.promise).mockResolvedValue(result('new'))
    const scope = effectScope()
    const list = scope.run(() => useCrudList({ fetchApi, defaultQuery: { keyword: 'test' }, immediate: false }))!
    try {
      const first = list.loadData()
      if (action === 'handlePageChange' || action === 'handleSizeChange') {
        await list[action](2)
      }
      else { await list[action]() }
      old.resolve(result('old'))
      await first
      expect(list.list.value).toEqual(['new'])
      expect(list.total.value).toBe(1)
    }
    finally { scope.stop() }
  })

  it('旧finally不结束新请求loading，过期失败不会抛给当前页面', async () => {
    const old = deferred<ReturnType<typeof result>>()
    const current = deferred<ReturnType<typeof result>>()
    const fetchApi = vi.fn().mockReturnValueOnce(old.promise).mockReturnValueOnce(current.promise)
    const scope = effectScope()
    const list = scope.run(() => useCrudList({ fetchApi, defaultQuery: {}, immediate: false }))!
    try {
      const first = list.loadData()
      const second = list.loadData()
      expect(fetchApi.mock.calls[0][1].isCurrent()).toBe(false)
      expect(fetchApi.mock.calls[1][1].isCurrent()).toBe(true)
      old.reject(new Error('old error'))
      await expect(first).resolves.toBeUndefined()
      expect(list.loading.value).toBe(true)
      current.resolve(result('new'))
      await second
      expect(list.loading.value).toBe(false)
    }
    finally { scope.stop() }
  })

  it('销毁后忽略结果、禁止新请求并使上下文失效', async () => {
    const pending = deferred<ReturnType<typeof result>>()
    const fetchApi = vi.fn().mockReturnValue(pending.promise)
    const scope = effectScope()
    const list = scope.run(() => useCrudList({ fetchApi, defaultQuery: {}, immediate: false }))!
    const first = list.loadData()
    const isCurrent = fetchApi.mock.calls[0][1].isCurrent
    expect(isCurrent()).toBe(true)
    scope.stop()
    expect(isCurrent()).toBe(false)
    pending.resolve(result('old'))
    await first
    await list.loadData()
    expect(list.list.value).toEqual([])
    expect(list.loading.value).toBe(false)
    expect(fetchApi).toHaveBeenCalledTimes(1)
  })

  it('当前失败仍抛出，loading正常结束', async () => {
    const fetchApi = vi.fn().mockRejectedValue(new Error('current failure'))
    const scope = effectScope()
    const list = scope.run(() => useCrudList({ fetchApi, defaultQuery: {}, immediate: false }))!
    try {
      await expect(list.loadData()).rejects.toThrow('current failure')
      expect(list.loading.value).toBe(false)
    }
    finally { scope.stop() }
  })

  it('静默刷新不置 loading，上下文带 silent 标记', async () => {
    const fetchApi = vi.fn().mockResolvedValue(result('first'))
    const scope = effectScope()
    const list = scope.run(() => useCrudList({ fetchApi, defaultQuery: {}, immediate: false }))!
    try {
      await list.loadData()
      expect(list.loading.value).toBe(false)

      const silentPromise = list.loadData({ silent: true })
      expect(list.loading.value).toBe(false)
      await silentPromise
      expect(fetchApi.mock.calls[1][1].silent).toBe(true)
      expect(list.list.value).toEqual(['first'])
    }
    finally { scope.stop() }
  })

  it('静默失败（fetchApi 返回 undefined 或抛错）保留现有数据且不抛出', async () => {
    const fetchApi = vi.fn()
      .mockResolvedValueOnce(result('first'))
      .mockResolvedValueOnce(undefined)
      .mockRejectedValueOnce(new Error('silent failure'))
    const scope = effectScope()
    const list = scope.run(() => useCrudList({ fetchApi, defaultQuery: {}, immediate: false }))!
    try {
      await list.loadData()
      expect(list.list.value).toEqual(['first'])

      await list.loadData({ silent: true })
      expect(list.list.value).toEqual(['first'])
      expect(list.total.value).toBe(1)

      await list.loadData({ silent: true })
      expect(list.list.value).toEqual(['first'])
      expect(list.loading.value).toBe(false)
    }
    finally { scope.stop() }
  })
})

it('会话切换及权限撤销同步清理列表并拒绝迟到结果', async () => {
  const key = ref('first')
  const allowed = ref(true)
  const pending = deferred<ReturnType<typeof result>>()
  const fetchApi = vi.fn().mockResolvedValueOnce(result('private')).mockReturnValueOnce(pending.promise)
  const scope = effectScope()
  const state = scope.run(() => useCrudList({
    fetchApi,
    defaultQuery: { keyword: '' },
    immediate: false,
    session: { key: () => key.value, allowed: () => allowed.value },
  }))!
  try {
    await state.loadData()
    state.query.keyword = 'private'
    const old = state.loadData()
    key.value = 'second'
    allowed.value = false
    expect(state.list.value).toEqual([])
    expect(state.query.keyword).toBe('')
    expect(state.loading.value).toBe(false)
    pending.resolve(result('late'))
    await old
    await state.loadData()
    expect(state.list.value).toEqual([])
    expect(fetchApi).toHaveBeenCalledTimes(2)
  }
  finally { scope.stop() }
})

describe('已成功加载的序号偏移', () => {
  it('新请求等待期间不重编号，成功后更新，清空后归零', async () => {
    const second = deferred<ReturnType<typeof result>>()
    const fetchApi = vi.fn().mockResolvedValueOnce(result('first')).mockReturnValueOnce(second.promise)
    const scope = effectScope()
    const state = scope.run(() => useCrudList({ fetchApi, defaultQuery: {}, immediate: false }))!
    try {
      await state.loadData()
      const pending = state.handlePageChange(2)
      expect(state.loadedRowOffset.value).toBe(0)
      second.resolve({ ...result('second'), page: 2, size: 20 })
      await pending
      expect(state.loadedRowOffset.value).toBe(20)
      state.clearResults()
      expect(state.loadedRowOffset.value).toBe(0)
    }
    finally { scope.stop() }
  })
})

describe('静默轮询与已提交筛选快照', () => {
  it('前台重试复用上次条件，保留草稿和加载状态，清空后不能重放', async () => {
    const pending = deferred<ReturnType<typeof result>>()
    const fetchApi = vi.fn().mockResolvedValueOnce(result('first')).mockReturnValueOnce(pending.promise)
    const scope = effectScope()
    const state = scope.run(() => useCrudList({ fetchApi, defaultQuery: { keyword: 'applied' }, immediate: false }))!
    try {
      await state.handlePageChange(2)
      state.query.keyword = 'draft'
      const retry = state.loadData({ reuseSubmitted: true })
      expect(state.loading.value).toBe(true)
      expect(fetchApi.mock.lastCall?.[0]).toEqual({ keyword: 'applied', page: 2, size: 20 })
      expect(fetchApi.mock.lastCall?.[1].silent).toBe(false)
      pending.resolve({ ...result('updated'), page: 2 })
      await retry
      expect(state.list.value).toEqual(['updated'])
      expect(state.loadedRowOffset.value).toBe(20)
      expect(state.resultVersion.value).toBe(2)
      expect(state.query.keyword).toBe('draft')
      state.clearResults()
      await state.loadData({ reuseSubmitted: true })
      expect(fetchApi).toHaveBeenCalledTimes(2)
    }
    finally { scope.stop() }
  })

  it('未提交的文字、日期数组和分页草稿不被轮询提交', async () => {
    const fetchApi = vi.fn().mockResolvedValue(result('rows'))
    const scope = effectScope()
    const state = scope.run(() => useCrudList({ fetchApi, defaultQuery: { keyword: 'applied', dates: ['2026-01-01'] }, immediate: false }))!
    try {
      await state.loadData({ silent: true })
      expect(fetchApi).not.toHaveBeenCalled()
      await state.handlePageChange(3)
      state.query.keyword = 'draft'
      state.query.dates.push('2026-12-01')
      state.pageNum.value = 4
      await state.loadData({ silent: true })
      expect(fetchApi.mock.lastCall?.[0]).toEqual({ keyword: 'applied', dates: ['2026-01-01'], page: 3, size: 20 })
      expect(state.query.keyword).toBe('draft')
      expect(state.resultVersion.value).toBe(1)
      await state.handleSearch()
      expect(fetchApi.mock.lastCall?.[0]).toEqual({ keyword: 'draft', dates: ['2026-01-01', '2026-12-01'], page: 1, size: 20 })
      await state.resetFilters()
      expect(state.query.dates).toEqual(['2026-01-01'])
      expect(fetchApi.mock.lastCall?.[0]).toEqual({ keyword: 'applied', dates: ['2026-01-01'], page: 1, size: 20 })
    }
    finally { scope.stop() }
  })

  it('静默请求不打断显式查询，显式请求取消旧轮询且忽略迟到结果', async () => {
    const foreground = deferred<ReturnType<typeof result>>()
    const poll = deferred<ReturnType<typeof result>>()
    const fetchApi = vi.fn().mockReturnValueOnce(foreground.promise).mockReturnValueOnce(poll.promise).mockResolvedValue(result('new'))
    const scope = effectScope()
    const state = scope.run(() => useCrudList({ fetchApi, defaultQuery: {}, immediate: false }))!
    try {
      const initial = state.loadData()
      await state.loadData({ silent: true })
      expect(fetchApi).toHaveBeenCalledTimes(1)
      expect(state.loading.value).toBe(true)
      foreground.resolve(result('initial'))
      await initial
      const old = state.loadData({ silent: true })
      const signal = fetchApi.mock.lastCall?.[1].signal as AbortSignal
      await state.loadData({ silent: true })
      expect(fetchApi).toHaveBeenCalledTimes(2)
      await state.handleSearch()
      expect(signal.aborted).toBe(true)
      poll.resolve(result('obsolete'))
      await old
      expect(state.list.value).toEqual(['new'])
      expect(state.resultVersion.value).toBe(2)
    }
    finally { scope.stop() }
  })

  it('会话重置和销毁取消在途信号，清除旧提交快照', async () => {
    const key = ref('a')
    const old = deferred<ReturnType<typeof result>>()
    const next = deferred<ReturnType<typeof result>>()
    const fetchApi = vi.fn().mockReturnValueOnce(old.promise).mockReturnValueOnce(next.promise)
    const scope = effectScope()
    const state = scope.run(() => useCrudList({ fetchApi, defaultQuery: {}, immediate: false, session: { key: () => key.value, allowed: () => true } }))!
    try {
      const first = state.loadData()
      const oldSignal = fetchApi.mock.lastCall?.[1].signal as AbortSignal
      key.value = 'b'
      expect(oldSignal.aborted).toBe(true)
      await state.loadData({ silent: true })
      expect(fetchApi).toHaveBeenCalledTimes(1)
      const second = state.loadData()
      const newSignal = fetchApi.mock.lastCall?.[1].signal as AbortSignal
      scope.stop()
      expect(newSignal.aborted).toBe(true)
      old.resolve(result('old'))
      next.resolve(result('next'))
      await Promise.all([first, second])
      expect(state.list.value).toEqual([])
      expect(state.loading.value).toBe(false)
    }
    finally { scope.stop() }
  })
})

describe('筛选重置', () => {
  it('重置时移除临时添加的查询键并恢复默认值', async () => {
    const fetchApi = vi.fn().mockResolvedValue(result('ok'))
    const scope = effectScope()
    const list = scope.run(() => useCrudList({
      fetchApi,
      defaultQuery: { keyword: 'init', status: 'active' },
      immediate: false,
    }))!
    try {
      list.query.keyword = 'changed'
      ;(list.query as Record<string, unknown>).stale = 'value'

      await list.resetFilters()

      expect(list.query).toEqual({ keyword: 'init', status: 'active' })
      expect('stale' in list.query).toBe(false)
      expect(list.pageNum.value).toBe(1)
      expect(fetchApi).toHaveBeenCalledTimes(1)
    }
    finally { scope.stop() }
  })
})

it('完成后的上下文不能再用于写回，即使尚未发起下一次查询', async () => {
  const scope = effectScope()
  const fetchApi = vi.fn().mockResolvedValueOnce(result('current')).mockRejectedValueOnce(new Error('retry'))
  const state = scope.run(() => useCrudList({ fetchApi, defaultQuery: {}, immediate: false }))!
  try {
    await state.loadData()
    expect(fetchApi.mock.calls[0][1].isCurrent()).toBe(false)
    await expect(state.loadData()).rejects.toThrow('retry')
    expect(fetchApi.mock.calls[1][1].isCurrent()).toBe(false)
    expect(state.loading.value).toBe(false)
  }
  finally { scope.stop() }
})

it('keepAlive 停用时取消轮询且忽略排队刷新，恢复后仍只使用已提交快照', async () => {
  const pending = deferred<ReturnType<typeof result>>()
  const fetchApi = vi.fn().mockResolvedValueOnce(result('first')).mockReturnValueOnce(pending.promise).mockResolvedValue(result('next'))
  const visible = ref(true)
  const createList = () => useCrudList<string, { keyword: string }>({ fetchApi, defaultQuery: { keyword: 'saved' }, immediate: false })
  let state!: ReturnType<typeof createList>
  const child = defineComponent({ setup() { state = createList(); return () => h('div') } })
  const host = mount({ setup: () => () => h(KeepAlive, null, { default: () => visible.value ? h(child) : null }) })
  try {
    await state.loadData()
    state.query.keyword = 'draft'
    const old = state.loadData({ silent: true })
    visible.value = false
    await nextTick()
    expect(fetchApi.mock.calls[1][1].signal.aborted).toBe(true)
    await state.loadData({ silent: true })
    expect(fetchApi).toHaveBeenCalledTimes(2)
    pending.resolve(result('late'))
    await old
    expect(state.list.value).toEqual(['first'])
    visible.value = true
    await nextTick()
    await state.loadData({ silent: true })
    expect(fetchApi.mock.lastCall?.[0].keyword).toBe('saved')
    expect(state.list.value).toEqual(['next'])
    expect(state.resultVersion.value).toBe(1)
  }
  finally { host.unmount() }
})
