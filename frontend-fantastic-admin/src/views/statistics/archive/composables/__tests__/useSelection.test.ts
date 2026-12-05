import { describe, expect, it } from 'vitest'
import { computed, ref } from 'vue'
import { useSelection } from '../useSelection'

describe('useSelection', () => {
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
})
