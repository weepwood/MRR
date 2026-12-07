import { describe, expect, it } from 'vitest'
import { findSyntheticArchiveImage, lookupMockArchiveImages, SPECIAL_ARCHIVE_BAH, specialArchivePatient, syntheticArchiveImages, syntheticArchivePatients } from './archive-images'
import { createDemoRecords } from './records'

describe('synthetic archive fixture integrity', () => {
  it('uses unique image IDs and connects each sample patient to visible images', () => {
    const records = createDemoRecords()
    const all = [...syntheticArchiveImages(), ...records.scans]
    expect(new Set(all.map(row => row.id)).size).toBe(all.length)
    for (const patient of [...syntheticArchivePatients, specialArchivePatient]) {
      const images = lookupMockArchiveImages(records.scans, patient.bah, '')
      expect(images.length).toBeGreaterThan(0)
      expect(images.every(image => image.bah === patient.bah)).toBe(true)
    }
    for (const scan of records.scans.filter(row => row.uploadFlag !== 0 && /^\d+$/.test(row.sjh))) {
      const images = lookupMockArchiveImages(records.scans, scan.bah, scan.sjh)
      expect(images.map(row => row.id)).toEqual([scan.id])
      expect(records.patients.some(patient => patient.id === scan.archiveId && patient.bah === scan.bah)).toBe(true)
    }
  })

  it('preserves ambiguity, empty and unavailable-image boundaries', () => {
    const { scans } = createDemoRecords()
    expect(lookupMockArchiveImages(scans, '', '')).toEqual([])
    expect(lookupMockArchiveImages(scans, '26070000', '')).toEqual([])
    expect(lookupMockArchiveImages(scans, '00800001', '90000001')).toEqual([])
    expect(lookupMockArchiveImages(scans, '', '90000016')).toEqual([])
    expect(lookupMockArchiveImages(scans, '00770000', '')).toEqual([])
  })

  it('preserves distinct special image geometry through the lookup and ID routes', () => {
    const images = lookupMockArchiveImages([], SPECIAL_ARCHIVE_BAH, '')
    expect(images).toHaveLength(8)
    for (const [page, width, height] of [[2, 3200, 400], [4, 1600, 900], [5, 600, 3200], [7, 4800, 400]]) {
      const image = images.find(row => row.pages === page)!
      const svg = decodeURIComponent(image.img_url)
      expect(svg).toContain(`width="${width}" height="${height}"`)
      expect(svg).toContain('非真实病案')
      expect(findSyntheticArchiveImage(image.id)?.bah).toBe(SPECIAL_ARCHIVE_BAH)
    }
  })

  it('finds the large fixture by image ID without a prior search', () => {
    expect(findSyntheticArchiveImage(990600600)?.pages).toBe(600)
    const rows = lookupMockArchiveImages([], '00800999', '')
    expect(rows).toHaveLength(600)
    expect(new Set(rows.map(row => row.id)).size).toBe(600)
    expect(rows.at(-1)?.img_url).toContain('data:image/svg+xml')
    expect(findSyntheticArchiveImage(990600601)).toBeUndefined()
  })
})
