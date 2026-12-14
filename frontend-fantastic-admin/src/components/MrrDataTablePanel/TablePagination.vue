<script setup lang="ts">
import { useMediaQuery } from '@vueuse/core'
import { inject } from 'vue'
import { mrrDataTablePanelLoadingKey } from './context'

// Only for lists with a real total. Cursor-based tables use MrrCursorPagination.
defineProps<{ page: number, size: number, total: number }>()
defineEmits<{ pageChange: [page: number], sizeChange: [size: number] }>()
const loading = inject(mrrDataTablePanelLoadingKey)
const compact = useMediaQuery('(max-width: 760px)')
</script>

<template>
  <el-pagination
    aria-label="分页"
    :current-page="page"
    :page-size="size"
    :page-sizes="[10, 20, 50, 100]"
    :pager-count="compact ? 5 : 7"
    :total="total"
    :disabled="loading"
    layout="total, prev, pager, next, jumper, sizes"
    @update:page-size="$emit('sizeChange', $event)"
    @update:current-page="$emit('pageChange', $event)"
  />
</template>
