import type { createDemoRecords } from './records'
import { UNSCANNED_ARCHIVE_TYPE } from '@/constants/archive-types'

type DemoRecords = ReturnType<typeof createDemoRecords>
const normalize = (value: unknown) => String(value ?? '').trim().toLowerCase()

/** Shared projection for the statistics list and both CSV export paths. */
export function demoStatisticsRows({ patients, scans }: DemoRecords) {
  const byArchive = new Map(patients.map(patient => [patient.id, patient]))
  return scans.map((scan) => {
    const patient = scan.archiveId == null ? undefined : byArchive.get(scan.archiveId)
    // Do not fabricate a match for a missing or inconsistent archive relation.
    const linked = patient?.bah === scan.bah && patient.brxh === scan.brxh ? patient : undefined
    return {
      id: scan.id,
      bah: scan.bah,
      cid: `CID-${String(scan.id).padStart(5, '0')}`,
      openerNo: scan.openerNo,
      date: scan.uploadDate.slice(0, 10),
      type: scan.uploadFlag === 0 ? UNSCANNED_ARCHIVE_TYPE : '住院病案',
      pages: scan.pages,
      sjh: scan.sjh,
      patientName: linked?.name ?? '',
      patientId: linked?.brxh ?? '',
      inpatientDepartment: linked?.department ?? '',
      dischargeDate: linked?.dischargeDate ?? '',
    }
  })
}

function searchCode(value: unknown) {
  const text = normalize(value)
  return /^\d+$/.test(text) ? text.replace(/^0+(?=\d)/, '') : text
}

export function calendarDay(value: unknown) {
  const parts = /^(\d{4})[-/.](\d{1,2})[-/.](\d{1,2})$/.exec(normalize(value))
  if (!parts) { return undefined }
  const day = `${parts[1]}-${parts[2].padStart(2, '0')}-${parts[3].padStart(2, '0')}`
  const parsed = new Date(day)
  return Number.isFinite(parsed.getTime()) && parsed.toISOString().startsWith(day) ? day : undefined
}

export function filterDemoStatistics(records: DemoRecords, query: Record<string, unknown>) {
  const keyword = normalize(query.keyword)
  const bah = searchCode(query.bah)
  const sjh = searchCode(query.sjh)
  const type = String(query.type ?? '').trim()
  const startDate = calendarDay(query.startDate)
  const endDate = calendarDay(query.endDate)
  if ((normalize(query.startDate) && !startDate) || (normalize(query.endDate) && !endDate)) { return [] }
  return demoStatisticsRows(records).filter(row =>
    (!keyword || [row.bah, row.sjh, row.cid, row.openerNo, row.date, row.type, row.patientName, row.patientId, row.inpatientDepartment, row.dischargeDate].some(value => normalize(value).includes(keyword)))
    && (!bah || normalize(row.bah).includes(bah))
    && (!sjh || normalize(row.sjh).includes(sjh))
    && (!type || row.type === type)
    && (!startDate || row.date >= startDate)
    && (!endDate || row.date <= endDate),
  )
}
