import type { PatientImportWarnings } from '@/api/modules/patients'

const clock = /^(?:[01]?\d|2[0-3]):[0-5]\d(?::[0-5]\d(?:\.\d{1,9})?)?$/
const timestamp = /^\d{4}-\d{2}-\d{2} (?:[01]?\d|2[0-3]):[0-5]\d(?::[0-5]\d)?$/

export function admissionTimeError(date: string | null, value: string | null) {
  const time = value?.trim()
  if (!time || timestamp.test(time)) { return '' }
  if (clock.test(time)) { return date ? '' : '仅填写时分时，请同时填写入院日期' }
  return '请填写有效的入院时间，如 09:30 或 2026-01-01 09:30:00'
}

// Match the legacy patient date token in SearchMapper. Never shift a source day to local time.
export function admissionDay(value?: string | null) {
  const token = value?.trim().split(/[ T]/, 1)[0]
  const parts = token && /^(\d{4})[-/](\d{1,2})[-/](\d{1,2})$/.exec(token)
  if (!parts || parts[1] === '0000') { return '' }
  const day = `${parts[1]}-${parts[2].padStart(2, '0')}-${parts[3].padStart(2, '0')}`
  const parsed = new Date(day)
  return Number.isFinite(parsed.getTime()) && parsed.toISOString().startsWith(day) ? day : ''
}

export function admissionDifference(date?: string | null, value?: string | null) {
  const day = admissionDay(value)
  if (!date || !day || day === date) { return '' }
  return date.slice(0, 4) === day.slice(0, 4) ? '跨日' : '跨年'
}

export function patientSourceHint(date: string | null, value: string | null, shelf: string) {
  return [
    admissionDifference(date, value) && '入院日期与时间跨日，请核对',
    shelf.trim().length > 8 && '上架号超过 8 位，仅保留来源',
  ].filter(Boolean).join(' · ')
}

export function patientImportHint(warnings?: PatientImportWarnings | null) {
  if (!warnings) { return '' }
  const { dateConflictRows, sourceOnlyShelfRows } = warnings
  return [
    dateConflictRows > 0 && `入院日期与时间跨日 ${dateConflictRows} 行`,
    sourceOnlyShelfRows > 0 && `上架号超过 8 位 ${sourceOnlyShelfRows} 行（仅保留来源）`,
  ].filter(Boolean).join(' · ')
}
