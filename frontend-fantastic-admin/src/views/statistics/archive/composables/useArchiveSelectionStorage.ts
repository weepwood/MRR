import type { Ref } from 'vue'
import type { GalleryImage } from '../types'
import { computed, watch } from 'vue'
import { ARCHIVE_SELECTION_STORAGE_PREFIX } from '@/utils/archive-local-state'

export function useArchiveSelectionStorage(
  images: Ref<GalleryImage[]>,
  loadedQuery: Ref<{ bah: string, sjh: string } | null>,
  selectedIds: Ref<Set<string>>,
  keyOf: (item: GalleryImage) => string,
  remember: () => boolean,
) {
  const selectionStorageKey = computed(() => {
    if (!images.value.length || !loadedQuery.value) { return '' }
    const { bah, sjh } = loadedQuery.value
    return bah || sjh ? `${ARCHIVE_SELECTION_STORAGE_PREFIX}${bah || 'none'}:${sjh || 'none'}` : ''
  })

  // 删除和覆盖都被浏览器拒绝时，本页面停止恢复旧值，刷新仍可继续。
  let unavailable = false
  function forgetSelection() {
    const key = selectionStorageKey.value
    if (!key) { return }
    try { localStorage.removeItem(key) }
    catch {
      try { localStorage.setItem(key, '[]') }
      catch { unavailable = true }
    }
  }

  function readSelection() {
    const key = selectionStorageKey.value
    const result = new Set<string>()
    if (!key || !remember() || unavailable) { return result }
    try {
      const raw = localStorage.getItem(key)
      if (!raw) { return result }
      const stored: unknown = JSON.parse(raw)
      if (!Array.isArray(stored) || !stored.length) { return result }
      const validKeys = new Set(images.value.map(keyOf))
      for (const id of stored) {
        if (typeof id === 'string' && id && validKeys.has(id)) { result.add(id) }
      }
    }
    catch { /* 本地选择不可读时保持空选。 */ }
    return result
  }

  // 影像替换会先清理无效选择，待新档案完成恢复后才允许写入它的存储键。
  let restoredKey = ''
  let restored: Set<string> | undefined
  watch([images, selectionStorageKey, remember], () => {
    restoredKey = selectionStorageKey.value
    selectedIds.value = readSelection()
    restored = selectedIds.value
  }, { flush: 'post' })

  watch(selectedIds, (selection) => {
    const restoring = selection === restored
    restored = undefined
    const key = selectionStorageKey.value
    if (restoring || !key || key !== restoredKey || !remember() || unavailable) { return }
    try { localStorage.setItem(key, JSON.stringify([...selection])) }
    catch { /* 存储不可用时仍允许当前选择。 */ }
  })

  watch(remember, (enabled) => {
    if (!enabled) { forgetSelection() }
  })
  return { selectionStorageKey, forgetSelection }
}
