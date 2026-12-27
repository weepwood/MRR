import type { Page } from '@playwright/test'
import type { ReviewPage } from './ui-page-catalog'
import { expect } from '@playwright/test'
import { settleGeometry } from './settled-geometry'
import { selectCases, uiPages } from './ui-page-catalog'

export const filterPages: ReviewPage[] = [
  ...selectCases(uiPages, [
    'archive-boxes',
    'statistics-detail',
    'users',
    'records',
    'patients',
    'logs',
    'audit-images',
    'statistics-archives',
    'runtime-errors',
    'oss-migration',
    'database-browse',
    'ui-components',
    'archive-workbench',
    'data-relations',
    'operations-center',
  ].join(',')),
  ...['data-relations-scan', 'data-relations-issues'].map(key => ({
    ...selectCases(uiPages, 'data-relations')[0],
    key,
  })),
  ...['patients', 'statistics', 'archives', 'archive-boxes', 'scan'].map(dataset => ({
    key: `data-exchange-${dataset}`,
    path: `/data-exchange?dataset=${dataset}`,
    heading: '数据导入导出',
  })),
]

export async function openScenario(page: Page, item: ReviewPage, filters: boolean) {
  const { key } = item
  if (key === 'forbidden' || key === 'password') {
    const profile = {
      id: 72,
      username: 'synthetic-doctor',
      roleCode: 'DOCTOR',
      status: 'active',
      permissions: ['record:read'],
      mustChangePassword: key === 'password',
    }
    await page.route('**/api/v1/auth/me', route => route.fulfill({ json: { code: 200, data: profile } }))
    await page.addInitScript((profile) => {
      localStorage.setItem('mrr:auth:profile', JSON.stringify(profile))
      localStorage.setItem('mrr:auth:account', profile.username)
      localStorage.setItem('mrr:auth:permissions', JSON.stringify(profile.permissions))
    }, profile)
  }
  if (key === 'external') {
    const session = {
      clientId: 'synthetic',
      externalUserId: 'test',
      allowDownload: false,
      expiresIn: 60,
      cases: [{ bah: '00009301' }],
    }
    await page.route('**/api/v1/external/archive/context**', route => route.fulfill({ json: { code: 200, data: session } }))
    await page.route('**/api/v1/external/archive/images**', route => route.fulfill({ json: { code: 200, data: [] } }))
  }
  if (key === 'reload') {
    await page.goto('/help')
    await expect(page.getByRole('heading', { level: 1, name: '帮助与文档' })).toBeVisible()
  }
  await page.goto(item.entry ?? item.path, { waitUntil: 'domcontentloaded' })
  if (key === 'id-result') {
    await page.getByRole('textbox', { name: '患者身份证号' }).fill('000000200001010001')
    await page.getByRole('button', { name: '查询病案', exact: true }).click()
  }
  if (key === 'id-result' || key === 'archive-result') {
    await expect(page.locator('.thumb-item img').first()).toBeVisible()
  }
  if (key === 'id-legacy') {
    await expect(page.getByText('旧查询链接无效，请重新输入身份证号')).toBeVisible()
  }
  if (key === 'auth-test') {
    await expect(page.getByText('外部系统集成未启用', { exact: true })).toBeVisible()
  }
  if (!filters) { return }
  if (key === 'database-browse') {
    await page.getByRole('button', { name: '浏览影像记录（合成）' }).click()
    await expect(page.locator('.result-table')).toBeVisible()
  }
  if (key === 'data-relations' || key === 'data-relations-scan') {
    await page.getByRole('tab', { name: '历史普查', exact: true }).click()
    await expect(page.getByRole('combobox', { name: '矩阵状态筛选' })).toBeEnabled()
    if (key === 'data-relations-scan') {
      await page.getByText('影像普查', { exact: true }).click()
      await expect(page.getByRole('combobox', { name: '影像候选状态' })).toBeEnabled()
    }
  }
  if (key === 'data-relations-issues') {
    await page.getByRole('tab', { name: '检查与异常', exact: true }).click()
    await expect(page.getByRole('textbox', { name: '异常关键字筛选' })).toBeVisible()
  }
  if (key.startsWith('data-exchange-')) {
    await expect(page.locator(`#tab-${key.slice('data-exchange-'.length)}`)).toHaveAttribute('aria-selected', 'true')
  }
}

export async function checkFilters(page: Page, filename: string) {
  if (await page.getByRole('button', { name: '展开历史与网关详情' }).isVisible()) {
    await page.getByRole('button', { name: '展开历史与网关详情' }).click()
  }
  const bars = page.locator('.mrr-filter-bar:visible')
  await expect(bars.first()).toBeVisible()
  // 历史区展开或恢复可见后，待 ResizeObserver 发布容器宽度再测量。
  await settleGeometry(bars.first())
  const measurements = await bars.evaluateAll(els => els.map((el) => {
    const boundary = el.getBoundingClientRect()
    const visible = (node: Element) => node.getBoundingClientRect().width > 0 && node.getBoundingClientRect().height > 0
    const nodes = [...el.querySelectorAll('.mrr-filter-bar__fields > *, .mrr-filter-bar__advanced > *, .mrr-filter-bar__actions, .mrr-filter-bar__business')].filter(visible)
    const rects = nodes.map(node => node.getBoundingClientRect())
    const controls = [...el.querySelectorAll('.el-input__wrapper,.el-select__wrapper,.el-date-editor,.el-button')].filter(visible).map(node => node.getBoundingClientRect())
    return {
      width: el.clientWidth,
      height: Math.round(boundary.height),
      scroll: el.scrollWidth,
      controlHeights: [...new Set(controls.map(rect => Math.round(rect.height)))],
      out: rects.filter(rect => rect.left < boundary.left - 1 || rect.right > boundary.right + 1).length,
      overlap: rects.some((rect, index) => rects.slice(index + 1).some(other => Math.min(rect.right, other.right) - Math.max(rect.left, other.left) > 1 && Math.min(rect.bottom, other.bottom) - Math.max(rect.top, other.top) > 1)),
    }
  }))
  expect(measurements.length).toBeGreaterThan(0)
  for (const [index, bar] of measurements.entries()) {
    const png = await bars.nth(index).screenshot({ path: `${filename}-${index}.png`, animations: 'disabled', scale: 'css' })
    // IHDR 记录实际截图高度。上下边界分别取整，合计最多相差两个 CSS 像素。
    expect(Math.abs(png.readUInt32BE(20) - bar.height), '筛选栏截图与布局测量应来自同一状态').toBeLessThanOrEqual(2)
    expect(bar.scroll).toBeLessThanOrEqual(bar.width + 1)
    expect(bar.out).toBe(0)
    expect(bar.overlap).toBe(false)
  }
  return measurements
}
