import { existsSync, realpathSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import process from 'node:process'
import { fileURLToPath } from 'node:url'

export function labOutput(relative) {
  if (process.env.LAB_OUTPUT) {
    return process.env.LAB_OUTPUT
  }
  const workspace = fileURLToPath(new URL('../../../../', import.meta.url))
  if (existsSync(join(workspace, '.mrr-local'))) {
    const parent = join(workspace, 'Cache', 'tmp')
    if (realpathSync(parent) !== parent) {
      throw new Error('MRR temporary files must stay in the workspace')
    }
    return join(parent, relative)
  }
  const root = process.env.MRR_CACHE_ROOT
  return join(root ? join(root, 'tmp') : tmpdir(), relative)
}
