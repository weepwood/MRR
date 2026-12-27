import type { GalleryImage } from '../../types'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { computed, effectScope, nextTick, ref } from 'vue'
import { ARCHIVE_SELECTION_STORAGE_PREFIX, clearArchiveCaseLocalState } from '@/utils/archive-local-state'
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

it('无法枚举时重挂也不恢复前一会话的选页', async () => {
  localStorage.setItem(firstKey, '["1"]')
  const key = vi.spyOn(Storage.prototype, 'key').mockImplementation(() => { throw new Error('blocked') })
  clearArchiveCaseLocalState(localStorage)
  key.mockRestore()
  const state = setup()
  try {
    state.images.value = [{ id: 1 }]
    await nextTick()
    expect(state.selectedIds.value.size).toBe(0)
  }
  finally {
    state.scope.stop()
    clearArchiveCaseLocalState(localStorage)
  }
})

it('清理时 localStorage 本身被禁用，恢复访问后仍隔离旧选择', async () => {
  localStorage.setItem(firstKey, '["1"]')
  const getter = vi.spyOn(window, 'localStorage', 'get').mockImplementation(() => { throw new Error('blocked') })
  clearArchiveCaseLocalState()
  getter.mockRestore()
  const state = setup()
  try {
    state.images.value = [{ id: 1 }]
    await nextTick()
    expect(state.selectedCount.value).toBe(0)
  }
  finally {
    state.scope.stop()
    clearArchiveCaseLocalState()
  }
})

it('同病案号切换上架号时同步解除旧选择，不能暂时选中复用的影像编号', async () => {
  const state = setup()
  try {
    state.remember.value = false
    state.loaded.value = { bah: '10000201', sjh: '20000201' }
    state.images.value = [{ id: 1 }]
    await nextTick()
    state.selectedIds.value = new Set(['1'])
    state.loaded.value = { bah: '10000201', sjh: '20000202' }
    expect(state.selectedIds.value.size).toBe(0)
  }
  finally { state.scope.stop() }
})
