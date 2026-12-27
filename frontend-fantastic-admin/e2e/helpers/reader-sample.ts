import type { Page } from '@playwright/test'

export const firstBah = '00009401'
export const nextBah = '00009402'

export function holdRequest() {
  let release!: () => void
  const ready = new Promise<void>((resolve) => { release = resolve })
  return { ready, release }
}

// Each test gets its own routes. Different image IDs can have the same source page.
export async function prepareReader(page: Page, options: {
  slowImages?: Promise<void>
  slowPatient?: Promise<void>
  count?: number
} = {}) {
  const queries: URLSearchParams[] = []
  const count = options.count ?? 6
  await page.route('**/api/v1/img/search?**', async (route) => {
    const query = new URL(route.request().url()).searchParams
    queries.push(query)
    const bah = query.get('bah')?.padStart(8, '0')
    if (bah !== firstBah && bah !== nextBah) {
      return route.fulfill({ status: 400, json: { code: 400 } })
    }
    if (bah === firstBah && options.slowImages) { await options.slowImages }
    const data = Array.from({ length: count }, (_, i) => ({
      id: (bah === firstBah ? 9100 : 10200) + i,
      bah,
      sjh: '',
      brxh: 'SYNTH',
      filename: `sample-${i}.svg`,
      btype: i < 3 ? 3 : 4,
      pages: 1,
      uploadFlag: 1,
      img_url: `/reader-sample/${bah}-${i}.svg`,
    }))
    await route.fulfill({ json: { code: 200, data } })
  })
  await page.route('**/reader-sample/**', route => route.fulfill({
    contentType: 'image/svg+xml',
    body: `<svg width="600" height="800" xmlns="http://www.w3.org/2000/svg"><rect width="100%" height="100%" fill="white"/><text x="40" y="180" font-size="27">合成影像 · ${new URL(route.request().url()).pathname.split('/').pop()}</text></svg>`,
  }))
  await page.route('**/api/v1/search/patient/*', async (route) => {
    const bah = new URL(route.request().url()).pathname.split('/').pop()?.padStart(8, '0')
    if (bah === firstBah && options.slowPatient) { await options.slowPatient }
    await route.fulfill({ json: { code: 200, data: [{ bah, name: '合成演示', department: '模拟科室' }] } })
  })
  await page.route('**/api/v1/archive-search-history**', route => route.fulfill({ json: { code: 200, data: route.request().method() === 'GET' ? [] : {} } }))
  return queries
}
