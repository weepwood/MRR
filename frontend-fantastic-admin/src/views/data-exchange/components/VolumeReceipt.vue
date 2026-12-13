<script setup lang="ts">
defineProps<{
  receipt: { count: number, next?: string | number } | null
  disabled: boolean
}>()
defineEmits<{ next: [] }>()
</script>

<template>
  <div role="status" class="volume-receipt">
    <template v-if="receipt">
      <span>
        本卷 {{ receipt.count.toLocaleString('zh-CN') }} 条，已发起下载。
        <template v-if="receipt.next">
          下一卷从 ID {{ receipt.next }} 之后继续，请先核对已下载文件。
        </template>
        <template v-else>
          本次查询没有更多记录。
        </template>
      </span>
      <el-button v-if="receipt.next" :disabled="disabled" @click="$emit('next')">
        导出下一卷
      </el-button>
    </template>
    <template v-else>
      已发起下载，未返回分卷信息，无法判断是否还有记录。请勿按行数推算起始 ID。
    </template>
  </div>
</template>

<style scoped>
.volume-receipt {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: space-between;
  padding: var(--mrr-space-3);
  margin-top: var(--mrr-space-3);
  font-size: var(--mrr-font-size-sm);
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-md);
}
</style>
