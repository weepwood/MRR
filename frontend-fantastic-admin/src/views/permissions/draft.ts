import type { PermissionDefinition } from '@/utils/permission'
import { PERMISSION_HIERARCHY, resolvePermissions } from '@/utils/permission'

export function matchesPermission(def: PermissionDefinition, query: string) {
  return [def.shortLabel, def.label, def.value, def.category].some(text => text.toLowerCase().includes(query.trim().toLowerCase()))
}

export function directGrants(perms: string[]) {
  return [...new Set(perms)].filter(permission => !perms.some(other =>
    other !== permission && PERMISSION_HIERARCHY[other]?.includes(permission),
  ))
}

export function compareGrants(original: string[], draft: string[]) {
  const before = new Set(resolvePermissions(original))
  const current = new Set(resolvePermissions(draft))
  const added = [...current].filter(key => !before.has(key))
  const removed = [...before].filter(key => !current.has(key))
  const oldDirect = directGrants(original)
  const direct = directGrants(draft)
  const granted = direct.filter(key => !oldDirect.includes(key))
  const revoked = oldDirect.filter(key => !direct.includes(key))
  const changed = new Set([...added, ...removed, ...granted, ...revoked])
  return { current, added, removed, direct, granted, revoked, changed }
}
