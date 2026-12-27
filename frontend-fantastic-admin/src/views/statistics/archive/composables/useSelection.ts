import type { ComputedRef } from 'vue'
import { computed, ref, watch } from 'vue'

export type SelectionIntent = 'select' | 'deselect' | 'toggle'

export interface Selectable {
  id?: number | string
  filename?: string
}

export function useSelection<T extends Selectable>(validItems: ComputedRef<T[]>) {
  const selectedIds = ref<Set<string>>(new Set())
  const selectedCount = computed(() => selectedIds.value.size)
  const allVisibleSelected = computed(() =>
    validItems.value.length > 0 && validItems.value.every(isSelected),
  )

  function keyOf(item: T): string {
    return String(item.id || item.filename || '')
  }

  function isSelected(item: T): boolean {
    return selectedIds.value.has(keyOf(item))
  }

  // One bounded undo entry. Reference checks invalidate it on an external
  // restore/refresh or a different dossier, even if image IDs are reused.
  let lastChange: { before: Set<string>, after: Set<string>, scope: T[] } | null = null

  function commit(next: Set<string>) {
    const before = selectedIds.value
    if (before.size === next.size && [...next].every(key => before.has(key))) { return false }
    selectedIds.value = next
    lastChange = { before, after: selectedIds.value, scope: validItems.value }
    return true
  }

  function setSelected(item: T, selected: boolean) {
    const key = keyOf(item)
    if (!key || isSelected(item) === selected) { return false }
    const next = new Set(selectedIds.value)
    if (selected) { next.add(key) }
    else { next.delete(key) }
    return commit(next)
  }

  function selectImage(item: T) { return setSelected(item, true) }
  function deselectImage(item: T) { return setSelected(item, false) }
  function toggleSelect(item: T) { return setSelected(item, !isSelected(item)) }

  function clearUndo() { lastChange = null }

  function undoSelection() {
    const change = lastChange
    clearUndo()
    if (!change || change.scope !== validItems.value || change.after !== selectedIds.value) { return false }
    selectedIds.value = change.before
    return true
  }

  function toggleItems(items: T[]): void {
    const keys = items.map(keyOf).filter(Boolean)
    if (!keys.length) {
      return
    }

    const next = new Set(selectedIds.value)
    if (keys.every(key => next.has(key))) {
      keys.forEach(key => next.delete(key))
    }
    else {
      keys.forEach(key => next.add(key))
    }
    commit(next)
  }

  /** Replace only the active filter's selection; leave other categories intact. */
  function selectItems(items: T[], scope: T[], additive = false): void {
    const next = new Set(selectedIds.value)
    if (!additive) {
      for (const item of scope) {
        next.delete(keyOf(item))
      }
    }
    for (const item of items) {
      const key = keyOf(item)
      if (key) {
        next.add(key)
      }
    }
    commit(next)
  }

  function selectAllVisible(): void {
    if (selectedIds.value.size === validItems.value.length && validItems.value.length > 0) {
      commit(new Set())
    }
    else {
      commit(new Set(validItems.value.map(keyOf)))
    }
  }

  function clear(): void {
    commit(new Set())
  }

  const selectedItems = computed(() => selectedCount.value ? validItems.value.filter(isSelected) : [])

  watch(validItems, () => {
    clearUndo()
    if (!selectedIds.value.size) { return }
    const validKeys = new Set(validItems.value.map(keyOf))
    const filtered = new Set([...selectedIds.value].filter(k => validKeys.has(k)))
    if (filtered.size !== selectedIds.value.size) {
      selectedIds.value = filtered
    }
  })

  return {
    selectedIds,
    selectedCount,
    allVisibleSelected,
    selectedItems,
    keyOf,
    isSelected,
    selectImage,
    deselectImage,
    toggleSelect,
    undoSelection,
    clearUndo,
    toggleItems,
    selectItems,
    selectAllVisible,
    clear,
  }
}
