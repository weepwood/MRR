import { realpathSync, statSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { basename, dirname, join } from 'node:path'
import process from 'node:process'
import { fileURLToPath } from 'node:url'

export function labOutput(relative) {
  if (process.env.LAB_OUTPUT) {
    return process.env.LAB_OUTPUT
  }
  const source = fileURLToPath(new URL('../../../', import.meta.url))
  const workspace = dirname(source)
  if (basename(source) === 'Source' && statSync(join(workspace, '.mrr-local'), { throwIfNoEntry: false })?.isFile()) {
    const parent = join(workspace, 'Cache', 'tmp')
    if (realpathSync(parent) !== parent) {
      throw new Error('MRR temporary files must stay in the workspace')
    }
    return join(parent, relative)
  }
  const root = process.env.MRR_CACHE_ROOT
  const fallback = process.platform === 'win32' ? tmpdir() : '/tmp'
  return join(root ? join(root, 'tmp') : fallback, relative)
}
