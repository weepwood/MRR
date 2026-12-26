/**
 * 应用开关和系统减少动态效果偏好共同决定是否播放空间动效。
 */
export function isMotionEnabled(): boolean {
  const appEnabled = typeof document === 'undefined' || document.documentElement.dataset.motion !== 'off'
  const reduced = typeof window !== 'undefined'
    && typeof window.matchMedia === 'function'
    && window.matchMedia('(prefers-reduced-motion: reduce)').matches
  return appEnabled && !reduced
}

/** Web Animations 需要数值时长与已解析的曲线，跟随当前元素的主题和动效偏好。 */
export function switchTiming(element: Element, size: 'move' | 'overlay') {
  if (!isMotionEnabled()) { return }
  const style = getComputedStyle(element)
  const time = style.getPropertyValue(`--mrr-motion-${size}`).trim()
  const easing = style.getPropertyValue('--mrr-ease-switch').trim()
  if (!/^(?:\d+|\d*\.\d+)m?s$/.test(time)) { return }
  const duration = Number.parseFloat(time) * (time.endsWith('ms') ? 1 : 1000)
  if (!Number.isFinite(duration) || duration <= 0 || !easing) { return }
  return { duration, easing }
}
