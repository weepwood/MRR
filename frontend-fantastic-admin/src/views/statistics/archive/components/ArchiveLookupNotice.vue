<script setup lang="ts">
defineProps<{ pending: boolean, changed: boolean }>()
defineEmits<{ restore: [] }>()
</script>

<template>
  <div v-if="pending || changed" class="archive-lookup-notice" role="status">
    <span v-if="pending">正在核对病案，完成后可选页和导出</span>
    <template v-else>
      <span>条件已修改，请查询或</span>
      <el-button size="small" link type="primary" @click="$emit('restore')">
        恢复条件
      </el-button>
    </template>
  </div>
</template>

<style scoped>
.archive-lookup-notice {
  display: flex;
  flex-wrap: wrap;
  grid-column: 1 / -1;
  gap: var(--mrr-space-1);
  align-items: center;
  min-width: 0;
  font-size: var(--mrr-font-size-xs);
  color: var(--text-primary);
}
</style>
