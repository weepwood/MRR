import { describe, expect, it } from 'vitest'
import { createDemoClock } from './clock'
import { demoCsv } from './data-exchange'
import { createDemoRecords } from './records'
import { demoStatisticsRows, filterDemoStatistics } from './statistics'

const records = () => createDemoRecords(createDemoClock(new Date(2026, 11, 8, 12)))

describe('synthetic statistics projection', () => {
  it('links all 64 rows to stable synthetic patients, dates and scan identities', () => {
    const source = records()
    const rows = demoStatisticsRows(source)
    expect(rows).toHaveLength(64)
    expect(new Set(rows.map(row => row.id)).size).toBe(64)
    expect(new Set(rows.map(row => row.patientId)).size).toBe(32)
    expect(rows[0]).toMatchObject({ patientName: '演示患者甲', patientId: '320001', inpatientDepartment: '心内科', dischargeDate: '2026-12-07', bah: '26070000', sjh: '90000001', type: '住院病案' })
    expect(rows[1].patientId).toBe(rows[0].patientId)
    expect(rows[15].type).toBe('未扫描')
    expect(rows[7].sjh).toBe('INVALID-8')
    for (const row of rows) {
      const patient = source.patients.find(p => p.brxh === row.patientId)!
      expect(row.patientName).toBe(patient.name)
      expect(row.inpatientDepartment).toBe(patient.department)
      expect(row.dischargeDate >= patient.admissiontime.slice(0, 10) && row.dischargeDate <= row.date).toBe(true)
    }
  })
  it('filters names, IDs, departments, dates, device IDs and type with the same projection', () => {
    const source = records()
    for (const keyword of ['演示患者甲', '320001', '心内科', 'CID-00001', '2026-12-07']) {
      expect(filterDemoStatistics(source, { keyword }).length).toBeGreaterThan(0)
    }
    expect(filterDemoStatistics(source, { keyword: '320001', type: '住院病案' })).toHaveLength(2)
    expect(filterDemoStatistics(source, { keyword: '320001', bah: '26070001' })).toEqual([])
    const csv = demoCsv('statistics', { keyword: '320001' })
    expect(csv.code).toBe(200)
    expect(csv.data?.text).toContain('演示患者甲,心内科,320001,')
    expect(csv.data?.text.split('\r\n')).toHaveLength(4)
  })
  it('does not invent patient details when an association is missing or mismatched', () => {
    const source = records()
    source.scans[0].archiveId = undefined
    source.scans[1].brxh = 'UNLINKED'
    for (const row of demoStatisticsRows(source).slice(0, 2)) {
      expect(row).toMatchObject({ patientName: '', patientId: '', inpatientDepartment: '', dischargeDate: '' })
    }
    source.scans.splice(0, 1)
    expect(demoStatisticsRows(source)[0].cid).toBe('CID-00002')
  })
})
