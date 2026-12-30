<script setup lang="ts">
import type { UploadFile, UploadFiles, UploadInstance, UploadRawFile, UploadUserFile } from 'element-plus'
import type { PatientImportResult } from '@/api/modules/patients'
import { ElMessage, genFileId } from 'element-plus'
import { Download, Upload as UploadFilled } from 'lucide-vue-next'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { importPatients } from '@/api/modules/patients'
import MrrDialog from '@/components/MrrDialog/index.vue'
import { useUserStore } from '@/store/modules/user'
import useAuth from '@/utils/composables/useAuth'
import { patientImportHint } from '@/utils/patient-source'

const props = defineProps<{
  modelValue: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  'imported': [result: PatientImportResult]
}>()

const requiredFields = [
  { name: 'bah', description: '病案号，必填，保留前导零' },
  { name: 'name', description: '患者姓名' },
  { name: 'idcard', description: '身份证号' },
  { name: 'ruyuan', description: '入院日期：YYYY-MM-DD' },
  { name: 'admissiontime', description: 'YYYY-MM-DD HH:mm[:ss]，已有入院日期可只填时分秒' },
  { name: 'department', description: '住院科室' },
  { name: 'bingqu', description: '病区，不能写成 binqu' },
  { name: 'chuangwei', description: '床位' },
  { name: 'sjh', description: '来源上架号，选填；保留前导零' },
]

const uploadRef = ref<UploadInstance>()
const fileList = ref<UploadUserFile[]>([])
const selectedFile = ref<File>()
const validationResult = ref<PatientImportResult>()
const validating = ref(false)
const importing = ref(false)

const user = useUserStore()
const { auth } = useAuth()
const available = computed(() => props.modelValue && auth('record:edit'))
let generation = 0
const dialogVisible = computed({
  get: () => available.value,
  set: value => emit('update:modelValue', value),
})

const sourceHint = computed(() => patientImportHint(validationResult.value?.patientWarnings))
const canCommit = computed(() => {
  const result = validationResult.value
  return available.value && !!selectedFile.value && !!result?.canImport && result.dryRun && result.errorRows === 0
})

function invalidate() {
  generation++
  validationResult.value = undefined
  validating.value = false
  importing.value = false
}

watch([available, () => user.sessionEpoch], () => {
  invalidate()
  uploadRef.value?.clearFiles()
  fileList.value = []
  selectedFile.value = undefined
}, { flush: 'sync' })
watch(selectedFile, invalidate, { flush: 'sync' })
onBeforeUnmount(() => { generation++ })

function handleFileChange(uploadFile: UploadFile, uploadFiles: UploadFiles) {
  selectedFile.value = uploadFile.raw
  fileList.value = uploadFiles.slice(-1)
}

function handleFileRemove() {
  selectedFile.value = undefined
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
    ElMessage.warning('请先选择患者数据文件')
    return
  }

  const version = generation
  validationResult.value = undefined
  validating.value = true
  try {
    const response = await importPatients(selectedFile.value, true)
    if (version !== generation || !available.value) { return }
    if (response.data?.dryRun !== true) {
      ElMessage.warning('校验回执不匹配，请重新校验')
      return
    }
    validationResult.value = response.data
    if (canCommit.value) {
      if (sourceHint.value) { ElMessage.warning('请核对来源信息后再确认导入') }
      else { ElMessage.success('文件校验通过，可以确认导入') }
    }
    else {
      ElMessage.warning('文件存在错误，请修正后重新上传')
    }
  }
  finally {
    if (version === generation) { validating.value = false }
  }
}

async function commitImport() {
  if (validating.value || importing.value || !selectedFile.value || !canCommit.value) {
    return
  }

  const version = generation
  validationResult.value = undefined
  importing.value = true
  try {
    const response = await importPatients(selectedFile.value, false)
    if (version !== generation || !available.value) { return }
    if (response.data?.dryRun !== false) {
      ElMessage.warning('未能确认导入结果，请核对后重新校验')
      return
    }
    validationResult.value = response.data
    if (response.data.canImport !== true || response.data.errorRows !== 0) {
      ElMessage.warning('正式导入未通过，请重新校验')
      return
    }
    ElMessage.success(`导入完成，新增 ${response.data.insertedRows} 条，跳过重复 ${response.data.duplicateRows} 条`)
    emit('imported', response.data)
    dialogVisible.value = false
  }
  finally {
    if (version === generation) { importing.value = false }
  }
}

function downloadTemplate() {
  const header = requiredFields.map(field => field.name).join(',')
  const blob = new Blob([`\uFEFF${header}\r\n`], { type: 'text/csv;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = '患者导入模板.csv'
  anchor.click()
  URL.revokeObjectURL(url)
}
</script>

<template>
  <MrrDialog
    v-model="dialogVisible"
    align-center
    title="导入患者数据"
    width="min(920px, 92vw)"
    destroy-on-close
    :close-on-click-overlay="!validating && !importing"
    :close-on-press-escape="!validating && !importing"
    :closable="!validating && !importing"
  >
    <div class="import-dialog">
      <el-alert
        title="系统会先校验文件，不会直接写入数据库"
        type="info"
        :closable="false"
        show-icon
      >
        <template #default>
          字段名必须与模板一致；文件内和数据库内的完全重复记录会被跳过；CSV 支持 UTF-8、UTF-16 和 GB18030 编码。
        </template>
      </el-alert>

      <section class="field-section">
        <div class="section-heading">
          <div>
            <h3>字段要求</h3>
            <p>原八个字段仍为必需表头，sjh 为可选列；brxh、id、keshicode、bingqucode 可保留但不入库。</p>
          </div>
          <el-button :icon="Download" @click="downloadTemplate">
            下载 CSV 模板
          </el-button>
        </div>
        <div class="mrr-field-grid">
          <div v-for="field in requiredFields" :key="field.name" class="mrr-field-item">
            <code>{{ field.name }}</code>
            <span>{{ field.description }}</span>
          </div>
        </div>
      </section>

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
          拖入患者文件，或<em>点击选择</em>
        </div>
        <template #tip>
          <div class="el-upload__tip">
            支持 CSV / XLSX / XLS，单个文件不超过 20 MB，最多 100,000 行。
          </div>
        </template>
      </el-upload>

      <section v-if="validationResult" class="result-section">
        <div class="result-summary mrr-stat-strip">
          <div class="summary-item mrr-stat-tile">
            <span class="mrr-stat-tile__label">文件编码</span>
            <strong class="mrr-stat-tile__value">{{ validationResult.encoding }}</strong>
          </div>
          <div class="summary-item mrr-stat-tile">
            <span class="mrr-stat-tile__label">数据行</span>
            <strong class="mrr-stat-tile__value">{{ validationResult.totalRows }}</strong>
          </div>
          <div class="summary-item mrr-stat-tile">
            <span class="mrr-stat-tile__label">有效唯一行</span>
            <strong class="mrr-stat-tile__value">{{ validationResult.validRows }}</strong>
          </div>
          <div class="summary-item mrr-stat-tile">
            <span class="mrr-stat-tile__label">重复行</span>
            <strong class="mrr-stat-tile__value">{{ validationResult.duplicateRows }}</strong>
          </div>
          <div class="summary-item mrr-stat-tile">
            <span class="mrr-stat-tile__label">错误行</span>
            <strong class="mrr-stat-tile__value" :class="{ 'mrr-stat-tile__value--danger': validationResult.errorRows > 0 }">{{ validationResult.errorRows }}</strong>
          </div>
        </div>

        <el-alert
          v-if="validationResult.canImport"
          :title="sourceHint || '校验通过'"
          :type="sourceHint ? 'warning' : 'success'"
          :closable="false"
          show-icon
        >
          <template #default>
            确认导入后，系统只写入不存在的记录；重复记录不会再次入库。
          </template>
        </el-alert>
        <el-alert
          v-else
          title="校验未通过"
          type="error"
          :closable="false"
          show-icon
        >
          <template #default>
            请根据下方错误修改源文件，然后重新选择文件并校验。存在任何格式错误时不会写入数据库。
            <div v-if="sourceHint">
              {{ sourceHint }}
            </div>
          </template>
        </el-alert>

        <el-table
          v-if="validationResult.errors.length"
          :data="validationResult.errors"
          max-height="260"
          border
        >
          <el-table-column prop="rowNumber" label="行号" width="80" />
          <el-table-column prop="field" label="字段" width="140" />
          <el-table-column prop="message" label="问题" min-width="260" />
          <el-table-column prop="value" label="原值（已脱敏）" min-width="180" show-overflow-tooltip />
        </el-table>
        <p v-if="validationResult.errorsTruncated" class="truncated-tip">
          错误较多，仅展示前 200 条。请先修复当前错误后重新校验。
        </p>
      </section>
    </div>

    <template #footer>
      <el-button :disabled="validating || importing" @click="dialogVisible = false">
        取消
      </el-button>
      <el-button type="primary" plain :loading="validating" :disabled="!selectedFile || importing" @click="validateFile">
        校验文件
      </el-button>
      <el-button type="primary" :loading="importing" :disabled="!canCommit || validating" @click="commitImport">
        确认导入
      </el-button>
    </template>
  </MrrDialog>
</template>

<style scoped>
.import-dialog {
  display: grid;
  gap: var(--mrr-space-4);
}

.field-section,
.result-section {
  display: grid;
  gap: var(--mrr-space-3);
}

.section-heading {
  display: flex;
  gap: 16px;
  align-items: center;
  justify-content: space-between;
}

.section-heading h3 {
  margin: 0;
  font-size: 16px;
}

.section-heading p {
  margin: var(--mrr-space-2) 0 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--el-text-color-secondary);
}

.result-summary {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: var(--mrr-space-3);
}

.truncated-tip {
  margin: -4px 0 0;
  font-size: 12px;
  color: var(--el-color-warning);
}

@media (max-width: 760px) {
  .section-heading {
    flex-direction: column;
  }

  .result-summary {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
