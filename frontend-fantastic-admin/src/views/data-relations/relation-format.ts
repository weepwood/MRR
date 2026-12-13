export function formatNumber(value: unknown) {
  if (value == null) { return '未知' }
  return Number(value).toLocaleString('zh-CN', { maximumFractionDigits: 2 })
}

export function formatPercent(value: unknown) {
  if (value == null) { return '未知' }
  return `${formatNumber(value)}%`
}
