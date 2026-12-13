/** Transport result classification, not an assertion that the business operation succeeded. */
export function httpStatusTone(status?: string | number | null): 'success' | 'warning' | 'danger' | 'neutral' {
  const code = Number(status)
  if (!Number.isInteger(code) || code < 100 || code > 599) { return 'neutral' }
  if (code >= 500) { return 'danger' }
  if (code >= 400) { return 'warning' }
  if (code >= 200) { return 'success' }
  return 'neutral'
}
