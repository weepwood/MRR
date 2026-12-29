// Only Vite dev --mode mock includes this file. No production or Pages bundle.
import { randomUUID } from 'node:crypto'
import { defineFakeRoute } from 'vite-plugin-fake-server/client'
import { historyStays, syntheticArchivePatients } from '../mock-support/archive-images'
import { demoRecords } from '../mock-support/records'
import { demoError, demoOk } from '../mock-support/response'

interface Case { relationState?: 'LINKED' | 'LEGACY_LOW' | 'REVIEW_REQUIRED', archiveId?: string, patientRecordId: number, bah: string, sjh?: string, name: string, department: string, admissionTime: string }
interface Result { token: string, maskedIdCard: string, cases: Case[] }
const sessions = new Map<string, { result: Result, expires: number }>()
const TTL = 10 * 60_000
const LIMIT = 64

function findCases(value: string): Case[] {
  // Only exact identifiers already present in the synthetic fixture are accepted.
  if (value === '000000200001010001') {
    return syntheticArchivePatients.map(patient => ({ ...patient, patientRecordId: patient.id, relationState: 'LINKED', archiveId: String(patient.id) }))
  }
  return demoRecords.patients.filter(patient => patient.idCard && patient.idCard === value).map(patient => ({
    patientRecordId: patient.id,
    bah: patient.bah,
    name: patient.name,
    department: patient.department,
    admissionTime: patient.admissiontime,
    relationState: Number(patient.bah) < 10000000 ? 'LEGACY_LOW' : 'REVIEW_REQUIRED',
  }))
}

function purge() {
  for (const [key, entry] of sessions) {
    if (entry.expires <= Date.now()) { sessions.delete(key) }
  }
}

export default defineFakeRoute([
  {
    url: '/api/v1/search/archive-history',
    method: 'POST',
    response: ({ body }) => {
      const origin = historyStays.find(item => item.sjh === body?.sjh)
      if (!origin) { return demoOk([]) }
      const syntheticCard = (id: number) => id === 9054 ? '000000200001010003' : '000000200001010002'
      const others = historyStays.filter(row => row !== origin && syntheticCard(row.id) === syntheticCard(origin.id))
      return demoOk([origin, ...others].map(({ id, ...stay }) => ({ ...stay, archiveId: String(id), relationState: 'LINKED' })))
    },
  },
  {
    url: '/api/v1/search/archive-cases',
    method: 'POST',
    response: ({ body }) => {
      purge()
      const value = String(body?.idCard ?? '').trim()
      if (!/^\d{15}(?:\d{2}[0-9X])?$/i.test(value)) { return demoError(400, '合成查询编号格式不正确') }
      const cases = findCases(value)
      if (!cases.length) { return demoOk({ token: '', maskedIdCard: '', cases: [] }) }
      if (sessions.size >= LIMIT) { return demoError(429, '本地模拟查询容量已满，请稍后重试') }
      const token = `mock-only-${randomUUID()}`
      const result = { token, maskedIdCard: `${value.slice(0, 3)}${'*'.repeat(value.length - 7)}${value.slice(-4)}`, cases }
      sessions.set(token, { result, expires: Date.now() + TTL })
      return demoOk(result)
    },
  },
  {
    url: '/api/v1/search/archive-cases',
    response: ({ query }) => {
      purge()
      const entry = sessions.get(String(query?.id ?? ''))
      return entry ? demoOk(entry.result) : demoError(404, '本地模拟查询已失效，请重新查询')
    },
  },
])
