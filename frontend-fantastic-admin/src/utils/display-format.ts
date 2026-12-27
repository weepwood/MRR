/** 系统管理页面统一日期显示；缺失或非法值不回显原文。 */
export function formatDateTime(value: unknown): string {
  if (!value) { return '—' }
  const date = new Date(String(value))
  return Number.isNaN(date.getTime()) ? '—' : date.toLocaleString('zh-CN', { hour12: false })
}

/** 千分位数字展示；缺失值按 0 处理，digits 为小数位上限（默认 0）。 */
export function formatNumber(value: number | null | undefined, digits = 0): string {
  return Number(value ?? 0).toLocaleString('zh-CN', { maximumFractionDigits: digits })
}

/** 登记计数需要区分实测为零与缺测，用于统计页及明细。 */
export function isObservedCount(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0
}

export function formatObservedCount(value: unknown) {
  return isObservedCount(value) ? formatNumber(value) : '未知'
}

/**
 * 后端整体脱敏占位符。
 *
 * 旧版本对白名单之外的日志正文一律替换为占位符，原始内容从未落盘、无法恢复；
 * 页面需要把这种情况与「渲染失败」区分开，否则会被误判为前端缺陷。
 */
const REDACTED_LOG_TEXTS = new Set([
  '[MESSAGE OMITTED]',
  '[LEGACY MESSAGE OMITTED]',
  '[ERROR MESSAGE OMITTED]',
])

export function isRedactedLogText(value: unknown): boolean {
  return typeof value === 'string' && REDACTED_LOG_TEXTS.has(value.trim())
}

export function formatFileSize(bytes?: number | null) {
  if (bytes == null || !Number.isFinite(bytes) || bytes < 0) {
    return '—'
  }
  const units = ['B', 'KB', 'MB', 'GB', 'TB', 'PB']
  let size = bytes
  let unit = 0
  while (size >= 1024 && unit < units.length - 1) {
    size /= 1024
    unit++
  }
  return `${size.toFixed(unit === 0 || size >= 100 ? 0 : size >= 10 ? 1 : 2)} ${units[unit]}`
}

export function formatDurationSeconds(value?: number | null) {
  if (typeof value !== 'number' || !Number.isFinite(value) || value < 0) { return '暂无数据' }
  if (value < 60) { return `${Math.floor(value)} 秒` }
  const days = Math.floor(value / 86_400)
  const hours = Math.floor(value % 86_400 / 3_600)
  const minutes = Math.floor(value % 3_600 / 60)
  return [days ? `${days} 天` : '', hours ? `${hours} 小时` : '', minutes ? `${minutes} 分钟` : ''].filter(Boolean).slice(0, 2).join(' ')
}
