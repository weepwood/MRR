import { MEDICAL_RECORD_TYPES } from '@/constants/medical-record-types'
import { requiresSjhForBah, toMedicalRecordCodeSearchTerm } from '@/utils/medical-record-code'
import { pageSvg, specialPageSvg } from './image'

const usedTypes = MEDICAL_RECORD_TYPES.slice(0, 4)
export const ARCHIVE_BAH = '00800001'

export const archiveImages = Array.from({ length: 14 }, (_, index) => {
  const page = index + 1
  const type = usedTypes[index % usedTypes.length]
  return {
    id: 91000 + page,
    brxh: '991000',
    bah: ARCHIVE_BAH,
    sjh: '',
    filename: `${String(page).padStart(4, '0')}.jpg`,
    btype: type.value,
    pages: page,
    openerNo: 'scanner-mock',
    uploadDate: '2026-07-13 08:00:00',
    uploadFlag: 1,
    img_url: pageSvg(ARCHIVE_BAH, page, type.label),
  }
})

// Separate synthetic stress dossier. Build lazily so ordinary Mock startup stays cheap.
export const LARGE_ARCHIVE_BAH = '00800999'
let largeImages: typeof archiveImages | undefined
export function getLargeArchiveImages() {
  largeImages ??= Array.from({ length: 600 }, (_, index) => {
    const page = index + 1
    const type = usedTypes[index % usedTypes.length]
    return {
      ...archiveImages[0],
      id: 990600000 + page,
      bah: LARGE_ARCHIVE_BAH,
      brxh: 'synthetic-large',
      filename: `synthetic-${page}.jpg`,
      btype: type.value,
      pages: page,
      img_url: pageSvg(LARGE_ARCHIVE_BAH, page, type.label),
    }
  })
  return largeImages
}

export function findLargeArchiveImage(id: number) {
  return id >= 990600001 && id <= 990600600 ? getLargeArchiveImages().find(image => image.id === id) : undefined
}

// Supplementary dossiers intentionally stay outside the 32-patient statistics fixture.
export const syntheticArchivePatients = [
  { id: 9001, bah: ARCHIVE_BAH, name: '测试患者甲', department: '心内科', admissionTime: '2019-03-12 09:00:00' },
  { id: 9002, bah: '00800002', name: '测试患者甲', department: '普外科', admissionTime: '2020-06-08 14:30:00' },
  { id: 9003, bah: '00900001', name: '测试患者甲', department: '骨科', admissionTime: '2021-01-20 10:15:00' },
]
export const supplementalArchiveImages = syntheticArchivePatients.slice(1).flatMap((record, index) =>
  Array.from({ length: 6 }, (_, i) => {
    const page = i + 1
    const type = usedTypes[i % usedTypes.length]
    return {
      ...archiveImages[0],
      id: 90100 + index * 100 + page,
      bah: record.bah,
      brxh: String(990001 + index),
      sjh: '',
      filename: `${String(page).padStart(4, '0')}.jpg`,
      pages: page,
      btype: type.value,
      img_url: pageSvg(record.bah, page, type.label),
    }
  }),
)
export const SPECIAL_ARCHIVE_BAH = '00800003'
export const specialArchivePatient = { id: 9004, bah: SPECIAL_ARCHIVE_BAH, name: '特殊比例合成病案', department: '心内科（演示）', admissionTime: '2026-07-13 08:00:00' }
const specialArchiveImages = Array.from({ length: 8 }, (_, index) => {
  const page = index + 1
  const btype = [2, 4, 5, 7].includes(page) ? 7 : 1
  return {
    ...archiveImages[0],
    id: 92000 + page,
    bah: SPECIAL_ARCHIVE_BAH,
    brxh: 'synthetic-special',
    filename: `special-${page}.jpg`,
    pages: page,
    btype,
    img_url: specialPageSvg(SPECIAL_ARCHIVE_BAH, page, ''),
  }
})

// Separate synthetic stays. The fourth shares name and BAH but belongs to someone else.
export const historyStays = [
  { id: 9051, bah: '10800001', sjh: '88003001', name: '历史调阅示例', department: '心内科', admissionTime: '2026-03-12 14:20:08' },
  { id: 9052, bah: '10800001', sjh: '88003002', name: '历史调阅示例', department: '普外科', admissionTime: '2025-06-08 09:35' },
  { id: 9053, bah: '10800002', sjh: '88003003', name: '历史调阅示例', department: '骨科', admissionTime: '2024-01-20' },
  { id: 9054, bah: '10800001', sjh: '88003004', name: '历史调阅示例', department: '眼科', admissionTime: '2024-01-18' },
]
const historyImages = historyStays.flatMap(stay => archiveImages.slice(0, 3).map(image => ({
  ...image,
  id: stay.id * 100 + image.pages,
  brxh: String(stay.id),
  sjh: stay.sjh,
  bah: stay.bah,
  img_url: pageSvg(stay.bah, image.pages, stay.department),
})))

type Image = typeof archiveImages[number]
type SharedScan = Omit<Image, 'img_url'>

export function syntheticArchiveImages() {
  return [...archiveImages, ...supplementalArchiveImages, ...specialArchiveImages, ...historyImages]
}

export function findSyntheticArchiveImage(id: number) {
  return syntheticArchiveImages().find(image => image.id === id) ?? findLargeArchiveImage(id)
}

export function materializeArchiveImage<T extends SharedScan>(scan: T) {
  return {
    ...scan,
    img_url: (scan.bah === SPECIAL_ARCHIVE_BAH ? specialPageSvg : pageSvg)(scan.bah, scan.pages, MEDICAL_RECORD_TYPES.find(type => type.value === scan.btype)?.label ?? '未分类'),
  }
}

export function lookupMockArchiveImages(scans: SharedScan[], rawBah: unknown, rawSjh: unknown) {
  const bah = toMedicalRecordCodeSearchTerm(rawBah)
  const sjh = toMedicalRecordCodeSearchTerm(rawSjh)
  if ((!bah && !sjh) || (requiresSjhForBah(bah) && !sjh)) { return [] }
  const special = !sjh && bah === toMedicalRecordCodeSearchTerm(LARGE_ARCHIVE_BAH)
    ? getLargeArchiveImages()
    : syntheticArchiveImages()
  return [...special, ...scans].filter(row => row.uploadFlag !== 0
    && (!bah || toMedicalRecordCodeSearchTerm(row.bah) === bah)
    && (!sjh || toMedicalRecordCodeSearchTerm(row.sjh) === sjh)).map(materializeArchiveImage)
}
