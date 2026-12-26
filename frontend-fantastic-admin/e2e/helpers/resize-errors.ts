import type { Page } from '@playwright/test'
import { expect } from '@playwright/test'

// Chromium dispatches these as window error events even without a thrown exception.
export async function trackResizeErrors(page: Page) {
  const errors: string[] = []
  await page.exposeFunction('recordResizeError', (message: string) => { errors.push(message) })
  await page.addInitScript(() => {
    window.addEventListener('error', (event) => {
      if (event.message?.includes('ResizeObserver')) {
        (window as typeof window & { recordResizeError: (message: string) => void }).recordResizeError(event.message)
      }
    })
  })
  return errors
}

// A scaled exit transition can have zero bounds while its observers are still active.
export async function waitForSelectExit(page: Page) {
  await expect.poll(() => page.locator('.el-select__popper').evaluateAll(nodes =>
    nodes.every(node => getComputedStyle(node).display === 'none'))).toBe(true)
}
