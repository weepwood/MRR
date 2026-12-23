import { expect, test } from '@playwright/test'

for (const width of [1440, 390]) {
  test(`监控在 ${width}px 直接展示可用率与事件，刷新部分失败时保留已读数据`, async ({ page }) => {
    await page.setViewportSize({ width, height: 900 })
    const reads: string[] = []
    let failIncidents = false
    await page.route(/\/api\/v1\/public\/status\/(?:summary|daily|minutes|incidents)(?:\?|$)/, async (route) => {
      const url = new URL(route.request().url())
      const source = url.pathname.split('/').at(-1)!
      reads.push(source)
      expect(url.searchParams.get('days'), url.href).toBe('90')
      if (source === 'incidents' && failIncidents) {
        await route.fulfill({ status: 503 })
        return
      }
      const data = source === 'summary'
        ? { currentStatus: 'UP', uptimePercentage: 99.75, monitoredSeconds: 360000, downtimeSeconds: 900, lastCheckedAt: '2026-12-13T03:20:00+08:00' }
        : [{ startedAt: '2026-12-12T18:00:00+08:00', endedAt: null, durationSeconds: 900, ongoing: true, reason: '合成中断事件' }]
      await route.fulfill({ json: { code: 200, data } })
    })
    await page.goto('/monitoring')
    const section = page.getByRole('region', { name: '服务可用性状态', exact: true })
    await expect(section.getByRole('heading', { name: '服务可用性状态' })).toBeAttached({ timeout: 6_000 })
    await section.scrollIntoViewIfNeeded()
    await expect(section.getByText('99.750%', { exact: true })).toBeVisible()
    await expect(section.getByText('合成中断事件', { exact: true })).toBeVisible()
    await expect(section.getByText('仍在持续', { exact: true })).toBeVisible()
    await expect(section.getByRole('link', { name: '完整状态页' })).toHaveAttribute('href', '/status')
    await expect(section.locator('iframe')).toHaveCount(0)
    expect([...reads].sort()).toEqual(['incidents', 'summary'])
    expect(await section.evaluate(el => el.scrollWidth <= el.clientWidth + 1)).toBe(true)

    failIncidents = true
    const refresh = section.getByRole('button', { name: '刷新可用性' })
    await refresh.click()
    await expect(section.getByText('最近事件刷新失败，保留上次结果。')).toBeVisible()
    await expect(section.getByText('99.750%', { exact: true })).toBeVisible()
    await expect(section.getByText('合成中断事件', { exact: true })).toBeVisible()
    await expect(section.getByText('仍在持续', { exact: true })).toHaveCount(0)
    await expect(section.getByText('后续状态未知')).toBeVisible()
    failIncidents = false
    await refresh.click()
    await expect(section.getByText('仍在持续', { exact: true })).toBeVisible()
    await expect(section.getByText('最近事件刷新失败，保留上次结果。')).toHaveCount(0)
    expect([...reads].sort()).toEqual(['incidents', 'incidents', 'incidents', 'summary', 'summary', 'summary'])
  })
}

test('没有采样时不把未知可用率或中断时长显示为零', async ({ page }) => {
  await page.route(/\/api\/v1\/public\/status\/(?:summary|incidents)(?:\?|$)/, (route) => {
    const summary = new URL(route.request().url()).pathname.endsWith('/summary')
    return route.fulfill({
      json: {
        code: 200,
        data: summary ? { currentStatus: 'NO_DATA', monitoredSeconds: 0, downtimeSeconds: 0, uptimePercentage: null } : [],
      },
    })
  })
  await page.goto('/monitoring')
  const section = page.getByRole('region', { name: '服务可用性状态' })
  await section.scrollIntoViewIfNeeded()
  await expect(section.getByText('暂无状态', { exact: true })).toBeVisible()
  await expect(section.getByText('暂无数据', { exact: true })).toHaveCount(3)
  await expect(section.getByText('近 90 天未记录中断事件。')).toBeVisible()
})
