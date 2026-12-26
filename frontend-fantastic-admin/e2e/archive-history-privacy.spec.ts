import { expect, test } from '@playwright/test'

test.use({ storageState: { cookies: [], origins: [] } })

test('档案袋历史不落盘，切换账号或注销后不返回前一会话记录', async ({ page }) => {
  await page.route('**/api/v1/archive-search-history**', route => route.fulfill({
    json: { code: 200, data: route.request().method() === 'GET' ? [] : {} },
  }))
  await page.goto('/login')
  await expect(page.locator('#app')).not.toBeEmpty()
  const result = await page.evaluate(async () => {
    const userPath = '/src/store/modules/user.ts'
    const historyPath = '/src/views/statistics/archive/composables/useArchiveSearchHistory.ts'
    const { useUserStore } = await import(userPath)
    const history = await import(historyPath)
    const user = useUserStore()
    user.setSession({ token: 'synthetic-browser-a', user: { id: 91001, username: 'synthetic-a', permissions: ['record:read'] } })
    history.addArchiveSearchHistory({ bah: 'SYNTHETIC-BROWSER-A' })
    const aCount = history.readArchiveSearchHistory().length
    const stored = localStorage.getItem(history.ARCHIVE_SEARCH_HISTORY_STORAGE_KEY)
    user.clearSession()
    const loggedOutCount = history.readArchiveSearchHistory().length
    user.setSession({ token: 'synthetic-browser-b', user: { id: 91002, username: 'synthetic-b', permissions: ['record:read'] } })
    const b = await history.loadArchiveSearchHistory()
    return { aCount, stored, loggedOutCount, bCount: b.length }
  })
  expect(result).toEqual({ aCount: 1, stored: null, loggedOutCount: 0, bCount: 0 })
})

test('受限终端直接换账号，旧病案不能恢复且阅读偏好保留', async ({ page }) => {
  await page.goto('/login')
  await expect(page.locator('#app')).not.toBeEmpty()
  const result = await page.evaluate(async () => {
    const userPath = '/src/store/modules/user.ts'
    const constantsPath = '/src/views/statistics/archive/constants.ts'
    const { useUserStore } = await import(userPath)
    const { readArchiveImageVersion, writeArchiveImageVersion } = await import(constantsPath)
    const user = useUserStore()
    const switchUser = (id: number) => user.setSession({
      token: `synthetic-${id}`,
      user: { id, username: `synthetic-${id}`, permissions: ['record:read'] },
    })
    switchUser(91001)
    writeArchiveImageVersion('synthetic', '', 17)
    const before = readArchiveImageVersion('synthetic', '')
    const key = 'MRR-ADMIN:archive-selection:synthetic:none'
    localStorage.setItem(key, '["1"]')
    localStorage.setItem('mrr:archive:preference', 'keep')
    const remove = Storage.prototype.removeItem
    const set = Storage.prototype.setItem
    Storage.prototype.removeItem = function (name) {
      if (name.startsWith('MRR-ADMIN:archive-')) { throw new DOMException('blocked', 'SecurityError') }
      remove.call(this, name)
    }
    Storage.prototype.setItem = function (name, value) {
      if (name === 'MRR-ADMIN:archive-image-versions') { throw new DOMException('blocked', 'SecurityError') }
      set.call(this, name, value)
    }
    try {
      switchUser(91002)
      return { before, hidden: readArchiveImageVersion('synthetic', '') === undefined, selection: localStorage.getItem(key), preference: localStorage.getItem('mrr:archive:preference') }
    }
    finally {
      Storage.prototype.removeItem = remove
      Storage.prototype.setItem = set
      user.clearSession()
    }
  })
  expect(result).toEqual({ before: 17, hidden: true, selection: '[]', preference: 'keep' })
})

test('相同查询重复保存时获得独立的历史编号', async ({ request }) => {
  const data = { bah: 'SYNTHETIC-REPEAT', sjh: '', success: false, imageCount: 0, queryCount: 0, favorite: false }
  const save = async () => {
    const response = await request.post('/proxy/api/v1/archive-search-history', { data })
    expect(response.ok()).toBe(true)
    const body = await response.json()
    expect(body.code).toBe(200)
    expect(body.data.id).toBeGreaterThan(0)
    return body.data.id
  }
  const first = await save()
  expect(await save()).not.toBe(first)
})
