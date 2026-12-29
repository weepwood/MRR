import { mkdirSync } from 'node:fs'
import { isAbsolute, join } from 'node:path'
import process from 'node:process'
import { defineConfig, devices } from '@playwright/test'
import base from './playwright.config'

// Explicit candidate qualification; the default PR/release Chromium gate is unchanged.
const warmup = base.projects!.find(project => project.name === 'warmup')!
// 使用完整文件名，以免 settings-layout 等后缀意外匹配另一组用例。
const workflowChecks = [
  'archive-encounter-identity',
  'archive-manifest-layout',
  'archive-scan-navigation',
  'archive-viewer-navigation',
  'archive-workbench-controls',
  'archive-workbench-panels',
  'archive-workbench-search',
  'auth-storage-healing',
  'database-browse-demo',
  'dynamic-scan-overlays',
  'exchange-filter-labels',
  'filter-field-labels',
  'filter-range-labels',
  'global-visual',
  'legacy-route-settings',
  'list-workspace-ui',
  'navigation-keyboard',
  'ocr-batch-actions',
  'operations-dashboard',
  'query-page-consistency',
  'runtime-error-detail',
  'runtime-settings-layout',
  'search-field-style',
  'settings-layout',
  'shared-ui-layout',
  'statistics-query-results',
  'statistics-year-shortcut',
  'switch-unification',
  'v11-entry-quality',
  'v11-loaded-states',
  'v11-repair-workbench',
  'workbench-ui-layout',
].map(name => `**/${name}.spec.ts`)
const routeMatrix = /candidate-route-matrix\.qualification\.ts$/

// macOS 的 Firefox 同时使用 HOME 和 Core Foundation 的用户目录。
// 仅为显式启用本地缓存的 Firefox 进程隔离配置，避免写入日常浏览器目录。
function firefoxOptions() {
  const root = process.env.MRR_CACHE_ROOT
  if (process.platform !== 'darwin' || !root || !isAbsolute(root)) {
    return {}
  }
  const home = join(root, 'firefox-home')
  mkdirSync(home, { recursive: true, mode: 0o700 })
  return {
    launchOptions: {
      env: {
        HOME: home,
        CFFIXED_USER_HOME: home,
        TMPDIR: join(root, 'tmp'),
        PATH: process.env.PATH ?? '/usr/bin:/bin',
        LANG: process.env.LANG ?? 'en_US.UTF-8',
      },
    },
  }
}

export default defineConfig({
  ...base,
  workers: 2,
  forbidOnly: true,
  use: { ...base.use, trace: 'retain-on-failure' },
  retries: 0,
  outputDir: 'test-results-cross-browser',
  reporter: [
    ['list'],
    ['html', { outputFolder: 'playwright-cross-browser-report', open: 'never' }],
    ['junit', { outputFile: 'test-results-cross-browser/e2e-junit.xml' }],
  ],
  projects: [
    warmup,
    {
      name: 'chromium-matrix',
      testMatch: routeMatrix,
      use: { ...devices['Desktop Chrome'] },
      dependencies: ['warmup'],
    },
    {
      name: 'firefox',
      testMatch: [routeMatrix, ...workflowChecks],
      use: { ...devices['Desktop Firefox'], ...firefoxOptions() },
      dependencies: ['warmup'],
    },
    {
      name: 'webkit',
      testMatch: [routeMatrix, ...workflowChecks],
      use: { ...devices['Desktop Safari'] },
      dependencies: ['warmup'],
    },
  ],
})
