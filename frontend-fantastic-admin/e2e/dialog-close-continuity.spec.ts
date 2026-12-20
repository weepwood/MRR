import type { Locator, Page } from '@playwright/test'
import { expect, test } from '@playwright/test'
import { isolateLocalVisualSettings } from './helpers/local-visual-settings'

async function prepare(page: Page, palette: string, scheme: string, motion: boolean) {
  await isolateLocalVisualSettings(page)
  await page.addInitScript(({ palette, scheme, motion }) => {
    localStorage.setItem('MRR-ADMIN:app-settings', JSON.stringify({
      app: { themePalette: palette, colorScheme: scheme, enableMotion: motion },
      layout: { enableMobileAdaptation: true },
    }))
  }, { palette, scheme, motion })
  await page.route('**/api/v1/scan/cursor/condition?**', route => route.fulfill({
    json: { code: 200, message: 'success', data: { list: [{ id: 1, bah: 'E2E-2026-001', brxh: 'P001', sjh: 'S001', filename: 'synthetic-record.pdf', btype: 1, pages: 3, openerNo: 'tester', folder: '/synthetic/e2e', migrationStatus: 'verified' }], hasMore: false, size: 20 } },
  }))
  await page.route('**/api/v1/patients/query', route => route.fulfill({
    json: { code: 200, data: { list: [{ id: 92001, bah: '00004217', name: '合成患者甲', department: '示例科室', bingqu: '示例病区', chuangwei: 'A-08', ruyuan: '2026-01-08', admissiontime: '2026-01-08 08:30:00' }], total: 1 } },
  }))
  await page.route('**/api/v1/auth/users?*', route => route.fulfill({
    json: { code: 200, data: { list: [{ id: 301, username: 'pending.test', displayName: '待审核测试', status: 'pending', roleCode: 'OPERATOR', applyRemark: '模拟申请' }], total: 1 } },
  }))
  await page.setViewportSize({ width: 1440, height: 900 })
}

// Sample rendered geometry and effective opacity through the closing frames,
// including animationend before Vue removes its leave classes.
async function sampleClose(dialog: Locator, action: 'header' | 'cancel') {
  return dialog.evaluate(async (node, action) => {
    const panel = node.querySelector<HTMLElement>('.el-dialog') ?? node as HTMLElement
    const overlay = panel.closest<HTMLElement>('.el-overlay')!
    const container = panel.closest<HTMLElement>('.el-overlay-dialog')!
    const body = panel.querySelector('.el-dialog__body')!
    const initialInputs = [...body.querySelectorAll('input, textarea')].map(el => el.value)
    const initialText = body.textContent
    const initialTitle = panel.querySelector('.el-dialog__header')?.textContent
    const initialRect = panel.getBoundingClientRect()
    const frames: { t: number, opacity: number, maskOpacity: number, contentOpacity: number, maskAnimation: string, maskDelay: string, height: number, y: number, changed: boolean, display: string, event: string }[] = []
    const start = performance.now()
    const sample = (event: string) => {
      const a = getComputedStyle(overlay)
      const b = getComputedStyle(container)
      const r = panel.getBoundingClientRect()
      frames.push({
        t: Math.round(performance.now() - start),
        maskOpacity: Number(a.opacity),
        contentOpacity: Number(b.opacity),
        maskAnimation: a.animationName,
        maskDelay: a.animationDelay,
        opacity: Number(a.opacity) * Number(b.opacity) * Number(getComputedStyle(panel).opacity),
        height: r.height,
        y: r.y,
        changed: initialTitle !== panel.querySelector('.el-dialog__header')?.textContent || initialText !== body.textContent || initialInputs.some((value, i) => value !== body.querySelectorAll('input, textarea')[i]?.value),
        display: a.display,
        event,
      })
    }
    const end = () => sample('end')
    overlay.addEventListener('animationend', end)
    overlay.addEventListener('transitionend', end)
    sample('before')
    if (action === 'header') { panel.querySelector<HTMLButtonElement>('.el-dialog__headerbtn')!.click() }
    else if (action === 'cancel') { [...panel.querySelectorAll<HTMLButtonElement>('button')].find(el => el.textContent?.trim() === '取消')!.click() }
    await new Promise<void>((resolve) => {
      function frame() {
        sample('frame')
        if (performance.now() - start < 400) { requestAnimationFrame(frame) }
        else { resolve() }
      }
      requestAnimationFrame(frame)
    })
    overlay.removeEventListener('animationend', end)
    overlay.removeEventListener('transitionend', end)
    return { frames, initialHeight: initialRect.height, initialY: initialRect.y }
  }, action)
}

for (const [palette, scheme] of [['mrr', 'light'], ['mrr', 'dark'], ['gr8r', 'light'], ['gr8r', 'dark']]) {
  for (const [target, action, title] of [['users', '审核注册申请', '审核注册申请'], ['records', '详情', '记录详情'], ['patients', '编辑患者', '编辑患者信息']]) {
    test(`${palette}/${scheme} ${target} 关闭不回弹且内容保持到隐藏`, async ({ page }) => {
      await prepare(page, palette, scheme, true)
      await page.goto(`/${target}`)
      const trigger = page.getByRole('button', { name: action }).first()
      await trigger.click()
      const dialog = page.getByRole('dialog', { name: title, exact: true })
      await expect(dialog).toBeVisible()
      await expect(dialog.locator('.mrr-dialog-shell--business')).toBeVisible()
      expect(await dialog.evaluate(el => el.closest('.el-overlay')?.parentElement === document.body)).toBe(true)
      if (target === 'records') {
        await expect(dialog.locator('.el-dialog__footer')).toHaveCount(0)
      }
      await expect(page.locator('.el-overlay:visible.dialog-fade-enter-active')).toHaveCount(0)
      const result = await sampleClose(dialog, 'header')
      const visible = result.frames.filter(frame => frame.display !== 'none' && frame.height > 0)
      await test.info().attach('close-frames', { body: JSON.stringify(result), contentType: 'application/json' })
      await expect(dialog).toBeHidden()
      expect(visible.length).toBeGreaterThan(2)
      // Registration review is the accepted reference: the mask and content
      // use the same native leave progress, never a page-entry animation.
      expect(visible[0]!.maskAnimation).toBe('none')
      const fading = visible.filter(frame => frame.contentOpacity < 0.95 && frame.contentOpacity > 0.05)
      expect(fading.length).toBeGreaterThan(1)
      for (const frame of fading) {
        expect(frame.maskAnimation).toBe('modal-fade-out')
        expect(frame.maskDelay).toBe('0s')
        expect(Math.abs(frame.maskOpacity - frame.contentOpacity), JSON.stringify(frame)).toBeLessThanOrEqual(0.08)
      }
      for (const [i, frame] of visible.entries()) {
        expect(frame.opacity, JSON.stringify(frame)).toBeLessThanOrEqual((visible[i - 1]?.opacity ?? 1) + 0.035)
        if (frame.opacity > 0.03) {
          expect(frame.changed, JSON.stringify(frame)).toBe(false)
          expect(Math.abs(frame.height - result.initialHeight)).toBeLessThanOrEqual(1)
        }
      }
      await expect(page.locator('body')).not.toHaveClass(/el-popup-parent--hidden/)
    })
  }
}

test('患者编辑取消与重新打开：保留退场内容，重新填充原始值', async ({ page }) => {
  await prepare(page, 'mrr', 'light', true)
  await page.goto('/patients')
  const trigger = page.getByRole('button', { name: '编辑患者', exact: true }).first()
  await trigger.click()
  const dialog = page.getByRole('dialog', { name: '编辑患者信息' })
  await dialog.getByRole('textbox', { name: '姓名', exact: true }).fill('未保存的合成草稿')
  await expect(page.locator('.el-overlay:visible.dialog-fade-enter-active')).toHaveCount(0)
  const result = await sampleClose(dialog, 'cancel')
  const visible = result.frames.filter(frame => frame.display !== 'none' && frame.height > 0)
  expect(visible.filter(frame => frame.opacity > 0.03).every(frame => !frame.changed)).toBe(true)
  await expect(dialog).toBeHidden()
  await trigger.click()
  await expect(dialog.getByRole('textbox', { name: '姓名', exact: true })).toHaveValue('合成患者甲')
  await page.keyboard.press('Escape')
  await expect(dialog).toBeHidden()
  await expect(page.locator('body')).not.toHaveClass(/el-popup-parent--hidden/)
})

test('装箱编辑取消时不提前重置标题和字段', async ({ page }) => {
  await prepare(page, 'mrr', 'light', true)
  const record = { id: 92002, bah: '00004217', sjh: '00000608', boxNo: 'BOX-DEMO-01', expectedBoxNo: 'BOX-DEMO-02', status: 'MISPLACED', remark: '合成备注', updatedAt: '2026-01-08T09:15:00' }
  await page.route(/\/api\/v1\/archive-box-records(?:\/|\?|$)/, (route) => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith(`/archive-box-records/${record.id}`)) {
      return route.fulfill({ json: { code: 200, data: record } })
    }
    // 模拟列表仍保留旧展示值，编辑框必须读取最新详情。
    const data = path.endsWith('/summary')
      ? { totalRecords: 1, totalBoxes: 1, missingCount: 0, abnormalCount: 1 }
      : { list: [{ ...record, bah: '00004216' }], total: 1 }
    return route.fulfill({ json: { code: 200, data } })
  })
  await page.goto('/archive-boxes')
  await page.getByRole('button', { name: '编辑装箱记录', exact: true }).first().click()
  const dialog = page.getByRole('dialog', { name: '编辑装箱记录' })
  await expect(dialog.getByRole('textbox', { name: '病案号', exact: true })).toHaveValue(record.bah)
  await expect(page.locator('.el-overlay:visible.dialog-fade-enter-active')).toHaveCount(0)
  const result = await sampleClose(dialog, 'cancel')
  await test.info().attach('close-frames', { body: JSON.stringify(result), contentType: 'application/json' })
  const visible = result.frames.filter(frame => frame.display !== 'none' && frame.height > 0)
  expect(visible.filter(frame => frame.opacity > 0.03).every(frame => !frame.changed)).toBe(true)
  await expect(page.locator('.el-overlay:visible')).toHaveCount(0)
  await page.getByRole('button', { name: '新增装箱记录', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '新增装箱记录' }).getByRole('textbox', { name: '病案号', exact: true })).toHaveValue('')
})
