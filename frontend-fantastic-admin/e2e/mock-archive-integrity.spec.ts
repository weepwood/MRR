import { mkdtemp, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { expect, test } from '@playwright/test'
import { createServer } from 'vite'

const baseApi = '/proxy/api/v1'
const SAMPLE = '000000200001010001'

test('真实Mock新版和旧版档案查询共享记录身份，原图可解码', async ({ page }, info) => {
  await page.goto('/archive?bah=00800002')
  const main = page.locator('.inline-image-viewport img.preview-image')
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
  await expect.poll(() => page.locator('.inline-image-viewport img.preview-image').evaluate((el: HTMLImageElement) => el.naturalWidth)).toBe(595)
  await page.reload()
  await expect(list).toHaveCount(3)
  await expect(page.locator('.thumb-check')).toHaveCount(6)
  await page.screenshot({ path: info.outputPath('multi-dossier.png') })
  await page.goto('/archive?id=mock-only-expired')
  await expect(page.locator('.archive-case-card')).toHaveCount(0)
  await expect(page.locator('.inline-image-viewport img.preview-image')).toHaveCount(0)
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

test('真实Mock分类更新后新旧查询及原图一致，最后恢复初始分类', async ({ request, baseURL }) => {
  // A disposable Vite mock module instance owns the mutable data. Never write
  // to the shared browser-regression server or the user's development server.
  const cache = await mkdtemp(join(tmpdir(), 'mrr-mock-write-'))
  let server: Awaited<ReturnType<typeof createServer>> | undefined
  try {
    server = await createServer({ mode: 'mock', cacheDir: cache, server: { host: '127.0.0.1', port: 0, strictPort: true, open: false }, optimizeDeps: { noDiscovery: true, include: [] } })
    expect(server.config.mode).toBe('mock')
    expect(server.config.server.proxy).toBeUndefined()
    await server.listen(0)
    const address = server.httpServer?.address()
    if (!address || typeof address === 'string' || address.address !== '127.0.0.1') { throw new Error('未取得独立 Mock 回环地址') }
    const origin = `http://127.0.0.1:${address.port}`
    expect(address.port).not.toBe(9000)
    expect(address.port).not.toBe(9037)
    const read = async (path: string, source = origin) => {
      const response = await request.get(`${source}${baseApi}${path}`)
      expect(response.ok()).toBe(true)
      const result = await response.json()
      expect(result.code).toBe(200)
      return result.data
    }
    const query = '/img/search?bah=00800002'
    if (!baseURL) { throw new Error('缺少当前测试的 Mock 回环地址') }
    const shared = new URL(baseURL)
    expect(shared.protocol).toBe('http:')
    expect(shared.hostname).toBe('127.0.0.1')
    const sharedOrigin = shared.origin
    expect(sharedOrigin).not.toBe(origin)
    const sharedBefore = await read(query, sharedOrigin)
    const initial = (await read(query))[0]
    expect(initial.id).toBe(90101)
    const update = async (btype: number) => {
      const response = await request.put(`${origin}${baseApi}/img/updateImageType/${initial.id}`, { data: { btype } })
      expect(response.ok()).toBe(true)
      expect((await response.json()).code).toBe(200)
    }
    const changed = initial.btype === 2 ? 3 : 2
    try {
      await update(changed)
      const modern = (await read(query)).find((row: { id: number }) => row.id === initial.id)
      const legacy = (await read('/img/00800002')).find((row: { id: number }) => row.id === initial.id)
      const raw = await request.get(`${origin}${baseApi}/img/content/${initial.id}`)
      expect(raw.ok()).toBe(true)
      expect(raw.headers()['content-type']).toContain('image/svg+xml')
      expect(modern.btype).toBe(changed)
      expect(legacy.btype).toBe(changed)
      expect(modern.img_url).toBe(legacy.img_url)
      expect(decodeURIComponent(modern.img_url.split(',')[1])).toBe(await raw.text())
      expect(await read(query, sharedOrigin)).toEqual(sharedBefore)
    }
    finally {
      await update(initial.btype)
      const modern = (await read(query)).find((row: { id: number }) => row.id === initial.id)
      const legacy = (await read('/img/00800002')).find((row: { id: number }) => row.id === initial.id)
      expect(modern).toEqual(initial)
      expect(legacy).toEqual(initial)
    }
    expect(await read(query, sharedOrigin)).toEqual(sharedBefore)
  }
  finally {
    try { await server?.close() }
    finally { await rm(cache, { recursive: true, force: true }) }
  }
})
