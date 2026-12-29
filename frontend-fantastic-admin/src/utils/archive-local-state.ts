export const ARCHIVE_IMAGE_VERSIONS_STORAGE_KEY = 'MRR-ADMIN:archive-image-versions'
export const ARCHIVE_SELECTION_STORAGE_PREFIX = 'MRR-ADMIN:archive-selection:'
export const ARCHIVE_SEARCH_HISTORY_STORAGE_KEY = 'MRR-ADMIN:archive-search-history:v1'

// 清理失败时，各次挂载都不能重新读取旧病案，直至该存储完成一次清理。
const blocked = new WeakSet<Storage>()
let storageInaccessible = false

export function archiveStorageAvailable(storage: Storage) {
  return !storageInaccessible && !blocked.has(storage)
}

export function forgetArchiveKey(storage: Storage, key: string) {
  try { storage.removeItem(key) }
  catch {
    try { storage.setItem(key, key === ARCHIVE_IMAGE_VERSIONS_STORAGE_KEY ? '{}' : '[]') }
    catch { blocked.add(storage) }
  }
}

export function forgetLocalArchiveKey(key: string) {
  try { forgetArchiveKey(window.localStorage, key) }
  catch { storageInaccessible = true }
}

export function clearArchiveCaseLocalState(storage?: Storage): void {
  try { storage ??= window.localStorage }
  catch {
    storageInaccessible = true
    return
  }
  if (storageInaccessible) {
    try {
      if (storage === window.localStorage) { storageInaccessible = false }
    }
    catch { /* 其他存储清理成功也不能恢复当前终端的读取。 */ }
  }
  blocked.delete(storage)
  forgetArchiveKey(storage, ARCHIVE_IMAGE_VERSIONS_STORAGE_KEY)
  forgetArchiveKey(storage, ARCHIVE_SEARCH_HISTORY_STORAGE_KEY)
  try {
    for (let index = storage.length - 1; index >= 0; index--) {
      const key = storage.key(index)
      if (key?.startsWith(ARCHIVE_SELECTION_STORAGE_PREFIX)) { forgetArchiveKey(storage, key) }
    }
  }
  catch { blocked.add(storage) }
}
