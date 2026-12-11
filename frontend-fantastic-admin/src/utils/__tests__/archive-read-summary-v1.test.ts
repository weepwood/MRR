import type { ArchiveReadSummaryScope } from '../archive-read-summary-v1'
import { describe, expect, it } from 'vitest'
import contract from '../../../../backend-repo/src/test/resources/contracts/archive-read-summary-v1.json'
import { parseArchiveReadSummaryV1 } from '../archive-read-summary-v1'

const id = '9007199254740993'
const normal = contract[1].response
const parse = (value: unknown) => parseArchiveReadSummaryV1(value, id, 'RELATION_STATUS')

describe('candidate archive read summary v1', () => {
  it('accepts all shared Java contract fixtures', () => {
    for (const row of contract) {
      expect(parseArchiveReadSummaryV1(row.response, id, row.response.scope as ArchiveReadSummaryScope), row.label).toEqual(row.response)
    }
  })

  it('rejects wrong version, target, scope, numeric or invalid id', () => {
    for (const value of [
      { ...normal, schemaVersion: 2 },
      { ...normal, scope: 'IDENTITY_ONLY' },
      { ...normal, identity: { ...normal.identity, archiveId: '42' } },
      { ...normal, identity: { ...normal.identity, archiveId: Number(id) } },
      { ...normal, identity: { ...normal.identity, bah: '123', sjh: '456' } },
    ]) { expect(parse(value)).toBeNull() }
    expect(parseArchiveReadSummaryV1(normal, '01', 'RELATION_STATUS')).toBeNull()
  })

  it('rejects unexpected source fields or disclosure on missing master', () => {
    expect(parse({ ...normal, relations: { ...normal.relations, sourceId: '37' } })).toBeNull()
    expect(parse({ ...normal, identity: { ...normal.identity, state: 'REVIEW_REQUIRED' } })).toBeNull()
    expect(parse({ ...normal, identity: { state: 'MASTER_NOT_FOUND', archiveId: null, bah: null, sjh: null } })).toBeNull()
    expect(parseArchiveReadSummaryV1({ ...normal, scope: 'IDENTITY_ONLY' }, id, 'IDENTITY_ONLY')).toBeNull()
  })

  it('rejects ambiguous counts and invented authority states', () => {
    for (const delta of [
      { patientState: 'CONFIRMED' },
      { registrationState: 'SINGLE_SOURCE_CANDIDATE', statisticsLinkedCountLowerBound: 2 },
      { registrationState: 'NOT_OBSERVED', statisticsLinkedCountLowerBound: 0 },
      { imageState: 'LIMIT_REACHED', activeLinkedRowCount: 1001, activeLinkedRowCountLowerBound: 1001 },
      { imageState: 'NOT_OBSERVED', activeLinkedRowCount: 0, activeLinkedRowCountLowerBound: 0 },
      { activeLinkedRowCount: -1 },
      { boxState: 'NO_LINKED_ROWS', boxLinkedCountLowerBound: 1 },
      { boxState: 'MISSING' },
    ]) { expect(parse({ ...normal, relations: { ...normal.relations, ...delta } })).toBeNull() }
  })
})
