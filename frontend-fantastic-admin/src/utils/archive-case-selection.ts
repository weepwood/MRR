import type { IdCardArchiveCase } from '@/api/modules/search'
import { normalizeMedicalRecordCode, requiresSjhForBah, toMedicalRecordCodeSearchTerm } from './medical-record-code'

export function canSelectArchiveCase(item: IdCardArchiveCase, external = false): boolean {
  if (external) { return !!(normalizeMedicalRecordCode(item.bah) || normalizeMedicalRecordCode(item.sjh)) }
  const bah = toMedicalRecordCodeSearchTerm(item.bah)
  const sjh = toMedicalRecordCodeSearchTerm(item.sjh)
  if (!/^[1-9]\d{0,7}$/.test(bah) || item.relationState === 'REVIEW_REQUIRED') { return false }
  if (requiresSjhForBah(bah)) {
    return item.relationState === 'LINKED' && /^[1-9]\d{0,7}$/.test(sjh) && /^[1-9]\d*$/.test(item.archiveId || '')
  }
  if (item.relationState === 'LINKED' && !/^[1-9]\d*$/.test(item.archiveId || '')) { return false }
  return (item.relationState === undefined || item.relationState === 'LEGACY_LOW' || item.relationState === 'LINKED')
    && (!sjh || sjh === bah)
}

function identityKey(item: IdCardArchiveCase, external: boolean) {
  const bah = external ? normalizeMedicalRecordCode(item.bah) : toMedicalRecordCodeSearchTerm(item.bah)
  const sjh = external ? normalizeMedicalRecordCode(item.sjh) : requiresSjhForBah(bah) ? toMedicalRecordCodeSearchTerm(item.sjh) : bah
  return JSON.stringify([bah, sjh])
}

export function selectableArchiveCases(cases: IdCardArchiveCase[], external = false) {
  const groups = new Map<string, IdCardArchiveCase[]>()
  for (const item of cases) {
    if (!canSelectArchiveCase(item, external)) { continue }
    const key = identityKey(item, external)
    const existing = groups.get(key)
    if (existing) {
      existing.push(item)
    }
    else { groups.set(key, [item]) }
  }
  return [...groups.values()].filter(rows => rows.length === 1).map(rows => rows[0]!)
}

/** Explicit route identity must not silently fall back to another encounter. */
export function chooseArchiveCase(cases: IdCardArchiveCase[], bah = '', sjh = '', external = false) {
  const unique = selectableArchiveCases(cases, external)
  if (!bah && !sjh) { return unique[0] }
  const matches = unique.filter(item => normalizeMedicalRecordCode(item.bah) === bah
    && normalizeMedicalRecordCode(item.sjh) === sjh)
  return matches.length === 1 ? matches[0] : undefined
}
