import type { Page } from '@playwright/test'
import { expect } from '@playwright/test'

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
