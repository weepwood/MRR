import type { OperationAlert } from '../api/modules/logs'
import dayjs from 'dayjs'

interface Sample {
  action: string
  username: string
  outcome: string
  requestId: string
  time: string
  changes: unknown[]
}

const files = new Set(['DOWNLOAD', 'EXPORT_TRANSFER', 'EXPORT_DOWNLOAD'])
const lookups = new Set(['SCAN_QUERY', 'ARCHIVE_QUERY', 'PATIENT_QUERY'])

export function mockOperationInsights(all: Sample[], rows: Sample[], start: string, end: string) {
  const hours = Array.from({ length: 24 }, (_, i) => ({ value: String(i).padStart(2, '0'), count: 0 }))
  const days = []
  for (let i = 0; i < 8; i++) {
    const date = dayjs(start).add(i, 'day').format('YYYY-MM-DD')
    if (date > end.slice(0, 10)) { break }
    const entries = rows.filter(row => row.time.startsWith(date))
    days.push({
      date,
      amount: entries.length,
      exports: entries.filter(row => row.action === 'EXPORT_JOB').length,
      downloads: entries.filter(row => files.has(row.action)).length,
    })
  }
  rows.forEach(row => hours[Number(row.time.slice(11, 13))].count++)
  const rules = { queries: 30, downloads: 5, denied: 3 }
  const peaks = new Map<string, OperationAlert>()
  for (const username of new Set(all.map(row => row.username))) {
    const windows: Record<OperationAlert['rule'], Sample[]> = { QUERY: [], DOWNLOAD: [], DENIED: [] }
    for (const row of all.filter(row => row.username === username).reverse()) {
      if (row.outcome !== 'DENIED') { windows.DENIED = [] }
      const rule = row.outcome === 'DENIED'
        ? 'DENIED'
        : row.outcome !== 'RETURNED'
          ? null
          : files.has(row.action) ? 'DOWNLOAD' : lookups.has(row.action) ? 'QUERY' : null
      if (!rule) { continue }
      const events = windows[rule]
      events.push(row)
      while (dayjs(row.time).diff(dayjs(events[0].time)) > 300000) { events.shift() }
      const threshold = rule === 'DENIED' ? rules.denied : rule === 'QUERY' ? rules.queries : rules.downloads
      const key = username + rule
      if (events.length >= threshold && events.length >= (peaks.get(key)?.amount ?? 0)) {
        peaks.set(key, {
          username,
          rule,
          amount: events.length,
          requestId: row.requestId,
          firstTime: events[0].time.replace('T', ' '),
          lastTime: row.time.replace('T', ' '),
        })
      }
    }
  }
  const items = [...peaks.values()].sort((a, b) => b.lastTime.localeCompare(a.lastTime))
  return {
    alerts: { rules, items: items.slice(0, 20), hasMore: items.length > 20 },
    analysis: {
      days,
      hours,
      exports: days.reduce((sum, item) => sum + item.exports, 0),
      downloads: days.reduce((sum, item) => sum + item.downloads, 0),
      changes: rows.filter(row => row.changes.length > 0).length,
    },
  }
}
