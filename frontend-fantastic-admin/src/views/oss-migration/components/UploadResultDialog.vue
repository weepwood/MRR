<script setup lang="ts">
import type { OssUploadBatchResult } from '@/api/modules/oss'
import type { OssUploadResult } from '@/api/types'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import { migrationStatusTag } from '@/constants/migration-status'
import { formatFileSize } from '@/utils/display-format'
import { tableSequenceColumn } from '@/utils/table-sequence'

defineProps<{ uploadResult?: OssUploadBatchResult }>()
const uploadResultVisible = defineModel<boolean>({ required: true })
</script>

<template>
  <MrrDialog v-model="uploadResultVisible" align-center title="手工上传结果" width="min(900px, 92vw)" :destroy-on-close="false" :footer="false">
    <div v-if="uploadResult" role="group" aria-label="上传结果汇总" class="upload-summary">
      <MrrStatusTag tone="info" :label="`总数 ${uploadResult.total ?? uploadResult.results.length}`" />
      <MrrStatusTag v-if="uploadResult.deferred === undefined" tone="info" :label="`成功或跳过 ${uploadResult.success ?? 0}`" />
      <template v-else>
        <MrrStatusTag tone="success" :label="`本次新写入 ${uploadResult.written ?? 0}`" />
        <MrrStatusTag tone="success" :label="`校验复用 ${uploadResult.reused ?? 0}`" />
        <MrrStatusTag tone="info" :label="`此前已登记 ${uploadResult.registered ?? 0}`" />
        <MrrStatusTag v-if="uploadResult.confirmed" tone="info" :label="`已登记（写入方式未知） ${uploadResult.confirmed}`" />
        <MrrStatusTag tone="warning" :label="`暂缓 ${uploadResult.deferred}`" />
      </template>
      <MrrStatusTag tone="warning" :label="`等待上架号 ${uploadResult.waitingSjh ?? 0}`" />
      <MrrStatusTag tone="danger" :label="`失败 ${uploadResult.failed ?? 0}`" />
    </div>
    <el-table :data="uploadResult?.results ?? []" stripe max-height="520">
      <el-table-column v-bind="tableSequenceColumn(0, uploadResult?.results.length ?? 0)" />
      <el-table-column prop="scanId" label="Scan ID" width="100" />
      <el-table-column prop="status" label="结果" min-width="144" class-name="mrr-table-status-column">
        <template #default="{ row }: { row: OssUploadResult }">
          <MrrStatusTag v-if="row.outcome === 'DEFERRED' || row.outcome === 'STALE'" tone="warning" label="暂缓" />
          <MrrStatusTag v-else-if="row.outcome === 'REGISTERED'" tone="info" label="此前已登记" />
          <MrrStatusTag v-else-if="row.outcome === 'REUSED'" tone="success" label="校验复用" />
          <MrrStatusTag v-else-if="row.outcome === 'WRITTEN'" tone="success" label="本次新写入" />
          <MrrStatusTag v-else v-bind="migrationStatusTag(row.status)" />
        </template>
      </el-table-column>
      <el-table-column prop="fileSize" label="文件大小" width="120">
        <template #default="{ row }: { row: OssUploadResult }">
          {{ formatFileSize(row.fileSize) }}
        </template>
      </el-table-column>
      <el-table-column prop="errorMessage" label="说明" min-width="240">
        <template #default="{ row }: { row: OssUploadResult }">
          {{ row.errorMessage || (row.status === 'success' ? '已登记' : '-') }}
        </template>
      </el-table-column>
    </el-table>
  </MrrDialog>
</template>

<style scoped>
.upload-summary {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3);
  align-items: center;
  margin-bottom: var(--mrr-space-3);
}
</style>
