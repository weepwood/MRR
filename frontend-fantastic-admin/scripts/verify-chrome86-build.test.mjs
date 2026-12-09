import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import fs from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import process from 'node:process'

import { test } from 'node:test'

function checkFixture(sourceCss, productCss = '.fixture { color: red }') {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'mrr-chrome86-gate-'))
  try {
    for (const dir of ['scripts', 'src', 'dist/assets', 'dist/browser_upgrade']) {
      fs.mkdirSync(path.join(root, dir), { recursive: true })
    }
    fs.copyFileSync(new URL('./verify-chrome86-build.mjs', import.meta.url), path.join(root, 'scripts/verify-chrome86-build.mjs'))
    fs.writeFileSync(path.join(root, 'src/fixture.css'), sourceCss)
    fs.writeFileSync(path.join(root, 'dist/index.html'), 'Chrome 86<script type="module" src="/assets/polyfills-a.js"></script><script type="module" src="/assets/index-a.js"></script>')
    fs.writeFileSync(path.join(root, 'dist/assets/polyfills-a.js'), 'findLast hasOwn structuredClone toReversed')
    fs.writeFileSync(path.join(root, 'dist/assets/index-a.js'), '')
    fs.writeFileSync(path.join(root, 'dist/assets/index-a.css'), productCss)
    fs.writeFileSync(path.join(root, 'dist/browser_upgrade/index.css'), 'top: 0; right: 0; bottom: 0; left: 0;')
    const run = spawnSync(process.execPath, [path.join(root, 'scripts/verify-chrome86-build.mjs')], { encoding: 'utf8' })
    return { status: run.status, output: run.stdout + run.stderr }
  }
  finally {
    fs.rmSync(root, { recursive: true, force: true })
  }
}

for (const condition of ['not (color: color-mix(in srgb, red, blue))', '(display: grid)', 'not selector(:has(*))', 'selector(:has(*)) or (display: grid)']) {
  test(`rejects unsupported source selectors under ${condition}`, () => {
    const result = checkFixture(`@supports ${condition} { .fixture:has(.child) { color: red } }`)
    assert.equal(result.status, 1, result.output)
    assert.match(result.output, /源码使用了 Chrome 86 不支持的 :has/)
  })
}

test('rejects unsupported product selector inside a legacy fallback', () => {
  const result = checkFixture('.fixture { color: red }', '@supports not (color: color-mix(in srgb, red, blue)) { .fixture:has(.child) { color: red } }')
  assert.equal(result.status, 1, result.output)
  assert.match(result.output, /生产 CSS 使用了 Chrome 86 不支持的 :has/)
})

test('accepts explicitly gated modern selector enhancement, including nesting', () => {
  const css = '@supports (display: grid) { @supports selector(:has(*)) { .fixture:has(.child) { color: red } } }'
  const result = checkFixture(css, css)
  assert.equal(result.status, 0, result.output)
})

test('accepts ordinary legacy fallback', () => {
  const css = '@supports not (color: color-mix(in srgb, red, blue)) { .fixture { color: red } }'
  const result = checkFixture(css, css)
  assert.equal(result.status, 0, result.output)
})

for (const condition of ['(corner-shape: squircle)', 'selector(:has(*))']) {
  test(`accepts explicit unsupported feature probe ${condition}`, () => {
    const css = `@supports ${condition} { .fixture:is(.child) { color: red } }`
    const result = checkFixture(css, css)
    assert.equal(result.status, 0, result.output)
  })
}

test('rejects negated corner-shape probe', () => {
  const result = checkFixture('@supports not (corner-shape: squircle) { .fixture:is(.child) { color: red } }')
  assert.equal(result.status, 1, result.output)
  assert.match(result.output, /源码使用了 Chrome 86 不支持的 :is/)
})

test('ignores zero and <=1ms lifecycle signals but reports a literal alongside a token', () => {
  const signals = checkFixture('.fixture { transition-delay: 0s; animation-duration: 1ms; transition-duration: .01ms; }')
  assert.equal(signals.status, 0, signals.output)
  assert.doesNotMatch(signals.output, /直接写死时长/)
  const mixed = checkFixture('.fixture { transition: opacity var(--mrr-motion-feedback), transform 200ms; }')
  assert.equal(mixed.status, 0, mixed.output)
  assert.match(mixed.output, /1 处 transition \/ animation 直接写死时长/)
})
