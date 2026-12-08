import { defineFakeRoute } from 'vite-plugin-fake-server/client'
import { boundedInt, demoError, demoOk } from '../mock-support/response'
import { createStatusSnapshotProvider, dailyAvailability, minutesFor, summary } from '../mock-support/system-status'

const getSnapshot = createStatusSnapshotProvider()

// Keep this route module default-export-only. vite-plugin-fake-server's browser
// collector currently selects the first runtime export from each mock module.
export default defineFakeRoute([
  { url: '/api/v1/public/status/summary', response: ({ query }) => demoOk(summary(boundedInt(query?.days, 90, 90), getSnapshot())) },
  { url: '/api/v1/public/status/daily', response: ({ query }) => demoOk(dailyAvailability(boundedInt(query?.days, 90, 90), getSnapshot())) },
  {
    url: '/api/v1/public/status/minutes',
    response: ({ query }) => {
      const snapshot = getSnapshot()
      const minutes = minutesFor(String(query?.date ?? snapshot.reference.format('YYYY-MM-DD')), snapshot)
      return minutes ? demoOk(minutes) : demoError(400, '日期不在演示记录范围内')
    },
  },
  { url: '/api/v1/public/status/incidents', response: ({ query }) => demoOk(boundedInt(query?.days, 90, 90) >= 4 ? [getSnapshot().incident] : []) },
])
