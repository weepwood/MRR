import { describe, expect, it } from 'vitest'
import { computed, nextTick, ref } from 'vue'
import { useSelection } from '../useSelection'

describe('useSelection', () => {
  it('skips indexing every page on an empty selection', async () => {
    let reads = 0
    const images = ref<{ id: number }[]>([])
    const selection = useSelection(computed(() => images.value))
    images.value = Array.from({ length: 1000 }, (_, index) => ({ get id() { reads++; return index + 1 } }))
    await nextTick()
    expect(selection.selectedCount.value).toBe(0)
    // ZIP、PDF 和分类统计在空选时也会读取选页列表。
    expect(selection.selectedItems.value).toEqual([])
    expect(reads).toBe(0)
  })

  it('空选后恢复同数量的选择、替换当前影像和撤销，均按现有原档顺序读取', async () => {
    const images = ref([{ id: 1, page: 'A' }, { id: 2, page: 'B' }, { id: 3, page: 'C' }])
    const selection = useSelection(computed(() => images.value))
    const pages = () => selection.selectedItems.value.map(image => image.page)
    expect(pages()).toEqual([])
    selection.selectedIds.value = new Set(['3', '1'])
    expect(pages()).toEqual(['A', 'C'])
    selection.selectedIds.value = new Set(['3', '2'])
    expect(pages()).toEqual(['B', 'C'])
    images.value = [{ id: 3, page: '新三' }, { id: 2, page: '新二' }]
    await nextTick()
    expect(pages()).toEqual(['新三', '新二'])
    selection.clear()
    expect(pages()).toEqual([])
    expect(selection.undoSelection()).toBe(true)
    expect(pages()).toEqual(['新三', '新二'])
    selection.selectedIds.value.clear()
    expect(pages()).toEqual([])
    selection.selectedIds.value.add('2')
    expect(pages()).toEqual(['新二'])
  })

  it('toggles a group of images without clearing selections from other groups', () => {
    const images = ref([{ id: 1 }, { id: 2 }, { id: 3 }])
    const selection = useSelection(computed(() => images.value))

    selection.toggleItems(images.value.slice(0, 2))
    selection.toggleSelect(images.value[2])
    selection.toggleItems(images.value.slice(0, 2))

    expect(selection.selectedIds.value).toEqual(new Set(['3']))
  })
  it('replaces a range only inside the current category and supports additive ranges', () => {
    const images = ref(Array.from({ length: 8 }, (_, index) => ({ id: index + 1 })))
    const selection = useSelection(computed(() => images.value))
    const scope = images.value.slice(0, 6)
    selection.toggleSelect(images.value[7])
    selection.toggleSelect(images.value[0])
    selection.selectItems(scope.slice(2, 5), scope)
    expect(selection.selectedIds.value).toEqual(new Set(['8', '3', '4', '5']))
    selection.selectItems(scope.slice(3, 6), scope, true)
    expect(selection.selectedIds.value).toEqual(new Set(['8', '3', '4', '5', '6']))
    selection.selectItems(scope.slice(2, 3), scope)
    expect(selection.selectedIds.value).toEqual(new Set(['8', '3']))
  })
  it('explicit selection is idempotent and no-op preserves identity and undo', () => {
    const images = ref([{ id: 1 }, { id: 2 }])
    const selection = useSelection(computed(() => images.value))
    expect(selection.selectImage(images.value[0])).toBe(true)
    const selected = selection.selectedIds.value
    expect(selection.selectImage(images.value[0])).toBe(false)
    expect(selection.selectedIds.value).toBe(selected)
    expect(selection.deselectImage(images.value[1])).toBe(false)
    expect(selection.undoSelection()).toBe(true)
    expect(selection.selectedCount.value).toBe(0)
    expect(selection.undoSelection()).toBe(false)
    selection.selectImage(images.value[0])
    selection.deselectImage(images.value[0])
    expect(selection.deselectImage(images.value[0])).toBe(false)
    expect(selection.undoSelection()).toBe(true)
    expect(selection.selectedIds.value).toEqual(new Set(['1']))
  })

  it('undo cannot restore selection across list replacement or external restore', async () => {
    const images = ref([{ id: 1 }, { id: 2 }])
    const selection = useSelection(computed(() => images.value))
    selection.selectImage(images.value[0])
    images.value = [{ id: 1 }, { id: 3 }]
    expect(selection.undoSelection()).toBe(false)
    await nextTick()
    selection.deselectImage(images.value[0])
    selection.selectedIds.value = new Set(['3'])
    expect(selection.undoSelection()).toBe(false)
    expect(selection.selectedIds.value).toEqual(new Set(['3']))
  })

  it('undo restores the last batch only and never records a no-op', () => {
    const images = ref([{ id: 1 }, { id: 2 }, { id: 3 }])
    const selection = useSelection(computed(() => images.value))
    selection.selectImage(images.value[0])
    selection.toggleItems(images.value.slice(1))
    selection.selectImage(images.value[2])
    expect(selection.undoSelection()).toBe(true)
    expect(selection.selectedIds.value).toEqual(new Set(['1']))
    expect(selection.undoSelection()).toBe(false)
  })
})
