<script setup lang="ts">
import type { UploadFile, UploadFiles, UploadInstance, UploadRawFile, UploadUserFile } from 'element-plus'
import type { DataExchangeDataset, DataExchangeImportResult } from '@/api/modules/data-exchange'
import { ElMessage, genFileId } from 'element-plus'
import { Download, Upload as UploadFilled } from 'lucide-vue-next'
import { computed, onActivated, onBeforeUnmount, onDeactivated, ref, watch } from 'vue'
import {
  downloadDataExchangeTemplate,
  importDataExchangeFile,
} from '@/api/modules/data-exchange'
import MrrInfoTip from '@/components/MrrInfoTip/index.vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import { useUserStore } from '@/store/modules/user'
import { actionDialog } from '@/ui/components/ActionDialog'
import useAuth from '@/utils/composables/useAuth'
import { createCsvBlob, downloadBlob, downloadResponseBlob } from '@/utils/file-download'

interface FieldDefinition {
  name: string
  description: string
}

const props = defineProps<{
  active: boolean
  dataset: DataExchangeDataset
  title: string
  description: string
  fields: FieldDefinition[]
  maxFileSize: string
}>()

const emit = defineEmits<{
  imported: [result: DataExchangeImportResult]
}>()

const uploadRef = ref<UploadInstance>()
const fileList = ref<UploadUserFile[]>([])
const selectedFile = ref<File>()
const result = ref<DataExchangeImportResult>()
const validating = ref(false)
const importing = ref(false)
const downloadingTemplate = ref(false)

const user = useUserStore()
const { auth } = useAuth()
const mounted = ref(true)
const available = computed(() => mounted.value && props.active && auth('record:edit'))
const validatedFile = ref<File>()
const datasetCodes: Record<DataExchangeDataset, DataExchangeImportResult['dataset']> = {
  'patients': 'MR_PATIENT',
  'statistics': 'MR_STATISTICS',
  'archive-boxes': 'MR_ARCHIVE_BOX_RECORD',
  'scan': 'MR_SCAN',
}
const updateLabel = computed(() => props.dataset === 'statistics' ? '匹配已有（含未变化）' : '更新')
let generation = 0

function invalidate() {
  generation++
  resetResult()
}
watch([available, () => props.dataset, () => user.sessionEpoch, selectedFile], invalidate, { flush: 'sync' })
watch(() => user.sessionEpoch, () => {
  selectedFile.value = undefined
  fileList.value = []
}, { flush: 'sync' })
onActivated(() => { mounted.value = true })
onDeactivated(() => { mounted.value = false })
onBeforeUnmount(() => { mounted.value = false })

const canCommit = computed(() => {
  return available.value && !!selectedFile.value && selectedFile.value === validatedFile.value
    && !!result.value?.canImport
    && result.value.dryRun
    && result.value.errorRows === 0
})

const errorReportLabel = computed(() => {
  return result.value?.errorsTruncated ? '下载当前错误明细' : '下载错误报告'
})

function resetResult() {
  validatedFile.value = undefined
  result.value = undefined
}

function handleFileChange(uploadFile: UploadFile, uploadFiles: UploadFiles) {
  selectedFile.value = uploadFile.raw
  fileList.value = uploadFiles.slice(-1)
  resetResult()
}

function handleFileRemove() {
  selectedFile.value = undefined
  resetResult()
}

function handleExceed(files: File[]) {
  uploadRef.value?.clearFiles()
  const file = files[0] as UploadRawFile
  file.uid = genFileId()
  uploadRef.value?.handleStart(file)
}

async function validateFile() {
  if (!available.value || validating.value || importing.value) { return }
  if (!selectedFile.value) {
    ElMessage.warning(`请先选择${props.title}文件`)
    return
  }
  invalidate()
  const version = generation
  const file = selectedFile.value
  validating.value = true
  try {
    const response = await importDataExchangeFile(props.dataset, file, true)
    if (version !== generation || !available.value) { return }
    if (response.data?.dataset !== datasetCodes[props.dataset] || response.data.dryRun !== true) {
      ElMessage.warning('校验回执不匹配，请重新校验')
      return
    }
    validatedFile.value = file
    result.value = response.data
    if (canCommit.value) {
      ElMessage.success('文件校验通过，可以确认导入')
    }
    else {
      ElMessage.warning('文件存在错误，请修正后重新上传')
    }
  }
  finally {
    validating.value = false
  }
}

async function commitImport() {
  if (importing.value || validating.value || !canCommit.value || !selectedFile.value || !result.value) { return }
  const file = selectedFile.value
  const dataset = props.dataset
  const checked = result.value
  const version = generation
  const estimate = dataset === 'patients'
    ? `有效唯一行 ${checked.validRows} 条，实际新增以写入结果为准`
    : `预计新增 ${checked.insertedRows} 条、${updateLabel.value} ${checked.updatedRows} 条`
  importing.value = true
  try {
    try {
      await actionDialog.confirm(
        `将写入“${props.title}”：${estimate}，检出重复 ${checked.duplicateRows} 条。系统会在写入前再次执行完整校验。`,
        '确认正式导入',
        { confirmButtonText: '确认写入', cancelButtonText: '取消', type: 'warning' },
      )
    }
    catch { return }
    if (version !== generation || !canCommit.value || result.value !== checked || selectedFile.value !== file) { return }
    // 一旦发出请求就消费本次校验；失联时不能将上一次预览直接用于重发。
    resetResult()
    const response = await importDataExchangeFile(dataset, file, false)
    if (version !== generation || !available.value) { return }
    if (response.data?.dataset !== datasetCodes[dataset] || response.data.dryRun !== false) {
      ElMessage.warning('未能确认导入结果，请核对数据后再操作')
      return
    }
    result.value = response.data
    if (!response.data.canImport || response.data.errorRows > 0) {
      ElMessage.warning('正式导入前的再次校验未通过，本次未写入数据库')
      return
    }
    const updates = dataset === 'patients' ? '' : `，${updateLabel.value} ${response.data.updatedRows} 条`
    ElMessage.success(`导入完成：新增 ${response.data.insertedRows} 条${updates}，跳过重复 ${response.data.duplicateRows} 条`)
    emit('imported', response.data)
  }
  finally {
    importing.value = false
  }
}

async function downloadTemplate() {
  downloadingTemplate.value = true
  try {
    const response = await downloadDataExchangeTemplate(props.dataset)
    downloadResponseBlob(response, `${props.dataset}-template.csv`)
  }
  finally {
    downloadingTemplate.value = false
  }
}

function downloadErrorReport() {
  if (!result.value?.errors.length) {
    return
  }

  const report = createCsvBlob(
    ['rowNumber', 'field', 'message', 'value'],
    result.value.errors.map(error => [
      error.rowNumber,
      error.field,
      error.message,
      error.value,
    ]),
  )
  downloadBlob(report, `${props.dataset}-validation-errors-${today()}.csv`)
}

function today() {
  return new Date().toISOString().slice(0, 10)
}
</script>

<template>
  <MrrSectionCard class="dataset-card" :title="title" :description="description">
    <template #title-suffix>
      <MrrInfoTip
        label="导入校验说明：先校验，后写入。表头必须与模板一致。存在格式或关联错误时，本次文件不会写入数据库。"
        placement="top"
      >
        <div class="import-safety-tooltip">
          <strong>先校验，后写入</strong>
          <p>表头必须与模板一致。存在格式或关联错误时，本次文件不会写入数据库。</p>
        </div>
      </MrrInfoTip>
    </template>
    <template #actions>
      <el-button :icon="Download" :loading="downloadingTemplate" @click="downloadTemplate">
        下载模板
      </el-button>
    </template>

    <div class="panel-content">
      <div class="mrr-field-grid">
        <div v-for="field in fields" :key="field.name" class="mrr-field-item">
          <code>{{ field.name }}</code>
          <span>{{ field.description }}</span>
        </div>
      </div>

      <el-upload
        ref="uploadRef"
        v-model:file-list="fileList"
        drag
        action="#"
        accept=".csv,.xlsx,.xls"
        :auto-upload="false"
        :limit="1"
        :disabled="validating || importing"
        :on-change="handleFileChange"
        :on-remove="handleFileRemove"
        :on-exceed="handleExceed"
      >
        <el-icon class="el-icon--upload">
          <UploadFilled />
        </el-icon>
        <div class="el-upload__text">
          拖入数据文件，或<em>点击选择</em>
        </div>
        <template #tip>
          <div class="el-upload__tip">
            支持 CSV / XLSX / XLS，{{ maxFileSize }}，最多 100,000 行。CSV 支持 UTF-8、UTF-16 和 GB18030。
          </div>
        </template>
      </el-upload>

      <div class="action-row">
        <el-button
          type="primary"
          plain
          :loading="validating"
          :disabled="!selectedFile || importing"
          @click="validateFile"
        >
          校验文件
        </el-button>
        <el-button
          type="primary"
          :loading="importing"
          :disabled="!canCommit || validating"
          @click="commitImport"
        >
          确认导入
        </el-button>
      </div>

      <section v-if="result" class="result-section">
        <div class="result-summary mrr-stat-strip">
          <div class="summary-item mrr-stat-tile">
            <span class="mrr-stat-tile__label">文件编码</span>
            <strong class="mrr-stat-tile__value">{{ result.encoding }}</strong>
          </div>
          <div class="summary-item mrr-stat-tile">
            <span class="mrr-stat-tile__label">数据行</span>
            <strong class="mrr-stat-tile__value">{{ result.totalRows }}</strong>
          </div>
          <div class="summary-item mrr-stat-tile">
            <span class="mrr-stat-tile__label">有效唯一行</span>
            <strong class="mrr-stat-tile__value">{{ result.validRows }}</strong>
          </div>
          <div v-if="dataset !== 'patients' || !result.dryRun" class="summary-item mrr-stat-tile">
            <span class="mrr-stat-tile__label">{{ result.dryRun ? '预计新增' : '实际新增' }}</span>
            <strong class="mrr-stat-tile__value">{{ result.insertedRows }}</strong>
          </div>
          <div v-if="dataset !== 'patients'" class="summary-item mrr-stat-tile">
            <span class="mrr-stat-tile__label">{{ result.dryRun ? '预计' : '实际' }}{{ updateLabel }}</span>
            <strong class="mrr-stat-tile__value">{{ result.updatedRows }}</strong>
          </div>
          <div class="summary-item mrr-stat-tile">
            <span class="mrr-stat-tile__label">重复跳过</span>
            <strong class="mrr-stat-tile__value">{{ result.duplicateRows }}</strong>
          </div>
          <div class="summary-item mrr-stat-tile">
            <span class="mrr-stat-tile__label">错误行</span>
            <strong class="mrr-stat-tile__value" :class="{ 'mrr-stat-tile__value--danger': result.errorRows > 0 }">{{ result.errorRows }}</strong>
          </div>
        </div>

        <el-alert
          v-if="result.canImport"
          title="校验通过"
          type="success"
          show-icon
          :closable="false"
        >
          <template #default>
            {{ dataset === 'patients' ? '患者导入只新增记录，重复数据会跳过。' : '按业务主键处理已有记录，实际写入以正式结果为准。' }}
          </template>
        </el-alert>
        <el-alert
          v-else
          title="校验未通过"
          type="error"
          show-icon
          :closable="false"
        >
          <template #default>
            请根据错误行号修正源文件后重新上传。当前文件不会写入数据库。
          </template>
        </el-alert>

        <div v-if="result.errors.length" class="result-actions">
          <el-button :icon="Download" @click="downloadErrorReport">
            {{ errorReportLabel }}
          </el-button>
        </div>

        <el-table v-if="result.errors.length" :data="result.errors" max-height="280" border>
          <el-table-column prop="rowNumber" label="行号" width="80" />
          <el-table-column prop="field" label="字段" width="150" />
          <el-table-column prop="message" label="问题" min-width="280" show-overflow-tooltip />
          <el-table-column prop="value" label="原值（敏感值已脱敏）" min-width="190" show-overflow-tooltip />
        </el-table>
        <p v-if="result.errorsTruncated" class="truncated-tip">
          错误较多，页面与下载文件仅包含后端返回的前 200 条脱敏明细；请先修复当前错误后重新校验。
        </p>
      </section>
    </div>
  </MrrSectionCard>
</template>

<style scoped>
.dataset-card {
  min-width: 0;
}

.panel-content,
.result-section {
  display: grid;
  gap: var(--mrr-space-4);
}

.import-safety-tooltip {
  max-width: 300px;
  line-height: 1.5;
}

.import-safety-tooltip p {
  margin: var(--mrr-space-1) 0 0;
}

.action-row,
.result-actions {
  display: flex;
  gap: var(--mrr-space-3);
  justify-content: flex-end;
}

.result-summary {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  gap: var(--mrr-space-2);
}

.truncated-tip {
  margin: -4px 0 0;
  font-size: var(--mrr-font-size-xs);
  color: var(--el-color-warning);
}

@media (max-width: 1100px) {
  .result-summary {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}

@media (max-width: 760px) {
  .result-summary {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
