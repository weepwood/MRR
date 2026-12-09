import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import dayjs from 'dayjs'
import { describe, expect, it } from 'vitest'
import { createStatusSnapshotProvider, minutesFor } from './system-status'

describe('mock public system status clock', () => {
  it('keeps the browser route module default-export-only for fake-server collection', () => {
    const routeSource = readFileSync(resolve(process.cwd(), 'src/mock/system-status.ts'), 'utf8')

    expect(routeSource).toMatch(/^export default defineFakeRoute/m)
    expect(routeSource).not.toMatch(/^export\s+(?:async\s+)?(?:function|const|let|class)\b/m)
  })

  it('refreshes the shared snapshot when the process crosses midnight', () => {
    let now = dayjs('2026-12-07T23:59:00')
    const getSnapshot = createStatusSnapshotProvider(() => now)
    const beforeMidnight = getSnapshot()

    expect(getSnapshot()).toBe(beforeMidnight)
    expect(minutesFor('2026-12-08', beforeMidnight)).toBeUndefined()

    now = now.add(2, 'minute')
    const afterMidnight = getSnapshot()

    expect(afterMidnight).not.toBe(beforeMidnight)
    expect(afterMidnight.reference.format('YYYY-MM-DD HH:mm')).toBe('2026-12-08 00:01')
    expect(minutesFor('2026-12-08', afterMidnight)).toHaveLength(1440)
  })
})
