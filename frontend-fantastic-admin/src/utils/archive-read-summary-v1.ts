import { isArchiveIdentityId, readEncounterIdentity } from './encounter-read-identity'

const identityStates = ['NOT_OBSERVED', 'MASTER_NOT_FOUND', 'REVIEW_REQUIRED', 'UNIQUE_OBSERVED'] as const
const patientStates = ['NOT_OBSERVED', 'REVIEW_REQUIRED', 'UNLINKED', 'LINKED'] as const
const registrationStates = ['NOT_OBSERVED', 'IDENTITY_REVIEW_REQUIRED', 'LIMIT_REACHED', 'NO_LINKED_STATISTICS', 'MULTIPLE_LINKED_SOURCES', 'EVIDENCE_CONFLICT', 'MULTIPLE_OBSERVED_SOURCES', 'INVALID_STATISTICS', 'SINGLE_SOURCE_CANDIDATE'] as const
const imageStates = ['NOT_OBSERVED', 'REVIEW_REQUIRED', 'LINKED_ROWS_OBSERVED', 'LIMIT_REACHED'] as const
const boxStates = ['NOT_OBSERVED', 'REVIEW_REQUIRED', 'NO_LINKED_ROWS', 'LINKED_ROWS_OBSERVED', 'LIMIT_REACHED'] as const

export type ArchiveReadSummaryScope = 'IDENTITY_ONLY' | 'RELATION_STATUS'
export interface ArchiveReadSummaryV1 {
  schemaVersion: 1
  scope: ArchiveReadSummaryScope
  identity: {
    state: typeof identityStates[number]
    archiveId: string | null
    bah: string | null
    sjh: string | null
  }
  relations: ArchiveRelationStatusV1 | null
}
export interface ArchiveRelationStatusV1 {
  patientState: typeof patientStates[number]
  registrationState: typeof registrationStates[number]
  statisticsLinkedCountLowerBound: number | null
  imageState: typeof imageStates[number]
  activeLinkedRowCount: number | null
  activeLinkedRowCountLowerBound: number | null
  boxState: typeof boxStates[number]
  boxLinkedCountLowerBound: number | null
}

function shape(value: unknown, keys: string[]): value is Record<string, unknown> {
  return !!value && typeof value === 'object' && !Array.isArray(value)
    && Object.keys(value).length === keys.length && keys.every(key => Object.hasOwn(value, key))
}
function oneOf<T extends string>(value: unknown, options: readonly T[]): value is T {
  return typeof value === 'string' && (options as readonly string[]).includes(value)
}
function count(value: unknown, maximum: number): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 && value <= maximum
}
function registrationValid(state: ArchiveRelationStatusV1['registrationState'], n: unknown): boolean {
  if (state === 'NOT_OBSERVED') { return n === null }
  if (state === 'IDENTITY_REVIEW_REQUIRED') { return n === null || count(n, 51) }
  if (!count(n, 51)) { return false }
  if (state === 'NO_LINKED_STATISTICS') { return n === 0 }
  if (state === 'MULTIPLE_LINKED_SOURCES') { return n >= 2 && n < 51 }
  if (state === 'LIMIT_REACHED') { return n === 1 || n === 51 }
  return n === 1
}

function relationsValid(value: unknown): value is ArchiveRelationStatusV1 {
  if (!shape(value, ['patientState', 'registrationState', 'statisticsLinkedCountLowerBound', 'imageState', 'activeLinkedRowCount', 'activeLinkedRowCountLowerBound', 'boxState', 'boxLinkedCountLowerBound'])
    || !oneOf(value.patientState, patientStates) || !oneOf(value.registrationState, registrationStates)
    || !oneOf(value.imageState, imageStates) || !oneOf(value.boxState, boxStates)
    || !registrationValid(value.registrationState, value.statisticsLinkedCountLowerBound)) { return false }
  const exact = value.activeLinkedRowCount
  const lower = value.activeLinkedRowCountLowerBound
  const imageValid = value.imageState === 'LINKED_ROWS_OBSERVED'
    ? count(exact, 1000) && lower === exact
    : value.imageState === 'LIMIT_REACHED' ? exact === null && lower === 1001 : exact === null && lower === null
  const boxes = value.boxLinkedCountLowerBound
  const boxValid = value.boxState === 'LINKED_ROWS_OBSERVED'
    ? count(boxes, 50) && boxes > 0
    : value.boxState === 'NO_LINKED_ROWS' ? boxes === 0 : value.boxState === 'LIMIT_REACHED' ? boxes === 51 : boxes === null
  return imageValid && boxValid
}

/** Candidate response validator, not an access decision. No fallback to legacy attributes. */
export function parseArchiveReadSummaryV1(value: unknown, requestedId: string, requestedScope: ArchiveReadSummaryScope): ArchiveReadSummaryV1 | null {
  if (!isArchiveIdentityId(requestedId) || !oneOf(requestedScope, ['IDENTITY_ONLY', 'RELATION_STATUS'])
    || !shape(value, ['schemaVersion', 'scope', 'identity', 'relations']) || value.schemaVersion !== 1 || value.scope !== requestedScope
    || !shape(value.identity, ['state', 'archiveId', 'bah', 'sjh']) || !oneOf(value.identity.state, identityStates)) { return null }
  const identity = value.identity
  if (identity.state !== 'UNIQUE_OBSERVED') {
    if (identity.archiveId !== null || identity.bah !== null || identity.sjh !== null || value.relations !== null) { return null }
  }
  else if (identity.archiveId !== requestedId || typeof identity.bah !== 'string'
    || (identity.sjh !== null && typeof identity.sjh !== 'string')
    || !readEncounterIdentity(identity)
    || (requestedScope === 'IDENTITY_ONLY' ? value.relations !== null : !relationsValid(value.relations))) { return null }
  return value as unknown as ArchiveReadSummaryV1
}
