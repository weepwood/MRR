import { describe, expect, it } from 'vitest'
import contract from '../../../../backend-repo/src/test/resources/contracts/encounter-read-identity-v1.json'
import { isArchiveIdentityId, observeImageEncounter, readEncounterIdentity, sameReadEncounter } from '../encounter-read-identity'

describe('read-side encounter identity', () => {
  it('matches the shared Java identity contract', () => {
    for (const row of contract.identities) {
      expect(readEncounterIdentity(row), row.label).toEqual(row.expected)
    }
  })

  it('matches the shared Java archive ID contract', () => {
    for (const row of contract.archiveIds) {
      expect(isArchiveIdentityId(row.value), String(row.value)).toBe(row.valid)
    }
  })

  it('uses the 10000000 boundary and treats leading zeroes as comparison only', () => {
    const low = readEncounterIdentity({ bah: '0009999999', sjh: '' })!
    expect(low).toMatchObject({ bah: '0009999999', bahKey: '9999999', shelfKey: '9999999', high: false })
    expect(sameReadEncounter(low, readEncounterIdentity({ bah: '9999999', sjh: '09999999' }))).toBe(true)
    expect(readEncounterIdentity({ bah: '10000000' })).toBeNull()
    expect(readEncounterIdentity({ bah: '010000000', sjh: '020000001' })).toMatchObject({ high: true, shelfKey: '20000001' })
  })

  it('rejects malformed codes, contradictory low shelves and numeric JSON fields', () => {
    for (const row of [
      {},
      { bah: '0' },
      { bah: '123', sjh: '456' },
      { bah: '123', sjh: '0' },
      { bah: 'ABC' },
      { bah: 123 },
      { bah: '123', sjh: 123 },
      { bah: '100000000', sjh: '1' },
      { bah: '10000001', sjh: 'ABC' },
    ]) { expect(readEncounterIdentity(row)).toBeNull() }
  })

  it('preserves bigint strings, rejects numbers and overflow', () => {
    for (const id of ['1', '9007199254740993', '9223372036854775807']) { expect(isArchiveIdentityId(id)).toBe(true) }
    for (const id of [1, '0', '01', '', '9223372036854775808', '10000000000000000000', '1e3', null]) { expect(isArchiveIdentityId(id)).toBe(false) }
  })

  it('requires every returned scan to agree and never fills a missing BAH', () => {
    const query = { bah: '10000001', sjh: '20000001' }
    const row = { bah: '010000001', sjh: '020000001' }
    expect(observeImageEncounter([row, query], query)).toMatchObject({ bahKey: '10000001', shelfKey: '20000001' })
    for (const rows of [
      [],
      [row, { bah: '10000002', sjh: '20000001' }],
      [row, { bah: '10000001', sjh: '20000002' }],
      [row, { sjh: '20000001' }],
    ]) { expect(observeImageEncounter(rows, query)).toBeNull() }
  })

  it('requires explicit returned shelf for a shelf query, but not an implicit low BAH query', () => {
    const rows = [{ bah: '123', sjh: '' }, { bah: '00000123', sjh: '123' }]
    expect(observeImageEncounter(rows, { bah: '123' })).toMatchObject({ high: false })
    expect(observeImageEncounter(rows, { sjh: '123' })).toBeNull()
    expect(observeImageEncounter([{ bah: '123', sjh: '123' }], { sjh: '456' })).toBeNull()
    expect(observeImageEncounter([{ bah: '123', sjh: '123' }], { sjh: '00000123' })).toMatchObject({ high: false })
  })
})
