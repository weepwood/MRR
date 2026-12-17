import type { Ref } from 'vue'
import type { ApiResult, PaginatedResult } from '@/api/types'
import { getCurrentInstance, getCurrentScope, onDeactivated, onMounted, onScopeDispose, reactive, ref, watch } from 'vue'
import { pageRowOffset } from '@/utils/table-sequence'

/**
 * CRUD 列表通用 composable。
 *
 * 消除 records / logs / audit-images 等 CRUD 视图中重复的分页、查询、重置逻辑。
 * 每个 CRUD 视图原本有 ~60 行重复的 loadData / handleSearch / resetFilters / handlePageChange，
 * 使用本 composable 后可降至 ~5 行调用。
 *
 * @param opts.fetchApi        返回 Promise<ApiResult<PaginatedResult<T>>> 的 API 函数
 * @param opts.defaultQuery    查询条件默认值（重置时恢复）
 * @param opts.immediate       是否在 onMounted 时自动加载（默认 true）
 * @param opts.defaultPageSize 默认每页条数（默认 20）
 *
 * @example
 * ```ts
 * const { list, total, loading, query, handleSearch, resetFilters } = useCrudList<
 *   ScanRecord,
 *   { bah?: string; btype?: number }
 * >({
 *   fetchApi: recordsApi.getList,
 *   defaultQuery: { bah: '', btype: undefined },
 * })
 * ```
 */
interface CrudListOptions<T, Q extends Record<string, any>> {
  fetchApi: (params: Q & { page: number, size: number }, context: CrudFetchContext) => Promise<CrudFetchResult<T>>
  defaultQuery: Q
  immediate?: boolean
  defaultPageSize?: number
  session?: { key: () => string, allowed: () => boolean, onReset?: () => void, resetQuery?: Q }
}

interface CrudFetchContext {
  isCurrent: () => boolean
  signal: AbortSignal
  /**
   * 静默刷新（自动轮询）标记。静默请求失败时 fetchApi 可返回 undefined，
   * 列表保留现有数据不进入空态/错误态，轮询下一轮再尝试。
   */
  silent: boolean
}

type CrudFetchResult<T> = ApiResult<PaginatedResult<T>> | PaginatedResult<T> | undefined

export function useCrudList<T, Q extends Record<string, any>>(opts: CrudListOptions<T, Q>) {
  const list = ref<T[]>([]) as Ref<T[]>
  const total = ref(0)
  const loadedRowOffset = ref(0)
  const pageNum = ref(1)
  const pageSize = ref(opts.defaultPageSize ?? 20)
  const loading = ref(false)
  /**
   * 结果代次：只在「非静默」请求的结果写入列表后 +1。传给 MrrDataTablePanel 的 result-key，
   * 用户发起的查询、翻页会让新结果逐行淡入；30 秒静默轮询不加，避免阅读时整表周期性闪动。
   */
  const resultVersion = ref(0)
  const query = reactive(snapshot(opts.defaultQuery)) as Q
  let generation = 0
  let disposed = false
  type Params = Q & { page: number, size: number }
  let submitted: Params | undefined
  let pending: { controller: AbortController, silent: boolean } | undefined

  // List queries are flat DTOs of scalar values and arrays (e.g. date ranges).
  // Copy arrays as well so an in-place draft edit cannot change a submitted query.
  function snapshot<P extends Record<string, any>>(params: P): P {
    return Object.fromEntries(Object.entries(params).map(([key, value]) => [key, Array.isArray(value) ? [...value] : value])) as P
  }

  function invalidatePending() {
    generation++
    const old = pending
    pending = undefined
    old?.controller.abort()
    loading.value = false
  }

  if (getCurrentInstance()) {
    onDeactivated(() => {
      // KeepAlive retains foreground page results, but an invisible polling
      // request has no reason to keep consuming a connection.
      if (pending?.silent) { invalidatePending() }
    })
  }

  if (getCurrentScope()) {
    onScopeDispose(() => {
      disposed = true
      invalidatePending()
      submitted = undefined
    })
  }

  function clearResults() {
    invalidatePending()
    submitted = undefined
    list.value = []
    total.value = 0
    loadedRowOffset.value = 0
    loading.value = false
    pageNum.value = 1
    pageSize.value = opts.defaultPageSize ?? 20
    Object.keys(query).forEach(key => delete (query as Record<string, unknown>)[key])
    Object.assign(query, snapshot(opts.session?.resetQuery ?? opts.defaultQuery))
    resultVersion.value++
    opts.session?.onReset?.()
  }

  if (opts.session) {
    watch([opts.session.key, opts.session.allowed], clearResults, { flush: 'sync' })
  }

  async function loadData(options?: { silent?: boolean }) {
    if (disposed || (opts.session && !opts.session.allowed())) { return }
    const silent = options?.silent === true
    // Background refresh never submits a draft or supersedes a user action.
    if (silent && (!submitted || pending)) { return }
    const params = silent
      ? snapshot(submitted!)
      : snapshot({ ...query, page: pageNum.value, size: pageSize.value } as Params)
    if (!silent) { submitted = snapshot(params) }
    const token = ++generation
    const previous = pending
    const controller = new AbortController()
    pending = { controller, silent }
    previous?.controller.abort()
    const isCurrent = () => !disposed && token === generation && !controller.signal.aborted && (!opts.session || opts.session.allowed())
    if (!silent) { loading.value = true }
    try {
      const res = await opts.fetchApi(params, { isCurrent, silent, signal: controller.signal })
      if (!isCurrent()) { return }
      // 静默刷新失败（fetchApi 返回 undefined）：保留现有列表，等待下一轮轮询。
      if (res === undefined) { return }
      const pageData = ('data' in res ? res.data : res) as PaginatedResult<T> | undefined
      list.value = pageData?.list ?? []
      loadedRowOffset.value = pageRowOffset(pageData?.page ?? params.page, pageData?.size ?? params.size)
      total.value = pageData?.total ?? 0
      if (!silent) { resultVersion.value += 1 }
    }
    catch (error) {
      // 静默刷新不抛错也不清数据，失败静默保留旧值。
      if (isCurrent() && !silent) { throw error }
    }
    finally {
      if (isCurrent()) {
        pending = undefined
        loading.value = false
      }
    }
  }

  function handleSearch() {
    pageNum.value = 1
    return loadData()
  }

  function resetFilters() {
    // 清空现有查询字段并恢复默认值
    Object.keys(query).forEach((key) => {
      delete (query as Record<string, unknown>)[key]
    })
    Object.assign(query, snapshot(opts.defaultQuery))
    return handleSearch()
  }

  function handlePageChange(page: number) {
    pageNum.value = page
    return loadData()
  }

  function handleSizeChange(size: number) {
    pageSize.value = size
    pageNum.value = 1
    return loadData()
  }

  if (opts.immediate !== false) {
    onMounted(loadData)
  }

  return {
    clearResults,
    list,
    total,
    loadedRowOffset,
    pageNum,
    pageSize,
    loading,
    resultVersion,
    query,
    loadData,
    handleSearch,
    resetFilters,
    handlePageChange,
    handleSizeChange,
  }
}
