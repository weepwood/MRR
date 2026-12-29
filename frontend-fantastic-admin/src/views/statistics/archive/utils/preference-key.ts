import { getActivePinia } from 'pinia'
import { archiveAccessMode } from '@/utils/archive-access-mode'
import { getCurrentUser } from '@/utils/session'

const ownerKey = 'MRR-ADMIN:archive-preference-owner'

/** 旧版只有一份本机偏好。首个已核验的内部账号沿用原键，其他账号使用独立键。 */
export function scopedPreferenceKey(key: string, accountId: number | undefined, storage: Storage) {
  if (!accountId || !Number.isSafeInteger(accountId) || accountId < 1) { return `${key}:guest` }
  const owner = String(accountId)
  if (storage.getItem(ownerKey) === null) { storage.setItem(ownerKey, owner) }
  return storage.getItem(ownerKey) === owner ? key : `${key}:user:${owner}`
}

export function preferenceKey(key: string, storage: Storage = localStorage) {
  if (!getActivePinia()) { return key }
  if (archiveAccessMode.value !== 'internal') { return `${key}:external` }
  return scopedPreferenceKey(key, getCurrentUser().id, storage)
}
