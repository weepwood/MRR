import { getCurrentInstance, getCurrentScope, onActivated, onDeactivated, onScopeDispose, ref } from 'vue'

export interface QueryContext {
  signal: AbortSignal
  isCurrent: () => boolean
  silent: boolean
}

/** 每个可独立重试的读取区域创建一个实例。轮询让位于前台查询，不用于写入或导出。 */
export function useLatestQuery(allowed: () => boolean) {
  const loading = ref(false)
  let pending: { controller: AbortController, silent: boolean } | undefined
  let disposed = false
  let inactive = false

  function cancel() {
    const previous = pending
    pending = undefined
    loading.value = false
    previous?.controller.abort()
  }

  if (getCurrentInstance()) {
    onDeactivated(() => {
      inactive = true
      if (pending?.silent) { cancel() }
    })
    onActivated(() => { inactive = false })
  }
  if (getCurrentScope()) {
    onScopeDispose(() => {
      disposed = true
      cancel()
    })
  }

  async function run<T>(
    request: (context: QueryContext) => Promise<T>,
    apply: (value: T) => void,
    options: { silent?: boolean, onError?: (error: unknown) => void } = {},
  ) {
    const silent = options.silent === true
    if (disposed || !allowed() || (silent && (inactive || pending))) { return }
    const previous = pending
    const controller = new AbortController()
    const owner = { controller, silent }
    pending = owner
    const isCurrent = () => pending === owner && !controller.signal.aborted && allowed()
    try {
      loading.value = !silent
      previous?.controller.abort()
      if (!isCurrent()) { return }
      const value = await request({ signal: controller.signal, isCurrent, silent })
      if (isCurrent()) { apply(value) }
    }
    catch (error) {
      if (!isCurrent()) { return }
      // Promise.all 中一个请求失败时，同组其余请求也不再需要。
      controller.abort()
      if (pending !== owner || !allowed() || silent) { return }
      if (!options.onError) { throw error }
      options.onError(error)
    }
    finally {
      if (pending === owner) {
        pending = undefined
        loading.value = false
      }
    }
  }

  return { loading, run, cancel }
}
