import assert from 'node:assert/strict'
import { test } from 'node:test'
import { selectLintTargets } from './lint-changed.mjs'

const root = 'frontend-fantastic-admin/'
const select = (files, exists) => selectLintTargets(files.map(file => root + file), exists)

test('ordinary sources are incremental and experimental/live tests are linted', () => {
  const files = ['src/A.vue', 'src/a.css', 'e2e-live/test.ts', 'experiments/design-vocabulary/model.mjs', 'vitest.config.ts', 'src/deleted.ts', 'README.md']
  assert.deepEqual(select(files, file => file !== 'src/deleted.ts'), {
    eslint: ['src/A.vue', 'e2e-live/test.ts', 'experiments/design-vocabulary/model.mjs', 'vitest.config.ts'],
    stylelint: ['src/A.vue', 'src/a.css'],
  })
})

test('policy or dependency changes require the complete supported lint scope', () => {
  for (const file of ['eslint.config.js', 'stylelint.config.js', 'pnpm-workspace.yaml', 'package.json', 'pnpm-lock.yaml', 'patches/element-plus@2.14.3.patch', 'scripts/lint-changed.mjs']) {
    assert.deepEqual(select([file], () => false), { eslint: ['.'], stylelint: ['src/**/*.{css,scss,vue}'] }, file)
  }
})

test('unrelated repository changes and removed ordinary files do not invoke lint', () => {
  assert.deepEqual(selectLintTargets(['backend-repo/pom.xml', `${root}src/deleted.ts`], () => false), { eslint: [], stylelint: [] })
})

test('changed configuration data is not limited to TypeScript and Vue', () => {
  assert.deepEqual(select(['components.json', 'src/config.yaml', 'e2e/.auth/admin.json']), {
    eslint: ['components.json', 'src/config.yaml', 'e2e/.auth/admin.json'],
    stylelint: [],
  })
})
