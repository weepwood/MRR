import type { Page } from '@playwright/test'
import process from 'node:process'
import { expect } from '@playwright/test'

export async function login(page: Page, account: string) {
  await page.goto('/login')
  await page.locator('#login-account').fill(account)
  await page.locator('#login-password').fill(process.env.MRR_LIVE_PASSWORD!)
  const response = page.waitForResponse(r => r.url().endsWith('/api/v1/auth/login') && r.request().method() === 'POST')
  await page.locator('button[type=submit]').click()
  const reply = await response
  expect(reply.status()).toBe(200)
  const body = await reply.json()
  expect(body.code).toBe(200)
  await expect(page).not.toHaveURL(/\/login/)
  return body.data.token as string
}
