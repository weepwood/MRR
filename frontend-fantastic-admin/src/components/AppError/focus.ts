import type AppError from './index.vue'

/** 重试按钮随请求卸载后才恢复焦点。用户已移到别处时保留当前焦点。 */
export function focusRetryResult(result: HTMLElement | null | undefined, error?: InstanceType<typeof AppError>) {
  if (document.activeElement !== document.body) { return }
  const container: HTMLElement | undefined = error?.$el
  const target = container?.querySelector('button') ?? result
  if (target?.isConnected) { target.focus() }
}
