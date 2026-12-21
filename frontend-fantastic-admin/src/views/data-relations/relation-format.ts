export function formatNumber(value: unknown) {
  if (value == null) { return '未知' }
  return Number(value).toLocaleString('zh-CN', { maximumFractionDigits: 2 })
}

export function formatPercent(value: unknown) {
  if (value == null) { return '未知' }
  if (Number(value) < 100 && Number(value) >= 99.995) { return '<100%' }
  if (Number(value) > 0 && Number(value) < 0.005) { return '<0.01%' }
  return `${formatNumber(value)}%`
}
