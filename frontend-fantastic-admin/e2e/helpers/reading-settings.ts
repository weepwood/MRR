import type { Locator, Page } from '@playwright/test'
import { expect } from '@playwright/test'

// 持续观察按钮位置、焦点或禁用状态的场景显式使用常显布局。
export async function keepReaderToolbarVisible(page: Page) {
  await page.addInitScript(() => {
    const key = 'MRR-ADMIN:archive-toolbar-auto-hide'
    if (localStorage.getItem(key) === null) { localStorage.setItem(key, 'false') }
  })
}

export async function revealReaderToolbar(page: Page) {
  const bar = page.locator('.mrr-floating-viewer-toolbar')
  await bar.hover()
  await expect(bar.locator('.viewer-toolbar-content')).toBeVisible()
}

export async function expectSquareToolbarHandle(bar: Locator) {
  await expect(bar.getByRole('button', { name: '展开工具栏' })).toBeVisible()
  // 等待外框动画结束，同时检查按钮热区和图标，避免只修正其中一层。
  await expect.poll(() => bar.evaluate((el) => {
    const shell = el.getBoundingClientRect()
    const button = el.querySelector('.viewer-toolbar-collapse')?.getBoundingClientRect()
    const icon = el.querySelector('.viewer-toolbar-collapse svg')?.getBoundingClientRect()
    if (!button || !icon || el.classList.contains('is-toolbar-morphing')) { return false }
    return [shell, button, icon].every(rect => rect.width > 0 && rect.width === rect.height
      && Math.abs(rect.left + rect.width / 2 - shell.left - shell.width / 2) < 1
      && Math.abs(rect.top + rect.height / 2 - shell.top - shell.height / 2) < 1)
  })).toBe(true)
}

export function readingSelect(page: Page, label: string) {
  return page.locator('.archive-reading-settings-dialog').getByRole('combobox', { name: label, exact: true })
}

export async function chooseReadingSetting(page: Page, label: string, option: string) {
  const group = page.locator('.archive-reading-settings-dialog').getByRole('radiogroup', { name: label, exact: true })
  if (await group.count()) {
    await group.getByRole('radio', { name: option, exact: true }).press('Space')
    await expect(group.getByRole('radio', { name: option, exact: true })).toBeChecked()
    return
  }
  const select = readingSelect(page, label)
  await select.locator('xpath=ancestor::*[contains(concat(" ",normalize-space(@class)," ")," el-select__wrapper ")][1]').click()
  await expect(select).toHaveAttribute('aria-expanded', 'true')
  await page.locator('.reader-settings-select-popper:visible').getByRole('option', { name: option, exact: true }).click()
  await expect(select).toHaveAttribute('aria-expanded', 'false')
}

export async function expectReadingSetting(page: Page, label: string, option: string) {
  const group = page.locator('.archive-reading-settings-dialog').getByRole('radiogroup', { name: label, exact: true })
  if (await group.count()) {
    await expect(group.getByRole('radio', { name: option, exact: true })).toBeChecked()
    return
  }
  await expect(readingSelect(page, label).locator('xpath=ancestor::*[contains(concat(" ",normalize-space(@class)," ")," el-select ")][1]').locator('.el-select__selected-item').filter({ hasText: option })).toBeVisible()
}
