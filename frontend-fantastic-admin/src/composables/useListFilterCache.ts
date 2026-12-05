/**
 * 列表页筛选状态的轻量保存（KeepAlive 瘦身配套，见 PERF-08/UX-02 一期口径）。
 *
 * records / patients / statistics 三页已改为不缓存组件实例（路由 meta.cache: false），
 * 离开页面组件即销毁；但筛选条件不应跟着丢失。本 composable 只在模块内存里按 key
 * 保存一份筛选快照，页面重挂载时在 setup 阶段读回并据此重新加载数据。
 *
 * 为什么不用 Pinia store：筛选状态是页面私有的临时 UI 状态，不跨页面共享、
 * 不需要响应式订阅或持久化，塞进全局 store 只会增加状态清理与会话隔离的负担；
 * 模块级 Map 的生命周期（刷新即失效）恰好与「离开页面再回来」的诉求一致。
 * 会话切换由 user store 同步清空并使旧组件持有的句柄失效。
 */

// 模块级 Map：同一 key 后保存的快照覆盖先前的快照，不同 key 互不影响。
const cache = new Map<string, unknown>()
let generation = 0

function clone<T>(value: T): T {
  if (typeof structuredClone === 'function') {
    return structuredClone(value)
  }
  return JSON.parse(JSON.stringify(value)) as T
}

/** 保存一份筛选快照（深拷贝，之后修改入参对象不会污染缓存）。 */
export function saveListFilterCache<T extends object>(key: string, snapshot: T): void {
  cache.set(key, clone(snapshot))
}

/** 读回筛选快照（深拷贝，修改返回值不会污染缓存）；无缓存时返回 undefined。 */
export function restoreListFilterCache<T extends object>(key: string): T | undefined {
  if (!cache.has(key)) {
    return undefined
  }
  return clone(cache.get(key)) as T
}

/** 清除指定 key 的快照；不传 key 时清空全部（主要供测试隔离使用）。 */
export function clearListFilterCache(key?: string): void {
  if (key === undefined) {
    cache.clear()
    generation++
  }
  else {
    cache.delete(key)
  }
}

/** 按 key 绑定的便捷封装，页面里以 useListFilterCache('records') 形式使用。 */
export function useListFilterCache<T extends object>(key: string) {
  const ownerGeneration = generation
  return {
    save: (snapshot: T) => { if (ownerGeneration === generation) { saveListFilterCache(key, snapshot) } },
    restore: () => ownerGeneration === generation ? restoreListFilterCache<T>(key) : undefined,
    clear: () => { if (ownerGeneration === generation) { clearListFilterCache(key) } },
  }
}
