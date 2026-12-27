/** 仅识别演示服务主动声明的缺失能力。不能把普通 503、断网或现场配置错误归入演示态。 */
export function isDemoUnavailable(payload: unknown): boolean {
  // Vite 插件注入布尔值，Vitest 和部分构建配置保留字符串。
  if (String(import.meta.env.VITE_BUILD_MOCK) !== 'true') { return false }
  return (payload as { meta?: { reasonCode?: unknown } } | null)?.meta?.reasonCode === 'DEMO_UNAVAILABLE'
}
