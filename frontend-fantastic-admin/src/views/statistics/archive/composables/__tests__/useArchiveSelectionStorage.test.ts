import type { GalleryImage } from '../../types'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { computed, effectScope, nextTick, ref } from 'vue'
import { ARCHIVE_SELECTION_STORAGE_PREFIX } from '@/utils/archive-local-state'
import { useArchiveSelectionStorage } from '../useArchiveSelectionStorage'
import { useSelection } from '../useSelection'

const firstKey = `${ARCHIVE_SELECTION_STORAGE_PREFIX}a:none`
const secondKey = `${ARCHIVE_SELECTION_STORAGE_PREFIX}b:none`
function setup() {
  const scope = effectScope()
  const state = scope.run(() => {
    const images = ref<GalleryImage[]>([])
    const loaded = ref({ bah: 'a', sjh: '' })
    const remember = ref(true)
    const selection = useSelection(computed(() => images.value))
    const storage = useArchiveSelectionStorage(images, loaded, selection.selectedIds, selection.keyOf, () => remember.value)
    return { ...selection, ...storage, images, loaded, remember }
  })!
  return { ...state, scope }
}

afterEach(() => {
  vi.restoreAllMocks()
  localStorage.removeItem(firstKey)
  localStorage.removeItem(secondKey)
})

describe('档案选页记忆', () => {
  it('切换档案时不把前一个档案的清空动作写入新档案', async () => {
    const state = setup()
    try {
      localStorage.setItem(firstKey, '["1","missing"]')
      localStorage.setItem(secondKey, '["2"]')
      const write = vi.spyOn(Storage.prototype, 'setItem')
      state.images.value = [{ id: 1 }]
      await nextTick()
      expect([...state.selectedIds.value]).toEqual(['1'])
      state.loaded.value = { bah: 'b', sjh: '' }
      state.images.value = [{ id: 2 }]
      await nextTick()
      expect([...state.selectedIds.value]).toEqual(['2'])
      expect(write).not.toHaveBeenCalled()
      state.clear()
      await nextTick()
      expect(localStorage.getItem(secondKey)).toBe('[]')
      expect(localStorage.getItem(firstKey)).toBe('["1","missing"]')
    }
    finally { state.scope.stop() }
  })

  it('删除和写入均被拒绝时，旧选页不再用于本页刷新', async () => {
    const state = setup()
    try {
      localStorage.setItem(firstKey, '["1"]')
      state.images.value = [{ id: 1 }]
      await nextTick()
      expect(state.selectedCount.value).toBe(1)
      const deny = () => { throw new DOMException('synthetic', 'SecurityError') }
      vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(deny)
      vi.spyOn(Storage.prototype, 'setItem').mockImplementation(deny)
      state.forgetSelection()
      state.images.value = [{ id: 1 }]
      await nextTick()
      expect(state.selectedCount.value).toBe(0)
      state.selectImage(state.images.value[0])
      await nextTick()
      expect(state.selectedCount.value).toBe(1)
    }
    finally { state.scope.stop() }
  })
})
