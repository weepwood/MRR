<script setup lang="ts">
defineProps<{ notice: { text: string, retry?: () => Promise<void> } }>()
</script>

<template>
  <div class="archive-history-notice" role="status">
    <span>{{ notice.text }}</span>
    <el-button v-if="notice.retry" type="primary" link size="small" @click="notice.retry()">
      重试
    </el-button>
  </div>
</template>

<style scoped>
.archive-history-notice {
  display: flex;
  flex: none;
  gap: 8px;
  align-items: center;
  padding: 4px 8px;
  font-size: 13px;
  line-height: 1.5;
  color: var(--el-text-color-regular);
}
</style>
