<script setup lang="ts">
import type { OssUploadBatchResult } from '@/api/modules/oss'
import type { OssUploadResult } from '@/api/types'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import { migrationStatusTag } from '@/constants/migration-status'
import { tableSequenceColumn } from '@/utils/table-sequence'
import { formatFileSize } from '../migration-file-size'

defineProps<{ uploadResult?: OssUploadBatchResult }>()
const uploadResultVisible = defineModel<boolean>({ required: true })
</script>

<template>
  <MrrDialog v-model="uploadResultVisible" align-center title="手工上传结果" width="min(900px, 92vw)" :destroy-on-close="false" :footer="false">
    <div v-if="uploadResult" role="group" aria-label="上传结果汇总" class="upload-summary">
      <MrrStatusTag tone="info" :label="`总数 ${uploadResult.total ?? uploadResult.results.length}`" />
      <MrrStatusTag tone="success" :label="`成功或跳过 ${uploadResult.success ?? 0}`" />
      <MrrStatusTag tone="warning" :label="`等待上架号 ${uploadResult.waitingSjh ?? 0}`" />
      <MrrStatusTag tone="danger" :label="`失败 ${uploadResult.failed ?? 0}`" />
    </div>
    <el-table :data="uploadResult?.results ?? []" stripe max-height="520">
      <el-table-column v-bind="tableSequenceColumn(0, uploadResult?.results.length ?? 0)" />
      <el-table-column prop="scanId" label="Scan ID" width="100" />
      <el-table-column prop="status" label="结果" min-width="144" class-name="mrr-table-status-column">
        <template #default="{ row }: { row: OssUploadResult }">
          <MrrStatusTag v-bind="migrationStatusTag(row.status)" />
        </template>
      </el-table-column>
      <el-table-column prop="fileSize" label="文件大小" width="120">
        <template #default="{ row }: { row: OssUploadResult }">
          {{ formatFileSize(row.fileSize) }}
        </template>
      </el-table-column>
      <el-table-column prop="errorMessage" label="说明" min-width="240">
        <template #default="{ row }: { row: OssUploadResult }">
          {{ row.errorMessage || '上传成功或已有一致对象' }}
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
