<script setup lang="ts">
import type { UploadFile, UploadFiles, UploadInstance, UploadRawFile, UploadUserFile } from 'element-plus'
import type { DataExchangeDataset, DataExchangeImportResult } from '@/api/modules/data-exchange'
import dayjs from 'dayjs'
import { ElMessage, genFileId } from 'element-plus'
import { Download, Upload as UploadFilled } from 'lucide-vue-next'
import { computed, onActivated, onBeforeUnmount, onDeactivated, ref, useTemplateRef, watch } from 'vue'
import {
  downloadDataExchangeTemplate,
  importDataExchangeFile,
} from '@/api/modules/data-exchange'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import { useLayoutWidth } from '@/composables/useLayoutWidth'
import { useUserStore } from '@/store/modules/user'
import { actionDialog } from '@/ui/components/ActionDialog'
import useAuth from '@/utils/composables/useAuth'
import { createCsvBlob, downloadBlob, downloadResponseBlob } from '@/utils/file-download'
import { patientImportHint } from '@/utils/patient-source'
import { getRequestErrorMessage } from '@/utils/request-error-message'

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
  writeUnconfirmed: []
}>()

const uploadRef = ref<UploadInstance>()
const fileList = ref<UploadUserFile[]>([])
const selectedFile = ref<File>()
const result = ref<DataExchangeImportResult>()
const fileIssue = ref('')
const importPanel = ref<HTMLElement>()
const panelWidth = useLayoutWidth(importPanel)
const actions = useTemplateRef<HTMLElement>('actions')
const feedback = useTemplateRef<HTMLElement>('feedback')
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
const unconfirmedMessage = '未能确认导入结果，请核对数据后再操作'

// 回执也决定是否允许正式写入。旧服务可缺少展示字段，但不能忽略错误或混用两次请求。
function validReceipt(receipt: DataExchangeImportResult | undefined, dryRun: boolean): receipt is DataExchangeImportResult {
  if (!receipt || receipt.dataset !== datasetCodes[props.dataset] || receipt.dryRun !== dryRun) { return false }
  const { validRows, insertedRows, updatedRows, duplicateRows, errorRows, totalRows, errors, errorsTruncated } = receipt
  const counts = [validRows, insertedRows, updatedRows, duplicateRows, errorRows]
  if (totalRows !== undefined) { counts.push(totalRows) }
  if (!counts.every(value => Number.isSafeInteger(value) && value >= 0)
    || (errorsTruncated !== undefined && typeof errorsTruncated !== 'boolean')
    || !Array.isArray(errors)) { return false }
  if (receipt.canImport === true) {
    return errorRows === 0 && !errors.length && !errorsTruncated
      && (totalRows === undefined || validRows <= totalRows) && insertedRows + updatedRows <= validRows
  }
  return receipt.canImport === false && errorRows > 0 && errors.length > 0 && !insertedRows && !updatedRows
    && errors.every(item => item && Number.isSafeInteger(item.rowNumber) && item.rowNumber > 0
      && typeof item.message === 'string' && typeof item.field === 'string' && typeof item.value === 'string')
}

// 新旧服务可能交替响应。只有本次回执明确提供了变化数时才显示，不能把缺失当作零。
function statisticsCounts(receipt: DataExchangeImportResult) {
  const { matchedRows, changedRows } = receipt
  if (receipt.dataset === 'MR_STATISTICS' && matchedRows === receipt.updatedRows
    && changedRows != null && Number.isSafeInteger(changedRows) && changedRows >= 0 && changedRows <= matchedRows) {
    return { matchedRows, changedRows }
  }
}
const statistics = computed(() => result.value && statisticsCounts(result.value))

function updateSummary(receipt: DataExchangeImportResult) {
  const counts = statisticsCounts(receipt)
  if (counts) {
    return `匹配已有 ${counts.matchedRows} 条，其中${receipt.dryRun ? '预计' : '实际'}变化 ${counts.changedRows} 条`
  }
  const label = receipt.dataset === 'MR_STATISTICS' ? '匹配已有（含未变化）' : '更新'
  return `${label} ${receipt.updatedRows} 条`
}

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

const sourceHint = computed(() => patientImportHint(result.value?.patientWarnings))
const canCommit = computed(() => {
  return available.value && !!selectedFile.value && selectedFile.value === validatedFile.value
    && result.value?.canImport === true
    && result.value.dryRun
    && result.value.errorRows === 0
})

// 只在操作者仍停留在按钮附近时露出新回执，保留当前焦点和主动离开的滚动位置。
watch([fileIssue, result], () => {
  if (!available.value || !actions.value || !feedback.value) { return }
  const bounds = actions.value.getBoundingClientRect()
  if (bounds.bottom > 0 && bounds.top < window.innerHeight) {
    feedback.value.scrollIntoView({ block: 'nearest', inline: 'nearest' })
  }
}, { flush: 'post' })

const errorReportLabel = computed(() => {
  return result.value?.errorsTruncated ? '下载当前错误明细' : '下载错误报告'
})

function resetResult() {
  validatedFile.value = undefined
  result.value = undefined
  fileIssue.value = ''
}

function markUnconfirmed() {
  fileIssue.value = unconfirmedMessage
  emit('writeUnconfirmed')
}

// 文件级拒绝有明确的修正提示。写入失联则提示先核对，不能断言没有写入。
function reportFileIssue(error: unknown, version: number, writing = false) {
  const current = version === generation && available.value
  if (error instanceof Error && 'code' in error && error.code === 400) {
    if (current) { fileIssue.value = getRequestErrorMessage(error) }
    return
  }
  if (writing && current) { markUnconfirmed() }
  throw error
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
    if (!validReceipt(response.data, true)) {
      fileIssue.value = '校验回执不匹配，请重新校验'
      ElMessage.warning(fileIssue.value)
      return
    }
    validatedFile.value = file
    result.value = response.data
    if (canCommit.value) {
      if (sourceHint.value) { ElMessage.warning('请核对来源信息后再确认导入') }
      else { ElMessage.success('文件校验通过，可以确认导入') }
    }
    else {
      ElMessage.warning('文件存在错误，请修正后重新上传')
    }
  }
  catch (error) { reportFileIssue(error, version) }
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
    : `预计新增 ${checked.insertedRows} 条、${updateSummary(checked)}`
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
    if (!validReceipt(response.data, false)) {
      markUnconfirmed()
      ElMessage.warning(fileIssue.value)
      return
    }
    result.value = response.data
    if (!response.data.canImport || response.data.errorRows > 0) {
      ElMessage.warning('正式导入前的再次校验未通过，本次未写入数据库')
      return
    }
    const updates = dataset === 'patients' ? '' : `，${updateSummary(response.data)}`
    ElMessage.success(`导入完成：新增 ${response.data.insertedRows} 条${updates}，跳过重复 ${response.data.duplicateRows} 条`)
    emit('imported', response.data)
  }
  catch (error) { reportFileIssue(error, version, true) }
  finally {
    importing.value = false
  }
}

async function downloadTemplate() {
  if (!available.value || downloadingTemplate.value) { return }
  const dataset = props.dataset
  const epoch = user.sessionEpoch
  downloadingTemplate.value = true
  try {
    const response = await downloadDataExchangeTemplate(dataset)
    if (!available.value || epoch !== user.sessionEpoch || props.dataset !== dataset) { return }
    downloadResponseBlob(response, `${dataset}-template.csv`)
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
  downloadBlob(report, `${props.dataset}-validation-errors-${dayjs().format('YYYY-MM-DD')}.csv`)
}
</script>

<template>
  <MrrSectionCard class="dataset-card" :title="dataset === 'scan' ? '小批量导入' : '数据导入'" :description="description">
    <template #actions>
      <el-button :icon="Download" :loading="downloadingTemplate" @click="downloadTemplate">
        下载模板
      </el-button>
    </template>

    <div ref="importPanel" class="panel-content" :class="{ 'panel-content--paired': panelWidth >= 1024 }">
      <div class="mrr-field-grid" :class="{ 'statistics-fields': dataset === 'statistics' }">
        <div v-for="field in fields" :key="field.name" class="mrr-field-item">
          <code>{{ field.name }}</code>
          <span>{{ field.description }}</span>
        </div>
      </div>

      <div class="import-file">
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
              <p class="import-safety">
                <strong>先校验，后写入。</strong>表头必须与模板一致。CSV 空字段请保留分隔符。存在格式或关联错误时，本次文件不会写入数据库。
              </p>
              <p v-if="dataset === 'scan'" class="import-safety">
                导入命中停用或状态未知的同路径记录时，整批暂停。
              </p>
              <p class="import-safety">
                Excel 中的编号请对照原始资料按文本录入，保留前导零和完整位数。
              </p>
            </div>
          </template>
        </el-upload>

        <div ref="actions" class="action-row">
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
      </div>

      <div v-if="fileIssue || result" ref="feedback" class="import-feedback">
        <el-alert v-if="fileIssue" :title="fileIssue" type="error" show-icon :closable="false" />
        <el-alert
          v-else-if="result && result.canImport && result.errorRows === 0"
          :title="result.dryRun ? (sourceHint || '校验通过') : '导入完成'"
          :type="sourceHint ? 'warning' : 'success'"
          show-icon
          :closable="false"
        >
          <template #default>
            <template v-if="result.dryRun">
              {{ dataset === 'patients' ? '患者导入只新增记录，重复数据会跳过。' : '按业务主键处理已有记录，实际写入以正式结果为准。' }}
            </template>
            <template v-else>
              {{ sourceHint || '下方为本次写入结果。再次导入前请重新校验文件。' }}
            </template>
          </template>
        </el-alert>
        <el-alert
          v-else-if="result"
          :title="result.errors.length ? `校验未通过 · 第 ${result.errors[0].rowNumber} 行` : '校验未通过'"
          type="error"
          show-icon
          :closable="false"
        >
          <template #default>
            <span v-if="result.errors.length" class="first-problem">{{ result.errors[0].message }}</span>
            未写入数据，请修正后重新上传。
            <span v-if="sourceHint" class="first-problem">{{ sourceHint }}</span>
          </template>
        </el-alert>
      </div>

      <section v-if="result" class="result-section">
        <div class="result-summary mrr-stat-strip" :class="{ 'result-summary--statistics': statistics }">
          <div class="summary-item mrr-stat-tile">
            <span class="mrr-stat-tile__label">文件编码</span>
            <strong class="mrr-stat-tile__value">{{ result.encoding || '—' }}</strong>
          </div>
          <div class="summary-item mrr-stat-tile">
            <span class="mrr-stat-tile__label">数据行</span>
            <strong class="mrr-stat-tile__value">{{ result.totalRows ?? '—' }}</strong>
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
            <span class="mrr-stat-tile__label">{{ result.dryRun ? '预计' : '实际' }}{{ dataset === 'statistics' ? '匹配' : '更新' }}</span>
            <strong class="mrr-stat-tile__value">{{ statistics?.matchedRows ?? result.updatedRows }}</strong>
          </div>
          <div v-if="statistics" class="summary-item mrr-stat-tile">
            <span class="mrr-stat-tile__label">{{ result.dryRun ? '预计变化' : '实际变化' }}</span>
            <strong class="mrr-stat-tile__value">{{ statistics.changedRows }}</strong>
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
.import-file,
.result-section {
  display: grid;
  gap: var(--mrr-space-4);
  min-width: 0;
}

.panel-content--paired {
  grid-template-columns: minmax(0, 1fr) clamp(400px, 38%, 660px);
  align-items: start;
}

.panel-content--paired .mrr-field-grid {
  --mrr-field-name-width: 15ch;
}

/* 统计模板的 inpatientdepartment 是连续的 19 个等宽字符。 */
@media (min-width: 960px) {
  .panel-content .statistics-fields {
    --mrr-field-name-width: 19ch;
  }
}

.import-feedback,
.result-section {
  grid-column: 1 / -1;
  min-width: 0;
}

.import-feedback {
  scroll-margin-bottom: calc(2 * var(--mrr-space-8));
}

/* 文件级拒绝没有后续表格，在页面末尾同样为回到顶部按钮留出空位。 */
.import-feedback:last-child {
  margin-bottom: var(--mrr-space-8);
}

.first-problem {
  display: block;
  font-weight: 600;
  text-wrap: balance;
  overflow-wrap: anywhere;
}

.import-safety {
  margin: var(--mrr-space-1) 0 0;
  color: var(--mrr-muted-foreground);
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

.result-summary--statistics {
  grid-template-columns: repeat(8, minmax(0, 1fr));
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

  .result-summary > :last-child:nth-child(odd) {
    grid-column: 1 / -1;
  }
}
</style>
