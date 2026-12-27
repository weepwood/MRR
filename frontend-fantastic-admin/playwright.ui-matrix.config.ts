import process from 'node:process'
import { defineConfig, devices } from '@playwright/test'
import base from './playwright.config'

if (!process.env.MRR_UI_MATRIX_ROWS || Number(process.env.MRR_E2E_PORT) === 9138) {
  throw new Error('请通过逐页或筛选矩阵脚本运行，并避开 9138 预览端口')
}
const server = base.webServer
if (!server || Array.isArray(server)) { throw new Error('需要独立的本地 Mock 服务') }

export default defineConfig({
  ...base,
  forbidOnly: true,
  workers: 3,
  retries: 0,
  timeout: 60_000,
  reporter: 'list',
  use: {
    ...base.use,
    ...devices['Desktop Chrome'],
    reducedMotion: 'reduce',
    trace: 'off',
    screenshot: 'off',
    video: 'off',
  },
  projects: [{ name: 'ui-matrix', testMatch: /ui-page-matrix\.qualification\.ts$/ }],
  webServer: {
    ...server,
    reuseExistingServer: false,
    env: { ...server.env, VITE_BUILD_MOCK: 'true', VITE_APP_DEMO_MODE: 'false' },
  },
})
