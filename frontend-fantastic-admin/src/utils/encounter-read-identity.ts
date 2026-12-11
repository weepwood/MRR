import { normalizeMedicalRecordCode, requiresSjhForBah, toMedicalRecordCodeSearchTerm } from './medical-record-code'

export { isPositiveBigintId as isArchiveIdentityId } from './positive-bigint-id'

interface EncounterCodes {
  bah?: unknown
  sjh?: unknown
}

export interface EncounterReadIdentity {
  bah: string
  sjh: string
  bahKey: string
  shelfKey: string
  high: boolean
}

function codeKey(value: unknown): string | null {
  if (value == null) { return '' }
  if (typeof value !== 'string') { return null }
  // Same ASCII whitespace contract as Java; do not trim invisible Unicode/control characters.
  const match = /^[ \t\r\n\f\v]*(?:(\d+)[ \t\r\n\f\v]*)?$/.exec(value)
  if (!match || match[0] !== value) { return null }
  const key = toMedicalRecordCodeSearchTerm(match[1] ?? '')
  return !key || /^[1-9]\d{0,7}$/.test(key) ? key : null
}

/** Read-side identity only, not evidence of association or permission. */
export function readEncounterIdentity(value: EncounterCodes | null | undefined): EncounterReadIdentity | null {
  if (!value) { return null }
  const bahKey = codeKey(value.bah)
  const sjhKey = codeKey(value.sjh)
  if (!bahKey || sjhKey === null) { return null }
  const high = requiresSjhForBah(bahKey)
  if (high ? !sjhKey : !!sjhKey && sjhKey !== bahKey) { return null }
  return {
    bah: normalizeMedicalRecordCode(value.bah),
    sjh: normalizeMedicalRecordCode(value.sjh),
    bahKey,
    shelfKey: high ? sjhKey : bahKey,
    high,
  }
}

export function sameReadEncounter(a: EncounterReadIdentity, b: EncounterReadIdentity | null): boolean {
  return !!b && a.bahKey === b.bahKey && a.shelfKey === b.shelfKey
}

/**
 * All returned scans must have one usable identity and agree with submitted
 * effective query keys. Never fill a missing source BAH from the request.
 * A shelf-only request additionally requires explicit shelf evidence per row.
 */
export function observeImageEncounter(rows: readonly EncounterCodes[], requested: EncounterCodes): EncounterReadIdentity | null {
  const first = readEncounterIdentity(rows[0])
  const bah = codeKey(requested.bah)
  const sjh = codeKey(requested.sjh)
  if (!first || bah === null || sjh === null || (!bah && !sjh)) { return null }
  if (bah && bah !== first.bahKey) { return null }
  if (first.high && !sjh) { return null }
  if (sjh && sjh !== first.shelfKey) { return null }
  return rows.every(row => sameReadEncounter(first, readEncounterIdentity(row))
    && (!sjh || codeKey(row.sjh) === sjh))
    ? first
    : null
}
