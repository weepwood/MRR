export function formatFileSize(value?: number | null) {
  if (!value || value <= 0) {
    return '-'
  }
  if (value < 1024) {
    return `${value} B`
  }
  if (value < 1024 * 1024) {
    return `${(value / 1024).toFixed(1)} KB`
  }
  if (value < 1024 ** 3) { return `${(value / 1024 ** 2).toFixed(1)} MB` }
  if (value < 1024 ** 4) { return `${(value / 1024 ** 3).toFixed(2)} GB` }
  return `${(value / 1024 ** 4).toFixed(2)} TB`
}
