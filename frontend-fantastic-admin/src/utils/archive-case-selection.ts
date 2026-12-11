import type { IdCardArchiveCase } from '@/api/modules/search'
import { isArchiveIdentityId, readEncounterIdentity } from './encounter-read-identity'
import { normalizeMedicalRecordCode } from './medical-record-code'

export function canSelectArchiveCase(item: IdCardArchiveCase, external = false): boolean {
  if (external) { return !!(normalizeMedicalRecordCode(item.bah) || normalizeMedicalRecordCode(item.sjh)) }
  const identity = readEncounterIdentity(item)
  if (!identity) { return false }
  if (item.relationState === 'LINKED') { return isArchiveIdentityId(item.archiveId) }
  return !identity.high && (item.relationState === undefined || item.relationState === 'LEGACY_LOW')
}

function identityKey(item: IdCardArchiveCase, external: boolean) {
  if (external) { return JSON.stringify([normalizeMedicalRecordCode(item.bah), normalizeMedicalRecordCode(item.sjh)]) }
  const identity = readEncounterIdentity(item)!
  return JSON.stringify([identity.bahKey, identity.shelfKey])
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
