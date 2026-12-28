import type { Ref } from 'vue'
import type { GalleryImage } from '../types'
import { computed, watch } from 'vue'
import { ARCHIVE_SELECTION_STORAGE_PREFIX, archiveStorageAvailable, forgetLocalArchiveKey } from '@/utils/archive-local-state'

export function useArchiveSelectionStorage(
  images: Ref<GalleryImage[]>,
  loadedQuery: Ref<{ bah: string, sjh: string } | null>,
  selectedIds: Ref<Set<string>>,
  keyOf: (item: GalleryImage) => string,
  remember: () => boolean | undefined,
) {
  const selectionStorageKey = computed(() => {
    if (!images.value.length || !loadedQuery.value) { return '' }
    const { bah, sjh } = loadedQuery.value
    return bah || sjh ? `${ARCHIVE_SELECTION_STORAGE_PREFIX}${bah || 'none'}:${sjh || 'none'}` : ''
  })

  function removeStoredSelection() {
    const key = selectionStorageKey.value
    if (key) { forgetLocalArchiveKey(key) }
  }

  function readSelection() {
    const key = selectionStorageKey.value
    const result = new Set<string>()
    if (!key || !remember()) { return result }
    try {
      if (!archiveStorageAvailable(localStorage)) { return result }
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

  // 同档修改分类只替换影像数组，有效勾选由 useSelection 保留。只在换档后尝试恢复一次。
  let restoration: 'pending' | 'edited' | undefined
  let restored: Set<string> | undefined

  function forgetSelection() {
    restoration = undefined
    removeStoredSelection()
    if (selectedIds.value.size) { selectedIds.value = new Set() }
    restored = selectedIds.value
  }

  function persistSelection() {
    const key = selectionStorageKey.value
    if (!key || !remember()) { return }
    try { if (archiveStorageAvailable(localStorage)) { localStorage.setItem(key, JSON.stringify([...selectedIds.value])) } }
    catch { /* 存储不可用时仍允许当前选择。 */ }
  }

  watch(selectionStorageKey, (key) => {
    if (selectedIds.value.size) { selectedIds.value = new Set() }
    restoration = key ? 'pending' : undefined
  }, { flush: 'sync', immediate: true })

  // 撤销会复用操作前的 Set，依赖最终引用会漏掉等待期间的先选后撤销。
  watch(selectedIds, () => {
    if (restoration) { restoration = 'edited' }
  }, { flush: 'sync' })

  watch([images, selectionStorageKey, remember], ([, key, enabled], [, , previous]) => {
    if (!key || enabled === undefined) { return }
    const initial = restoration
    restoration = undefined
    if (!enabled) {
      if (initial || previous !== false) { removeStoredSelection() }
      return
    }
    if (!initial) { return }
    // 等待配置时的人工操作（包括选中后取消）优先于旧缓存。
    if (initial === 'edited') {
      persistSelection()
      return
    }
    selectedIds.value = readSelection()
    restored = selectedIds.value
  }, { flush: 'post', immediate: true })

  watch(selectedIds, (selection) => {
    if (!restoration && selection !== restored) { persistSelection() }
    restored = undefined
  })
  return { selectionStorageKey, forgetSelection }
}
