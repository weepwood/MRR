<script setup lang="ts">
import type { ExportCenterJob } from '@/api/modules/operations'
import { formatDateTime as formatTime } from '@/utils/display-format'
import { tableSequenceColumn } from '@/utils/table-sequence'

defineProps<{
  jobs: ExportCenterJob[]
  taskLabels: Record<string, string>
  formatBytes: (value?: number) => string
}>()

const scopeLabels: Record<string, string> = {
  WHOLE_ARCHIVE: '整份病案',
  SELECTED_IMAGES: '选定影像',
  SELECTED: '选定影像',
  BATCH: '批量导出',
}

function statusType(status: string): 'success' | 'danger' | 'warning' | 'info' {
  if (status === 'SUCCESS') {
    return 'success'
  }
  if (status === 'FAILED' || status === 'EXPIRED') {
    return 'danger'
  }
  if (status === 'PROCESSING' || status === 'PENDING') {
    return 'warning'
  }
  return 'info'
}
</script>

<template>
  <el-table :data="jobs" border height="600" class="job-table">
    <el-table-column type="expand" width="44">
      <template #default="{ row }">
        <div class="job-details">
          <p>状态编码 {{ row.status }} · 范围编码 {{ row.scope }}</p>
          <p>SHA-256 {{ row.sha256 || '未生成' }}</p>
        </div>
      </template>
    </el-table-column>
    <el-table-column v-bind="tableSequenceColumn()" />
    <el-table-column prop="error_message" label="失败原因" min-width="180" show-overflow-tooltip />
    <el-table-column prop="created_at" label="创建时间" width="180">
      <template #default="scope">
        {{ formatTime(scope.row.created_at) }}
      </template>
    </el-table-column>
    <el-table-column prop="format" label="格式" width="80" />
    <el-table-column prop="scope" label="生成条件" min-width="120">
      <template #default="{ row }">
        {{ scopeLabels[row.scope] ?? row.scope }}
      </template>
    </el-table-column>
    <el-table-column label="病案范围" min-width="180">
      <template #default="scope">
        {{ scope.row.bah || '-' }} / {{ scope.row.sjh || '-' }}
      </template>
    </el-table-column>
    <el-table-column label="条数" width="100">
      <template #default="scope">
        {{ scope.row.processed_count }}/{{ scope.row.planned_count }}
      </template>
    </el-table-column>
    <el-table-column label="大小" width="110">
      <template #default="scope">
        {{ formatBytes(scope.row.output_bytes || scope.row.estimated_bytes) }}
      </template>
    </el-table-column>
    <el-table-column label="过期时间" width="180">
      <template #default="scope">
        {{ formatTime(scope.row.expires_at) }}
      </template>
    </el-table-column>
    <el-table-column prop="download_count" label="下载次数" width="100" />
    <el-table-column label="状态" width="110" fixed="right" class-name="mrr-table-status-column">
      <template #default="scope">
        <MrrStatusTag :tone="statusType(scope.row.status)" :label="taskLabels[scope.row.status] ?? scope.row.status" />
      </template>
    </el-table-column>
  </el-table>
</template>

<style scoped>
.job-table {
  margin-top: var(--mrr-space-4);
}

.job-details {
  padding-inline: var(--mrr-space-4);
  overflow-wrap: anywhere;
}
</style>
