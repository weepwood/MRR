import type { Page } from '@playwright/test'
import { expect, test } from '@playwright/test'

/** 只在单条视觉用例内复用应用。首屏、共用组件的工作台和重定向入口仍走真实导航。 */
export async function visitVisualRoute(page: Page, path: string) {
  await test.step(`视觉路由 ${path}`, async () => {
    const title = page.locator('.mrr-page-header:visible h1').first()
    if (page.url() === 'about:blank' || path === '/archive-workbench' || path === '/response-analysis') {
      await page.goto(path, { waitUntil: 'domcontentloaded' })
    }
    else if (new URL(page.url()).pathname !== path) {
      // 同页可能有多张表。切换路由时等待旧标题消失，避免采集离场页面。
      const previous = await title.textContent()
      if (!previous?.trim()) { throw new Error(`缺少上一页标题，无法确认切换到 ${path}`) }
      await page.evaluate((path) => {
        history.pushState(null, '', path)
        window.dispatchEvent(new PopStateEvent('popstate', { state: history.state }))
      }, path)
      await expect(title).not.toHaveText(previous)
    }
    await expect(page).toHaveURL(path === '/response-analysis' ? '/monitoring#response-analysis' : path)
    await expect(title).toBeVisible()
  })
}
