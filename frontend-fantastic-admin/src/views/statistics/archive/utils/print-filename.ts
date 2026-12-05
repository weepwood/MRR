import type { GalleryImage, PatientInfo } from '../types'
import { normalizeMedicalRecordCode, requiresSjhForBah, toMedicalRecordCodeSearchTerm } from '@/utils/medical-record-code'

/** Filename components must work on Windows/macOS, without changing record codes. */
function safePart(value: unknown, fallback: string) {
  const text = Array.from(String(value ?? '').trim(), (c) => {
    const code = c.charCodeAt(0)
    return code < 32 || code === 127 || code === 92 || '<>:"/|?*'.includes(c) ? '_' : c
  }).join('')
  return text.replace(/[. ]+$/g, '').slice(0, 64) || fallback
}

export function archivePrintFilename(images: readonly GalleryImage[], patients: readonly PatientInfo[] = []) {
  const first = images[0]
  const bah = normalizeMedicalRecordCode(first?.bah)
  const sjh = normalizeMedicalRecordCode(first?.sjh) || (/^\d+$/.test(bah) && !requiresSjhForBah(bah) ? bah : '')
  // Metadata belongs to the current query. Never take the first unrelated
  // patient or fabricate a name when the lookup did not return one.
  const key = toMedicalRecordCodeSearchTerm(bah)
  const names = new Set(patients.filter(patient => key && toMedicalRecordCodeSearchTerm(patient.bah) === key)
    .map(patient => String(patient.name ?? '').trim())
    .filter(Boolean))
  const name = names.size === 1 ? [...names][0] : ''
  return `${safePart(sjh, '上架号未知')}-${safePart(bah, '病案号未知')}-${safePart(name, '姓名未知')}`
}
