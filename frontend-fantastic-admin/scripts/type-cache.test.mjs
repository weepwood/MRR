import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import test from 'node:test'
import { fileURLToPath } from 'node:url'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')

test('warm type checks still reject Vue and tool errors and recover from discarded metadata', () => {
  const parent = join(root, 'node_modules', '.tmp')
  mkdirSync(parent, { recursive: true })
  const dir = mkdtempSync(join(parent, 'mrr-check-'))
  const write = (file, value) => writeFileSync(join(dir, file), value)
  const run = (failure) => {
    const child = spawnSync(process.execPath, [join(root, 'node_modules/vue-tsc/bin/vue-tsc.js'), '-b'], {
      cwd: dir,
      encoding: 'utf8',
      timeout: 60000,
    })
    assert.ifError(child.error)
    const diagnostic = child.stdout + child.stderr
    if (failure) {
      assert.notEqual(child.status, 0)
      assert.match(diagnostic, failure)
    }
    else {
      assert.equal(child.status, 0, diagnostic)
    }
  }
  try {
    mkdirSync(join(dir, 'src'))
    for (const file of ['tsconfig.json', 'tsconfig.app.json', 'tsconfig.node.json']) {
      copyFileSync(join(root, file), join(dir, file))
    }
    write('package.json', '{}')
    const vue = '<script setup lang="ts">const n: number = 1</script><template>{{ n }}</template>'
    write('src/Probe.vue', vue)
    write('vite.config.ts', 'export const mode: number = 1')
    run()
    run()
    for (const name of ['app', 'node']) {
      const path = join(dir, 'node_modules/.tmp', `tsconfig.${name}.tsbuildinfo`)
      const info = JSON.parse(readFileSync(path, 'utf8'))
      assert.ok(info.fileNames.some(file => file.toLowerCase().endsWith(name === 'app' ? 'probe.vue' : 'vite.config.ts')), name)
    }
    write('src/Probe.vue', vue.replace('= 1', '= "wrong"'))
    run(/Probe\.vue.*TS2322/)
    write('src/Probe.vue', vue)
    write('vite.config.ts', 'export const mode: number = "wrong"')
    run(/vite\.config\.ts.*TS2322/)
    write('vite.config.ts', 'export const mode: number = 2')
    write('node_modules/.tmp/tsconfig.app.tsbuildinfo', '{broken')
    run()
    rmSync(join(dir, 'node_modules/.tmp'), { recursive: true })
    run()
  }
  finally {
    rmSync(dir, { force: true, recursive: true })
  }
})
