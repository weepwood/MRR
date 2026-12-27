<script setup lang="ts">
import { useMediaQuery } from '@vueuse/core'
import { inject } from 'vue'
import { vPageSizeLabel } from '@/ui/provider/control-labels'
import { mrrDataTablePanelLoadingKey } from './context'

// Only for lists with a real total. Cursor-based tables use MrrCursorPagination.
withDefaults(defineProps<{
  page: number
  size: number
  total: number
  label?: string
  sizes?: number[]
}>(), {
  sizes: () => [10, 20, 50, 100],
})
defineEmits<{ pageChange: [page: number], sizeChange: [size: number] }>()
const loading = inject(mrrDataTablePanelLoadingKey)
const compact = useMediaQuery('(max-width: 760px)')
</script>

<template>
  <!-- Keep the menu wide enough for 100 条/页 as the trigger label changes. -->
  <el-pagination
    v-page-size-label="label"
    :aria-label="label ? `${label}分页` : '分页'"
    :popper-style="{ minWidth: '10em' }"
    :current-page="page"
    :page-size="size"
    :page-sizes="sizes"
    :pager-count="compact ? 5 : 7"
    :total="total"
    :disabled="loading"
    layout="total, prev, pager, next, jumper, sizes"
    @update:page-size="$emit('sizeChange', $event)"
    @update:current-page="$emit('pageChange', $event)"
  />
</template>
