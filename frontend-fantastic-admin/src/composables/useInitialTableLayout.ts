import type { TableInstance } from 'element-plus'
import type { Ref } from 'vue'
import { nextTick, watch } from 'vue'

// Element Plus registers columns on the first tick. Resolve their widths before
// the initial observer delivery so wrapped cells do not resize the whole table.
export function useInitialTableLayout(table: Readonly<Ref<Pick<TableInstance, 'doLayout'> | null>>) {
  watch(table, async (instance) => {
    if (!instance) { return }
    await nextTick() // Element Plus registers the column definitions.
    await nextTick() // Vue renders the resulting colgroup before measuring.
    if (table.value === instance) { instance.doLayout?.() }
  }, { flush: 'post' })
}
