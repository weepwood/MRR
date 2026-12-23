import type { MigrationArchiveRecord, MigrationJob } from '../src/api/modules/oss'
import { expect, test } from '@playwright/test'

test('自动迁移无需批次参数，暂停继续同一任务并查看完整迁移时间', async ({ page }) => {
  const stamp = '2026-12-04T02:00:00+08:00'
  const completed: MigrationArchiveRecord = {
    id: 100,
    jobId: 42,
    archiveId: 9,
    sjh: '100000',
    bah: '771001',
    status: 'completed',
    totalCount: 2,
    migratedCount: 2,
    initialMigratedCount: 0,
    processedImages: 2,
    failedImages: 0,
    migratedBytes: 6,
    startedAt: stamp,
    endedAt: '2026-12-04T02:01:00+08:00',
    completedAt: '2026-12-04T02:01:00+08:00',
  }
  let job: MigrationJob | undefined
  let loseStatus = true
  let history: MigrationArchiveRecord[] = []
  const controls: string[] = []
  await page.route('**/api/v1/oss/migration/**', async (route) => {
    const path = new URL(route.request().url()).pathname
    const method = route.request().method()
    let data: unknown = { list: [], total: 0 }
    const active = job && ['running', 'paused', 'pending', 'cancelling'].includes(job.status ?? '')
    if (path.endsWith('/statistics')) { data = { totalCount: 20, pendingCount: 18, migratedCount: 2 } }
    else if (path.endsWith('/readiness')) {
      data = { ready: !active, ossConfigured: true, sourcePathReadable: true, noActiveJob: !active, pendingCount: 18, sampleSize: 1, sampleReadableCount: 1, activeJob: active ? job : undefined, warnings: [] }
    }
    else if (path.endsWith('/pending-folders')) { data = [] }
    else if (path.endsWith('/archives/summary')) {
      data = { completed: history.length, incomplete: 0, today: history.length, images: history.length * 2, bytes: history.length * 6, daily: [{ day: '2026-12-04', completed: history.length }] }
    }
    else if (path.endsWith('/archives/next')) { data = [{ sjh: '09999', totalCount: 2, migratedCount: 0 }] }
    else if (path.endsWith('/archives/100/unmigrated')) { data = { list: [], hasMore: false, nextAfterId: 0 } }
    else if (path.endsWith('/archives')) {
      data = { list: history, total: history.length, page: 1, size: 20 }
    }
    else if (path.endsWith('/jobs') && method === 'POST') {
      expect(route.request().postDataJSON()).toEqual({ mode: 'auto', migrationUnit: 'archive' })
      controls.push('start')
      job = { id: 42, mode: 'auto', migrationUnit: 'archive', status: 'running', totalCount: 0, processedCount: 1, failedCount: 0, processedImages: 2, failedImages: 0, currentArchiveSjh: '09999', currentArchiveTotal: 2, currentArchiveMigrated: 0, startedAt: stamp, activeProcessingMs: 2000, processedBytes: 2097152, observedAttempts: 2, sourceReadNanos: 600000000, objectCheckNanos: 100000000, putNanos: 1000000000, databaseNanos: 200000000, rateWaitNanos: 100000000, sourceBytes: 2097152, putRequestedBytes: 1048576, putConfirmedBytes: 1048576, reusedBytes: 1048576, maxImagesPerSecond: 5, imageConcurrency: 2, retryRound: 0, nextRetryAt: '2026-12-04T02:03:00+08:00' }
      history = [completed]
      data = job
    }
    else if (path.endsWith('/jobs/42/pause')) { controls.push('pause'); job = { ...job, status: 'paused', pauseReason: 'USER', nextRetryAt: undefined }; data = job }
    else if (path.endsWith('/jobs/42/resume')) { controls.push('resume'); job = { ...job, status: 'running', pauseReason: undefined, retryRound: 1 }; data = job }
    else if (path.endsWith('/jobs/42/cancel')) { controls.push('stop'); job = { ...job, status: 'cancelling' }; data = job }
    else if (path.endsWith('/jobs/42') && job?.status === 'cancelling' && loseStatus) {
      loseStatus = false
      data = null
    }
    else if (path.endsWith('/jobs/42')) { data = job }
    else if (path.endsWith('/jobs')) { data = { list: job ? [job] : [], total: job ? 1 : 0 } }
    await route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/oss-migration')
  await expect(page.getByRole('button', { name: '开始迁移', exact: true })).toBeEnabled()
  await expect(page.getByText('最大迁移病案数量（本）', { exact: true })).toBeHidden()
  await page.getByRole('button', { name: '开始迁移', exact: true }).click()
  await page.getByRole('dialog').getByRole('button', { name: '开始迁移', exact: true }).click()
  await expect(page.getByText('等待延迟重试 ·', { exact: false })).toBeVisible()
  await expect(page.locator('.current-job-card .mrr-status-tag--info')).toHaveText('等待重试')
  await expect(page.getByText('平均成功处理速度', { exact: true })).toBeVisible()
  await expect(page.getByText('1.00 张/s', { exact: true })).toBeVisible()
  await expect(page.getByText('5 张/s', { exact: true })).toBeVisible()
  await expect(page.getByText('单本图片并发上限', { exact: true })).toBeVisible()
  await expect(page.getByText('2 张', { exact: true }).first()).toBeVisible()
  const stages = page.locator('details').filter({ hasText: '分阶段性能观测' })
  await expect(stages.getByText('PUT 已确认写入', { exact: true })).toBeHidden()
  await stages.locator('summary').click()
  await expect(stages.getByText('最大已观测耗时：OSS PUT 调用', { exact: false })).toBeVisible()
  await expect(stages.getByText('PUT 已确认写入', { exact: true })).toBeVisible()
  await expect(stages.getByText('内容一致复用', { exact: true })).toBeVisible()
  await expect(stages.getByText('1.00 MiB', { exact: true })).toHaveCount(3)
  await stages.locator('summary').click()
  await page.getByRole('button', { name: '暂停迁移', exact: true }).click()
  await expect(page.getByRole('button', { name: '继续迁移', exact: true })).toBeVisible()
  await expect(page.locator('.current-job-card .mrr-status-tag--warning')).toContainText('已暂停')
  await page.getByRole('button', { name: '继续迁移', exact: true }).click()
  await expect(page.getByRole('button', { name: '暂停迁移', exact: true })).toBeVisible()
  await expect(page.getByText('自动领取 · 第 1 轮重试', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '停止迁移', exact: true }).click()
  await page.getByRole('dialog').getByRole('button', { name: '确认停止', exact: true }).click()
  await expect(page.getByText(/正在等待全部在途图片/)).toBeVisible()
  await expect(page.getByRole('button', { name: '停止迁移', exact: true })).toBeDisabled()
  await expect(page.getByRole('button', { name: '开始迁移', exact: true })).toHaveCount(0)
  await expect(page.getByText(/任务状态更新中断/)).toBeVisible()
  await expect(page.getByRole('button', { name: '停止迁移', exact: true })).toBeDisabled()
  job = { ...job, status: 'cancelled' }
  await page.getByRole('button', { name: '刷新全部', exact: true }).click()
  await expect(page.getByText(/任务状态更新中断/)).toHaveCount(0)
  await expect(page.getByRole('button', { name: '开始迁移', exact: true })).toBeEnabled({ timeout: 15000 })
  await page.getByRole('button', { name: '刷新病案', exact: true }).click()
  await page.getByRole('button', { name: '100000', exact: true }).click()
  await expect(page.getByRole('heading', { name: '病案迁移详情', exact: true })).toBeVisible()
  const drawer = page.getByRole('dialog', { name: '病案迁移详情', exact: true })
  await expect(drawer).toHaveClass(/mrr-drawer-shell/)
  expect(await drawer.evaluate(el => el.closest('.el-overlay')?.parentElement === document.body)).toBe(true)
  await expect(drawer.locator('.el-drawer__footer')).toHaveCount(0)
  await expect.poll(async () => Math.abs((await drawer.boundingBox())!.width - Math.min(460, page.viewportSize()!.width))).toBeLessThanOrEqual(1)
  await expect(page.getByText('当前未迁移图片', { exact: true })).toBeVisible()
  await expect(page.getByText('完整迁移时间', { exact: true }).last()).toBeVisible()
  expect(controls).toEqual(['start', 'pause', 'resume', 'stop'])
})

test('迁移检查失败撤销上次通过状态，重新检查后恢复', async ({ page }) => {
  let fail = false
  await page.route('**/api/v1/oss/migration/readiness**', route => route.fulfill(fail
    ? { json: { code: 500, message: '合成检查失败' } }
    : { json: { code: 200, data: { ready: true, ossConfigured: true, sourcePathReadable: true, noActiveJob: true, pendingCount: 18, sampleSize: 1, sampleReadableCount: 1 } } }))
  await page.goto('/oss-migration')
  const start = page.getByRole('button', { name: '开始迁移', exact: true })
  const refresh = page.getByRole('button', { name: '重新检查', exact: true })
  await expect(start).toBeEnabled()
  fail = true
  await refresh.click()
  await expect(page.getByText('未取得迁移前检查结果，请重新检查。')).toBeVisible()
  await expect(start).toBeDisabled()
  await expect(page.getByText('可开始迁移')).toHaveCount(0)
  fail = false
  await refresh.click()
  await expect(start).toBeEnabled()
})
