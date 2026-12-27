import type { Ref } from 'vue'
import type { QueryContext } from './useLatestQuery'
import type { ApiResult, PaginatedResult } from '@/api/types'
import { getCurrentScope, onMounted, onScopeDispose, reactive, ref, watch } from 'vue'
import { pageRowOffset } from '@/utils/table-sequence'
import { useLatestQuery } from './useLatestQuery'

/**
 * CRUD 列表通用 composable。
 *
 * 分页、提交快照和清空由列表维护，请求归属由 useLatestQuery 管理。
 * fetchApi 应把 signal 传给 API，更新额外的页面状态前检查 isCurrent()。
 * 静默刷新只使用上次提交的参数，失败时保留已有结果。
 *
 * @param opts.fetchApi 分页读取函数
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
 *   fetchApi: (params, { signal }) => recordsApi.getList(params, signal),
 *   defaultQuery: { bah: '', btype: undefined },
 * })
 * ```
 */
interface CrudListOptions<T, Q extends Record<string, any>> {
  fetchApi: (params: Q & { page: number, size: number }, context: QueryContext) => Promise<CrudFetchResult<T>>
  defaultQuery: Q
  immediate?: boolean
  defaultPageSize?: number
  session?: { key: () => string, allowed: () => boolean, onReset?: () => void, resetQuery?: Q }
}

type CrudFetchResult<T> = ApiResult<PaginatedResult<T>> | PaginatedResult<T> | undefined

export function useCrudList<T, Q extends Record<string, any>>(opts: CrudListOptions<T, Q>) {
  const list = ref<T[]>([]) as Ref<T[]>
  const total = ref(0)
  const loadedRowOffset = ref(0)
  const pageNum = ref(1)
  const pageSize = ref(opts.defaultPageSize ?? 20)
  const requests = useLatestQuery(() => opts.session?.allowed() ?? true)
  /**
   * 结果代次：只在「非静默」请求的结果写入列表后 +1。传给 MrrDataTablePanel 的 result-key，
   * 用户发起的查询、翻页会让新结果逐行淡入；30 秒静默轮询不加，避免阅读时整表周期性闪动。
   */
  const resultVersion = ref(0)
  const query = reactive(snapshot(opts.defaultQuery)) as Q
  type Params = Q & { page: number, size: number }
  let submitted: Params | undefined

  // List queries are flat DTOs of scalar values and arrays (e.g. date ranges).
  // Copy arrays as well so an in-place draft edit cannot change a submitted query.
  function snapshot<P extends Record<string, any>>(params: P): P {
    return Object.fromEntries(Object.entries(params).map(([key, value]) => [key, Array.isArray(value) ? [...value] : value])) as P
  }

  if (getCurrentScope()) {
    onScopeDispose(() => { submitted = undefined })
  }

  function clearResults() {
    requests.cancel()
    submitted = undefined
    list.value = []
    total.value = 0
    loadedRowOffset.value = 0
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

  async function loadData(options?: { silent?: boolean, reuseSubmitted?: boolean }) {
    const silent = options?.silent === true
    // 返回列表或重试需要前台加载反馈，但和轮询一样不应提交筛选草稿。
    const reuseSubmitted = silent || options?.reuseSubmitted === true
    if (reuseSubmitted && !submitted) { return }
    const params = reuseSubmitted
      ? snapshot(submitted!)
      : snapshot({ ...query, page: pageNum.value, size: pageSize.value } as Params)
    await requests.run((context) => {
      if (!reuseSubmitted) { submitted = snapshot(params) }
      return opts.fetchApi(params, context)
    }, (res) => {
      // 静默刷新失败时 fetchApi 可返回 undefined，保留上一轮结果。
      if (res === undefined) { return }
      const pageData = ('data' in res ? res.data : res) as PaginatedResult<T> | undefined
      list.value = pageData?.list ?? []
      loadedRowOffset.value = pageRowOffset(pageData?.page ?? params.page, pageData?.size ?? params.size)
      total.value = pageData?.total ?? 0
      if (!silent) { resultVersion.value += 1 }
    }, { silent })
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
    loading: requests.loading,
    resultVersion,
    query,
    loadData,
    handleSearch,
    resetFilters,
    handlePageChange,
    handleSizeChange,
  }
}
