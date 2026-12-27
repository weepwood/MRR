import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { expectRequestAborted } from './helpers/request-abort'

const A = { id: '9007199254740993', bah: '10000201', sjh: '20000201', name: 'Synthetic patient A' }
const B = { id: '9007199254740994', bah: '10000201', sjh: '20000202', name: 'Synthetic patient B' }
const C = { id: '9007199254740995', bah: '10000201', sjh: '20000203', name: 'Synthetic patient C' }
const reply = (data: unknown) => ({ code: 200, message: 'success', data })
const pixel = 'data:image/svg+xml,%3Csvg xmlns="http://www.w3.org/2000/svg" width="30" height="40"%3E%3C/svg%3E'
const row = (item: typeof A, id: number) => ({ id, bah: item.bah, sjh: item.sjh, pages: 1, btype: 1, uploadFlag: 1, filename: 'synthetic.png', img_url: pixel })
const card = (page: Page) => page.locator('.patient-card')
const thumbs = (page: Page) => page.locator('.thumb-item')
function gate() {
  let release!: () => void
  const pending = new Promise<void>((resolve) => { release = resolve })
  return { pending, release }
}

async function changeEncounter(page: Page, item: typeof A) {
  // Actual SPA navigation (popstate); retain the component instance and its in-flight requests.
  await page.evaluate(({ bah, sjh }) => {
    history.pushState(history.state, '', `/archive?bah=${bah}&sjh=${sjh}`)
    window.dispatchEvent(new PopStateEvent('popstate', { state: history.state }))
  }, item)
}

async function setup(page: Page, options: { mixed?: boolean, imageGate?: ReturnType<typeof gate>, patientGate?: ReturnType<typeof gate>, refusal?: 'review' | 'wrong-id' } = {}) {
  const calls: string[] = []
  await page.route('**/api/v1/archive-search-history**', route => route.fulfill({ json: reply([]) }))
  await page.route('**/api/v1/img/search?**', async (route) => {
    const sjh = new URL(route.request().url()).searchParams.get('sjh')
    const item = sjh === A.sjh ? A : sjh === B.sjh ? B : C
    if (item === B && options.imageGate) { await options.imageGate.pending }
    const rows = options.mixed && item === B ? [row(B, 2), row(A, 1)] : [row(item, item === A ? 1 : item === B ? 2 : 3)]
    await route.fulfill({ json: { ...reply(rows), meta: { linkedArchiveId: item.id } } })
  })
  await page.route('**/api/v1/search/archive-patient/**', async (route) => {
    const url = new URL(route.request().url())
    const id = url.pathname.split('/').pop()
    const item = id === A.id ? A : id === B.id ? B : C
    calls.push(item.id)
    expect(id).toBe(item.id)
    expect(url.searchParams.get('bah')).toBe(item.bah)
    expect(url.searchParams.get('sjh')).toBe(item.sjh)
    if (item === B && options.patientGate) { await options.patientGate.pending }
    const refused = item === B && options.refusal
    const data = refused === 'review'
      ? { archiveId: item.id, state: 'REVIEW_REQUIRED', patient: null }
      : { archiveId: refused === 'wrong-id' ? A.id : item.id, state: 'LINKED', patient: { bah: item.bah, sjh: item.sjh, name: item.name } }
    await route.fulfill({ json: reply(data) }).catch(() => {})
  })
  return calls
}

async function openA(page: Page) {
  await page.goto(`/archive?bah=${A.bah}&sjh=${A.sjh}`)
  await expect(card(page)).toContainText(A.name)
  await expect(thumbs(page)).toHaveCount(1)
}

test('mixed encounters are rejected before rendering any image or requesting a patient', async ({ page }) => {
  const calls = await setup(page, { mixed: true })
  await openA(page)
  await changeEncounter(page, B)
  await expect(page.getByText('影像与当前住院编号不一致，请重新核实').first()).toBeVisible()
  await expect(thumbs(page)).toHaveCount(0)
  await expect(page.locator('.preview-image')).toHaveCount(0)
  await expect(card(page)).toHaveCount(0)
  expect(calls).toEqual([A.id])
})

test('new lookup removes previous content while the new image response is blocked', async ({ page }) => {
  const imageGate = gate()
  await setup(page, { imageGate })
  try {
    await openA(page)
    const started = page.waitForRequest(req => new URL(req.url()).pathname.endsWith('/img/search') && new URL(req.url()).searchParams.get('sjh') === B.sjh)
    await changeEncounter(page, B)
    await started
    await expect(thumbs(page)).toHaveCount(0)
    await expect(page.locator('.preview-image')).toHaveCount(0)
    await expect(page.getByText(A.name, { exact: true })).toHaveCount(0)
    imageGate.release()
    await expect(card(page)).toContainText(B.name)
    await expect(thumbs(page)).toHaveCount(1)
  }
  finally { imageGate.release() }
})

test('late patient response cannot overwrite the latest encounter', async ({ page, browserName }) => {
  const patientGate = gate()
  const calls = await setup(page, { patientGate })
  try {
    await openA(page)
    await changeEncounter(page, B)
    await expect.poll(() => calls).toContain(B.id)
    const aborted = page.waitForEvent('requestfailed', req => new URL(req.url()).pathname.endsWith(`/archive-patient/${B.id}`))
    await changeEncounter(page, C)
    await expect(card(page)).toContainText(C.name)
    patientGate.release()
    expectRequestAborted(await aborted, browserName)
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
    await expect(card(page)).toContainText(C.name)
    await expect(page.getByText(B.name, { exact: true })).toHaveCount(0)
    await expect(thumbs(page)).toHaveCount(1)
  }
  finally { patientGate.release() }
})

for (const refusal of ['review', 'wrong-id'] as const) {
  test(`exact header refusal: ${refusal}`, async ({ page }) => {
    await setup(page, { refusal })
    await openA(page)
    await changeEncounter(page, B)
    await expect(card(page)).toContainText('住院关系待核实，暂不展示患者信息')
    await expect(card(page).locator('.patient-field')).toHaveCount(0)
    await expect(page.getByText(A.name, { exact: true })).toHaveCount(0)
    await expect(page.getByText(B.name, { exact: true })).toHaveCount(0)
    await expect(thumbs(page)).toHaveCount(1)
  })
}

test('legacy viewer rejects normalized duplicate candidates and mixed image rows', async ({ page }) => {
  let imageCalls = 0
  await page.route('**/api/v1/search/getBAHByID', route => route.fulfill({ json: reply([
    { id: 1, bah: '00800001' },
    { id: 2, bah: '800001', sjh: '999' },
    { id: 3, bah: '00800002' },
  ]) }))
  await page.route('**/api/v1/img/00800002', (route) => {
    imageCalls++
    return route.fulfill({ json: reply([row({ ...A, bah: '00800002', sjh: '' }, 1), row({ ...A, bah: '00800001', sjh: '' }, 2)]) })
  })
  await page.goto('/idcard')
  await page.getByRole('textbox', { name: '患者身份证号' }).fill('000000200001010001')
  await page.getByRole('button', { name: '查询病案', exact: true }).click()
  await expect(page.locator('.id-result-item[aria-disabled="true"]')).toHaveCount(2)
  await expect(page.getByText('影像编号与当前病案不一致，请重新核实')).toBeVisible()
  await expect(thumbs(page)).toHaveCount(0)
  await page.locator('.id-result-item[aria-disabled="true"]').first().click({ force: true })
  expect(imageCalls).toBe(1)
  await expect(thumbs(page)).toHaveCount(0)
})

test('影像已到达但患者读取被拒时移除预览、缩略图与患者', async ({ page }) => {
  await setup(page)
  await openA(page)
  const patientGate = gate()
  await page.route(`**/api/v1/search/archive-patient/${B.id}?**`, async (route) => {
    await patientGate.pending
    await route.fulfill({ status: 403, json: { code: 403, message: 'Synthetic denial' } })
  })
  try {
    const pending = page.waitForRequest(req => new URL(req.url()).pathname.endsWith(`/archive-patient/${B.id}`))
    await changeEncounter(page, B)
    await pending
    await expect(thumbs(page)).toHaveCount(1)
    patientGate.release()
    await expect(page.getByText('访问权限已失效，请重新确认权限', { exact: true }).first()).toBeVisible()
    await expect(thumbs(page)).toHaveCount(0)
    await expect(page.locator('.preview-image')).toHaveCount(0)
    await expect(card(page).locator('.patient-field')).toHaveCount(0)
  }
  finally { patientGate.release() }
})
