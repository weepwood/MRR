import assert from 'node:assert/strict'
import { copyFileSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import process from 'node:process'
import { test } from 'node:test'
import { pathToFileURL } from 'node:url'

test('only the marked Source checkout uses the shared measurement directory', async (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'mrr output '))
  t.after(() => rmSync(dir, { recursive: true, force: true }))
  for (const key of ['LAB_OUTPUT', 'MRR_CACHE_ROOT']) {
    const previous = process.env[key]
    t.after(() => {
      if (previous === undefined) {
        delete process.env[key]
      }
      else {
        process.env[key] = previous
      }
    })
    delete process.env[key]
  }
  async function load(name) {
    const folder = join(dir, name, 'frontend', 'experiments', 'lab')
    mkdirSync(folder, { recursive: true })
    const file = join(folder, 'output.mjs')
    copyFileSync(new URL('./output.mjs', import.meta.url), file)
    return (await import(pathToFileURL(file).href)).labOutput
  }
  const source = await load('Source')
  const other = await load('other checkout')
  const fallback = source('probe')
  writeFileSync(join(dir, '.mrr-local'), '')
  assert.equal(other('probe'), fallback)
  assert.throws(() => source('probe'))
  const target = join(dir, 'Cache', 'tmp')
  mkdirSync(target, { recursive: true })
  assert.equal(source('probe'), join(target, 'probe'))
  process.env.LAB_OUTPUT = 'override'
  assert.equal(source('probe'), 'override')
})
