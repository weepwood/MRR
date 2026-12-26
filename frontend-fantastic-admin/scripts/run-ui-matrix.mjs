import { spawnSync } from 'node:child_process'
import { mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import path from 'node:path'
import process from 'node:process'
import { fileURLToPath } from 'node:url'

export function runMatrix(scope) {
  const dir = process.env.MRR_UI_MATRIX_EVIDENCE
  if (!dir || !path.isAbsolute(dir)) { throw new Error('请通过 MRR_UI_MATRIX_EVIDENCE 指定绝对截图目录') }
  mkdirSync(dir, { recursive: true })
  // Playwright 启动时会清空 outputDir，必须与操作者指定的证据目录隔离。
  const temp = mkdtempSync(path.join(tmpdir(), 'mrr-ui-matrix-'))
  try {
    const { status, error } = spawnSync(process.execPath, [
      fileURLToPath(import.meta.resolve('@playwright/test/cli')),
      'test',
      '--config=playwright.ui-matrix.config.ts',
      '--output',
      path.join(temp, 'results'),
    ], {
      cwd: path.resolve(import.meta.dirname, '..'),
      stdio: 'inherit',
      env: {
        ...process.env,
        MRR_E2E_PORT: process.env.MRR_E2E_PORT ?? '19621',
        MRR_UI_MATRIX_SCOPE: scope,
        MRR_UI_MATRIX_ROWS: temp,
      },
    })
    if (error) { throw error }
    const rows = readdirSync(temp).filter(file => file.endsWith('.json')).sort().flatMap(file => JSON.parse(readFileSync(path.join(temp, file), 'utf8')))
    if (rows.length) {
      writeFileSync(path.join(dir, 'matrix.json'), JSON.stringify(rows, null, 2))
    }
    process.exitCode = status === 0 && rows.length ? 0 : 1
    process.stdout.write(`审查记录 ${rows.length} 组。\n`)
  }
  finally {
    rmSync(temp, { recursive: true, force: true })
  }
}
