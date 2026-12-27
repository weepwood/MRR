<script setup lang="ts">
defineProps<{
  label: '批次' | '病案任务'
  page: number
  count: number
  size: number
  end: boolean
  busy: boolean
}>()

const emit = defineEmits<{ previous: [], next: [] }>()
const status = ref<HTMLElement>()

function move(direction: 'previous' | 'next') {
  // 按钮在切页时临时禁用，先把焦点留在同一组的页码和结果提示上。
  status.value?.focus({ preventScroll: true })
  if (direction === 'next') { emit('next') }
  else { emit('previous') }
}
</script>

<template>
  <!-- 满页也可能是末页。只提供前后翻页，不把尚未读取的页码标为可达。 -->
  <div class="batch-paging">
    <span ref="status" role="status" tabindex="-1" class="batch-paging__status mrr-focus-surface">
      第 {{ page }} 页 · 本页 {{ count }} 条<template v-if="end && (page > 1 || count === size)"> · 已到最后一页</template>
    </span>
    <el-button-group v-if="page > 1 || count === size">
      <el-button :disabled="busy || page <= 1" :aria-label="`上一页${label}`" @click="move('previous')">
        上一页
      </el-button>
      <el-button :disabled="busy || end" :aria-label="`下一页${label}`" @click="move('next')">
        下一页
      </el-button>
    </el-button-group>
  </div>
</template>

<style scoped>
.batch-paging {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  min-width: 0;
}

.batch-paging__status {
  font-size: var(--mrr-font-size-sm);
  font-variant-numeric: tabular-nums;
  color: var(--mrr-muted-foreground);
}
</style>
