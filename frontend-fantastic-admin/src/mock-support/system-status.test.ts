import dayjs from 'dayjs'
import { describe, expect, it } from 'vitest'
import { createStatusSnapshotProvider, minutesFor } from '../mock/system-status'

describe('mock public system status clock', () => {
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
