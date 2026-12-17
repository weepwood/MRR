import type { Page } from '@playwright/test'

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
