import { expect, test } from '@playwright/test'

const baseApi = '/proxy/api/v1'
const SAMPLE = '000000200001010001'

test('真实Mock新版和旧版档案查询共享记录身份，原图可解码', async ({ page }, info) => {
  await page.goto('/archive?bah=00800002')
  const main = page.locator('.preview-stage img.preview-image')
  await expect(main).toBeVisible()
  await expect.poll(() => main.evaluate((el: HTMLImageElement) => el.naturalWidth)).toBe(595)
  await expect(page.locator('.thumb-check')).toHaveCount(6)
  const contract = await page.evaluate(async (api) => {
    const get = async (path: string) => (await fetch(api + path)).json()
    const [legacy, modern, missing, ambiguous, shared, invalid] = await Promise.all([
      get('/img/00800002'),
      get('/img/search?bah=00800002'),
      get('/img/search?bah=00770000'),
      get('/img/search?bah=26070000'),
      get('/img/search?sjh=90000001'),
      get('/img/search?sjh=90000016'),
    ])
    const raw = await fetch(`${api}/img/content/${modern.data[0].id}`)
    return {
      legacy: legacy.data.map((r: { id: number }) => r.id),
      modern: modern.data.map((r: { id: number }) => r.id),
      empty: missing.data.length,
      ambiguous: ambiguous.meta.reasonCode,
      shared: shared.data.length,
      invalid: invalid.data.length,
      svg: raw.ok && raw.headers.get('content-type')?.includes('image/svg+xml') && (await raw.text()).includes('合成影像'),
    }
  }, baseApi)
  expect(contract.legacy).toEqual(contract.modern)
  expect(contract.modern).toHaveLength(6)
  expect(contract.empty).toBe(0)
  expect(contract.ambiguous).toBe('NEEDS_SJH')
  expect(contract.shared).toBe(1)
  expect(contract.invalid).toBe(0)
  expect(contract.svg).toBe(true)
  await page.getByRole('button', { name: '刷新', exact: true }).click()
  await expect.poll(() => main.evaluate((el: HTMLImageElement) => el.naturalWidth)).toBe(595)
  await page.screenshot({ path: info.outputPath('archive-six.png') })
})

test('真实本地合成查询、病案切换及令牌刷新', async ({ page }, info) => {
  await page.goto('/')
  const input = page.getByRole('textbox', { name: '身份证号', exact: true })
  await input.fill(SAMPLE)
  await page.getByRole('button', { name: '查询', exact: true }).click()
  await expect(page).toHaveURL(/\/archive\/embed\?/)
  expect(page.url()).not.toContain(SAMPLE)
  const list = page.locator('.archive-case-card .case-item')
  await expect(list).toHaveCount(3)
  await list.filter({ hasText: '00800002' }).click()
  await expect(page.locator('.thumb-check')).toHaveCount(6)
  await expect.poll(() => page.locator('.preview-stage img.preview-image').evaluate((el: HTMLImageElement) => el.naturalWidth)).toBe(595)
  await page.reload()
  await expect(list).toHaveCount(3)
  await expect(page.locator('.thumb-check')).toHaveCount(6)
  await page.screenshot({ path: info.outputPath('multi-dossier.png') })
  await page.goto('/archive?id=mock-only-expired')
  await expect(page.locator('.archive-case-card')).toHaveCount(0)
  await expect(page.locator('.preview-stage img.preview-image')).toHaveCount(0)
})

test('本地令牌未知编号不签发，错误令牌不可恢复', async ({ page }) => {
  await page.goto('/')
  const result = await page.evaluate(async (api) => {
    const response = await fetch(`${api}/search/archive-cases`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ idCard: '000000000000000' }) })
    const unknown = await response.json()
    const denied = await (await fetch(`${api}/search/archive-cases?id=unknown`)).json()
    return { count: unknown.data?.cases?.length, empty: unknown.data?.token === '', denied: denied.code }
  }, baseApi)
  expect(result).toEqual({ count: 0, empty: true, denied: 404 })
})

test('真实Mock分类更新后新旧查询及原图一致，最后恢复初始分类', async ({ page }) => {
  await page.goto('/archive?bah=00800002')
  const result = await page.evaluate(async (api) => {
    const get = async (path: string) => (await fetch(api + path)).json()
    const initial = (await get('/img/search?bah=00800002')).data[0]
    const update = async (btype: number) => (await fetch(`${api}/img/updateImageType/${initial.id}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ btype }),
    })).json()
    const changed = initial.btype === 2 ? 3 : 2
    let result: { saved: number, consistent: boolean } | undefined
    let restoreVerified = false
    try {
      const saved = await update(changed)
      const modern = (await get('/img/search?bah=00800002')).data[0]
      const legacy = (await get('/img/00800002')).data[0]
      const raw = await (await fetch(`${api}/img/content/${initial.id}`)).text()
      result = { saved: saved.code, consistent: modern.btype === changed && legacy.btype === changed && modern.img_url === legacy.img_url && decodeURIComponent(modern.img_url.split(',')[1]) === raw }
    }
    finally {
      const restored = await update(initial.btype)
      const [modern, legacy] = await Promise.all([get('/img/search?bah=00800002'), get('/img/00800002')])
      const current = modern.data.find((row: { id: number }) => row.id === initial.id)
      const old = legacy.data.find((row: { id: number }) => row.id === initial.id)
      restoreVerified = restored.code === 200 && current?.btype === initial.btype && old?.btype === initial.btype && current.img_url === initial.img_url && old.img_url === initial.img_url
    }
    return { ...result, restoreVerified }
  }, baseApi)
  expect(result).toEqual({ saved: 200, consistent: true, restoreVerified: true })
})
