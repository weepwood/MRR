export const ARCHIVE_IMAGE_VERSIONS_STORAGE_KEY = 'MRR-ADMIN:archive-image-versions'
export const ARCHIVE_SELECTION_STORAGE_PREFIX = 'MRR-ADMIN:archive-selection:'
export const ARCHIVE_SEARCH_HISTORY_STORAGE_KEY = 'MRR-ADMIN:archive-search-history:v1'

/** Best effort: a browser can independently deny enumeration and deletion. */
export function clearArchiveCaseLocalState(storage: Storage): void {
  const remove = (key: string) => {
    try { storage.removeItem(key) }
    catch { /* Storage may be blocked; logout must still continue. */ }
  }
  remove(ARCHIVE_IMAGE_VERSIONS_STORAGE_KEY)
  remove(ARCHIVE_SEARCH_HISTORY_STORAGE_KEY)
  try {
    const keys: string[] = []
    for (let index = 0; index < storage.length; index++) {
      const key = storage.key(index)
      if (key?.startsWith(ARCHIVE_SELECTION_STORAGE_PREFIX)) { keys.push(key) }
    }
    keys.forEach(remove)
  }
  catch { /* Enumeration can fail even when fixed-key removal succeeds. */ }
}
