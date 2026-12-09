import { execFileSync, spawnSync } from 'node:child_process'
import { existsSync } from 'node:fs'
import path from 'node:path'
import process from 'node:process'
import { fileURLToPath } from 'node:url'

const frontendRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const repositoryRoot = path.resolve(frontendRoot, '..')
const prefix = 'frontend-fantastic-admin/'
const fullLintInputs = new Set([
  'eslint.config.js',
  'stylelint.config.js',
  'uno.config.ts',
  'postcss.config.js',
  'package.json',
  'pnpm-workspace.yaml',
  'pnpm-lock.yaml',
  '.node-version',
  'scripts/lint-changed.mjs',
])

/** Scope based on both sides of the diff, including deleted policy files. */
export function selectLintTargets(paths, exists = () => true) {
  const relative = [...new Set(paths.filter(file => file.startsWith(prefix)).map(file => file.slice(prefix.length)))]
  if (relative.some(file => fullLintInputs.has(file) || file.startsWith('patches/'))) {
    return { eslint: ['.'], stylelint: ['src/**/*.{css,scss,vue}'] }
  }
  const existing = relative.filter(exists)
  return {
    eslint: existing.filter(file => /\.(?:[cm]?[jt]sx?|vue|json|ya?ml)$/.test(file)),
    stylelint: existing.filter(file => file.startsWith('src/') && /\.(?:css|scss|vue)$/.test(file)),
  }
}

function getChangedFiles() {
  const headSha = process.env.LINT_HEAD_SHA?.trim() || 'HEAD'
  const requestedBaseSha = process.env.LINT_BASE_SHA?.trim()
  const baseSha = requestedBaseSha && !/^0+$/.test(requestedBaseSha)
    ? requestedBaseSha
    : `${headSha}^`
  // No rename detection: keep the deletion of a configuration file visible.
  const output = execFileSync('git', ['diff', '--no-renames', '--name-only', '-z', baseSha, headSha, '--', prefix], { cwd: repositoryRoot })
  return output.toString('utf8').split('\0').filter(Boolean)
}

function run(command, files, shouldFix) {
  if (!files.length) {
    console.log(`[lint-changed] No changed files for ${command}.`)
    return
  }
  console.log(`[lint-changed] ${command}${shouldFix ? ' --fix' : ''}: ${files.join(', ')}`)
  const args = ['exec', command, ...(shouldFix ? ['--fix'] : []), ...files]
  const result = spawnSync('pnpm', args, { cwd: frontendRoot, stdio: 'inherit' })
  if (result.error) { throw result.error }
  if (result.status !== 0) { process.exitCode = 1 }
}

if (path.resolve(process.argv[1] || '') === fileURLToPath(import.meta.url)) {
  const targets = selectLintTargets(getChangedFiles(), file => existsSync(path.resolve(frontendRoot, file)))
  const shouldFix = process.argv.includes('--fix')
  run('eslint', targets.eslint, shouldFix)
  run('stylelint', targets.stylelint, shouldFix)
}
