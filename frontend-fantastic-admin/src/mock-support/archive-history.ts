import type { MockScanRecord } from './records'
import type { ArchiveSearchHistoryRecord } from '@/api/types'
import { lookupMockArchiveImages, specialArchivePatient, syntheticArchivePatients } from './archive-images'
import { demoClock } from './clock'

type MockArchiveHistoryRecord = ArchiveSearchHistoryRecord & { id: number }

/** Seed only resolvable, synthetic cases; share the exact image lookup contract. */
export function createMockArchiveHistory(scans: MockScanRecord[], clock = demoClock): MockArchiveHistoryRecord[] {
  const sharedCases = new Map<string, { bah: string, sjh: string }>()
  for (const scan of scans) {
    if (scan.uploadFlag !== 0 && /^\d+$/.test(scan.sjh) && !sharedCases.has(scan.bah)) {
      sharedCases.set(scan.bah, { bah: scan.bah, sjh: scan.sjh })
    }
  }
  const candidates = [
    { bah: specialArchivePatient.bah, sjh: '' },
    ...syntheticArchivePatients.map(patient => ({ bah: patient.bah, sjh: '' })),
    ...[...sharedCases.values()].slice(1, 9),
  ]
  const records: MockArchiveHistoryRecord[] = []
  for (const candidate of candidates) {
    const imageCount = lookupMockArchiveImages(scans, candidate.bah, candidate.sjh).length
    if (!imageCount) { continue }
    const index = records.length
    records.push({
      id: index + 1,
      ...candidate,
      success: true,
      imageCount,
      queryCount: index % 4 + 1,
      favorite: index === 0 || index === 4,
      searchedAt: clock.iso(0, index),
    })
  }
  for (const bah of ['00770000', '00770001']) {
    records.push({
      id: records.length + 1,
      bah,
      sjh: '',
      success: false,
      imageCount: 0,
      queryCount: 0,
      favorite: false,
      searchedAt: clock.iso(1),
    })
  }
  return records
}
