<script setup lang="ts">
import type {
  ArchiveBoxExchangeFilters,
  ArchiveExchangeFilters,
  DataExchangeDataset,
  DataExchangeExportDataset,
  PatientExchangeFilters,
  ScanExchangeFilters,
  StatisticsExchangeFilters,
} from '@/api/modules/data-exchange'
import dayjs from 'dayjs'
import { ElMessage } from 'element-plus'
import { Download } from 'lucide-vue-next'
import { computed, onBeforeUnmount, onDeactivated, reactive, ref, useId, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { exportDataExchangeCsv } from '@/api/modules/data-exchange'
import MrrFilterActionButton from '@/components/MrrFilterActionButton/index.vue'
import MrrFilterDateRange from '@/components/MrrFilterBar/FilterDateRange.vue'
import MrrInfoTip from '@/components/MrrInfoTip/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import MrrSegmentedTabs from '@/components/MrrSegmentedTabs/index.vue'
import { useUserStore } from '@/store/modules/user'
import { statusOptions } from '@/utils/archive-box-status'
import useAuth from '@/utils/composables/useAuth'
import { downloadBlob } from '@/utils/file-download'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import DatasetImportPanel from './components/DatasetImportPanel.vue'
import ExchangeFilterInput from './components/ExchangeFilterInput.vue'
import VolumeReceipt from './components/VolumeReceipt.vue'
import { readDatasetVolume, readScanVolume } from './scan-volume'

defineOptions({ name: 'DataExchangePage' })

type ExchangeTab = DataExchangeDataset | 'archives'

const route = useRoute()
const router = useRouter()
const { auth } = useAuth()
const canImport = computed(() => auth('record:edit'))
const canReadRecords = computed(() => auth('record:read'))
const canReadStatistics = computed(() => auth('statistics:read'))
const activeTab = ref<ExchangeTab>(normalizeTab(route.query.dataset))

const pageDescription = computed(() => {
  if (activeTab.value === 'archives') { return '病案主档仅供导出核对。' }
  return canImport.value ? '按条件导出 CSV，校验后导入。' : '当前账号仅支持按权限导出数据。'
})

/* 数据集切换使用分段页签；选项顺序与后端支持的数据集保持一致。 */
const datasetTabs: { label: string, value: ExchangeTab }[] = [
  { label: '患者信息', value: 'patients' },
  { label: '统计数据', value: 'statistics' },
  { label: '病案主档', value: 'archives' },
  { label: '档案装箱', value: 'archive-boxes' },
  { label: '扫描记录', value: 'scan' },
]
const exporting = ref<Partial<Record<ExchangeTab, boolean>>>({})

const patientFilters = reactive<PatientExchangeFilters>({ keyword: '' })
const statisticsFilters = reactive<StatisticsExchangeFilters>({
  keyword: '',
  bah: '',
  sjh: '',
  type: '',
  startDate: '',
  endDate: '',
})
const statisticsDateRange = ref<string[] | null>([])
const archiveFilters = reactive<ArchiveExchangeFilters>({
  keyword: '',
  bah: '',
  sjh: '',
  patientId: '',
  type: '',
  startDate: '',
  endDate: '',
})
const archiveDateRange = ref<string[] | null>([])
const archiveBoxFilters = reactive<ArchiveBoxExchangeFilters>({
  keyword: '',
  bah: '',
  sjh: '',
  boxNo: '',
  status: '',
})
const afterIdInput = useId()
const imageTypeInput = useId()
const scanFilters = reactive<ScanExchangeFilters>({
  bah: '',
  sjh: '',
  brxh: '',
  folder: '',
  filename: '',
  btype: undefined,
  afterId: undefined,
})

const patientFields = [
  { name: 'bah', description: '病案号，必填；保留当前系统编号规则' },
  { name: 'name', description: '患者姓名' },
  { name: 'idcard', description: '身份证号，错误明细自动脱敏' },
  { name: 'ruyuan', description: '入院日期：YYYY-MM-DD' },
  { name: 'admissiontime', description: 'YYYY-MM-DD HH:mm[:ss]，已有入院日期可只填时分秒' },
  { name: 'department', description: '住院科室' },
  { name: 'bingqu', description: '病区，不能写成旧字段 binqu' },
  { name: 'chuangwei', description: '床位' },
  { name: 'sjh', description: '来源上架号，选填；保留前导零，不自动关联' },
]

const statisticsFields = [
  { name: 'bah', description: '病案号；与 sjh 不能同时为空' },
  { name: 'cid', description: '扫描设备 ID' },
  { name: 'openerno', description: '负责人或操作人编号' },
  { name: 'date', description: '归档日期：YYYY-MM-DD' },
  { name: 'type', description: '病案类型；空值按未扫描处理' },
  { name: 'pages', description: '非负整数页数' },
  { name: 'sjh', description: '上架号；非空时作为更新依据' },
  { name: 'patientname', description: '患者姓名' },
  { name: 'inpatientdepartment', description: '住院科室' },
  { name: 'patientid', description: '患者 ID，错误明细自动脱敏' },
  { name: 'dischargedate', description: '出院日期：YYYY-MM-DD' },
]

const archiveFields = [
  { name: 'id', description: '稳定病案主键，仅由系统生成' },
  { name: 'sjh', description: '上架号，非空值唯一' },
  { name: 'bah', description: '病案号，可能因历史规则重复' },
  { name: 'patient_id', description: '历史统计登记患者编号（兼容副本）' },
  { name: 'patient_name', description: '历史登记姓名（兼容副本）' },
  { name: 'inpatient_department', description: '历史登记科室（兼容副本）' },
  { name: 'device_id', description: '登记设备编号（兼容副本）' },
  { name: 'operator_no', description: '登记操作员编号（兼容副本）' },
  { name: 'archive_date', description: '登记归档日期（兼容副本）' },
  { name: 'discharge_date', description: '登记出院日期（兼容副本）' },
  { name: 'archive_type', description: '登记病案类型（兼容副本）' },
  { name: 'page_count', description: '登记页数（兼容副本，非实测影像数）' },
  { name: 'source_statistics_id', description: '历史回填锚点，非已确认统计来源' },
]

const archiveBoxFields = [
  { name: 'bah', description: '病案号；高位病案必须提供 sjh' },
  { name: 'sjh', description: '上架号；优先用于关联病案主档' },
  { name: 'box_no', description: '实际箱号；MISSING 状态可为空' },
  { name: 'expected_box_no', description: '预期箱号' },
  { name: 'status', description: 'NORMAL / MISSING / MISPLACED / CONFLICT / OTHER' },
  { name: 'remark', description: '异常说明或备注' },
]

const scanFields = [
  { name: 'sjh', description: '上架号；非空时可创建最小病案主档' },
  { name: 'bah', description: '病案号；与 sjh 不能同时为空' },
  { name: 'brxh', description: '病人序号' },
  { name: 'folder', description: '原始图片目录，必填' },
  { name: 'filename', description: '图片文件名，必填' },
  { name: 'btype', description: '图片类型 0～15。新增留空按 0 处理，已有记录留空保留原类型' },
  { name: 'filesize', description: '文件字节数，已有记录留空保留原值。迁移中、已迁移或已有校验依据时不可改写' },
]

watch(() => route.query.dataset, (value) => {
  const next = normalizeTab(value)
  if (next !== activeTab.value) {
    activeTab.value = next
  }
})

watch(activeTab, (value) => {
  if (route.query.dataset === value) {
    return
  }
  void router.replace({ query: { ...route.query, dataset: value } })
})

function normalizeTab(value: unknown): ExchangeTab {
  const supported: ExchangeTab[] = ['patients', 'statistics', 'archives', 'archive-boxes', 'scan']
  const normalized = Array.isArray(value) ? value[0] : value
  return supported.includes(normalized as ExchangeTab) ? normalized as ExchangeTab : 'patients'
}

function datasetTabLabel(value: ExchangeTab) {
  return datasetTabs.find(tab => tab.value === value)?.label ?? value
}

function selectDatasetTab(value: string | number) {
  const next = normalizeTab(value)
  if (next !== activeTab.value) { activeTab.value = next }
}

function compactParams(source: Record<string, unknown>) {
  return Object.fromEntries(
    Object.entries(source)
      .map(([key, value]) => [key, typeof value === 'string' ? value.trim() : value])
      .filter(([, value]) => value !== undefined && value !== null && value !== ''),
  ) as Record<string, string | number | undefined>
}

const user = useUserStore()
const volume = ref<{ count: number, next?: number | string } | null>()
let pending: AbortController | undefined
function resetVolume() {
  pending?.abort()
  pending = undefined
  exporting.value = {}
  volume.value = undefined
}
function clearRecordFilters() {
  resetPatientFilters()
  resetArchiveFilters()
  resetArchiveBoxFilters()
  resetScanFilters()
}
watch([() => exportParams(activeTab.value), activeTab], resetVolume, { flush: 'sync', deep: true })
watch(() => user.sessionEpoch, () => {
  resetVolume()
  clearRecordFilters()
  resetStatisticsFilters()
}, { flush: 'sync' })
watch(canReadRecords, (allowed) => {
  if (allowed) { return }
  if (activeTab.value !== 'statistics') { resetVolume() }
  clearRecordFilters()
}, { flush: 'sync' })
watch(canReadStatistics, (allowed) => {
  if (allowed) { return }
  if (activeTab.value === 'statistics') { resetVolume() }
  resetStatisticsFilters()
}, { flush: 'sync' })
onDeactivated(resetVolume)
onBeforeUnmount(resetVolume)

const files: Record<DataExchangeExportDataset, string> = {
  'patients': 'mr_patient',
  'statistics': 'mr_statistics',
  'archives': 'mr_archive',
  'archive-boxes': 'mr_archive_box_record',
  'scan': 'mr_scan',
}

function exportParams(tab: ExchangeTab) {
  switch (tab) {
    case 'patients': return patientFilters
    case 'archive-boxes': return archiveBoxFilters
    case 'scan': return scanFilters
    case 'statistics': return { ...statisticsFilters, startDate: statisticsDateRange.value?.[0], endDate: statisticsDateRange.value?.[1] }
    case 'archives': return { ...archiveFilters, startDate: archiveDateRange.value?.[0], endDate: archiveDateRange.value?.[1] }
  }
}

const canExport = computed(() => activeTab.value === 'statistics' ? canReadStatistics.value : canReadRecords.value)
async function exportDataset(tab: ExchangeTab, next = false) {
  if (exporting.value[tab] || activeTab.value !== tab || !canExport.value) { return }
  const cursor = next ? volume.value?.next : tab === 'scan' ? scanFilters.afterId : undefined
  if (next && !cursor) { return }
  if (!user.sharedSessionIsCurrent()) { return }
  const controller = new AbortController()
  pending = controller
  const current = () => pending === controller && canExport.value && user.sharedSessionIsCurrent()
  exporting.value[tab] = true
  try {
    const response = await exportDataExchangeCsv(tab, compactParams({ ...exportParams(tab), afterId: cursor }), controller.signal)
    if (!current()) { return }
    const receipt = tab === 'scan'
      ? await readScanVolume(response.data, response.headers, cursor == null ? undefined : Number(cursor))
      : await readDatasetVolume(tab, response.data, response.headers, cursor?.toString())
    if (!current()) { return }
    const suffix = cursor ? `-after-${cursor}` : ''
    downloadBlob(response.data, `${files[tab]}-${dayjs().format('YYYY-MM-DD')}${suffix}.csv`)
    volume.value = receipt
  }
  catch (error) {
    if (!current()) { return }
    if (isSessionAccessDenied(error)) {
      resetVolume()
      if (tab === 'statistics') { resetStatisticsFilters() }
      else { clearRecordFilters() }
      ElMessage.error('导出权限不足，请重新验证')
    }
    else { ElMessage.error('导出失败或分卷信息不完整，未推进游标，请重试') }
  }
  finally {
    if (pending === controller) {
      pending = undefined
      exporting.value[tab] = false
    }
  }
}

function exportScans(next = false) {
  return exportDataset('scan', next)
}

function resetPatientFilters() {
  patientFilters.keyword = ''
}

function resetStatisticsFilters() {
  Object.assign(statisticsFilters, {
    keyword: '',
    bah: '',
    sjh: '',
    type: '',
    startDate: '',
    endDate: '',
  })
  statisticsDateRange.value = []
}

function resetArchiveFilters() {
  Object.assign(archiveFilters, {
    keyword: '',
    bah: '',
    sjh: '',
    patientId: '',
    type: '',
    startDate: '',
    endDate: '',
  })
  archiveDateRange.value = []
}

function resetArchiveBoxFilters() {
  Object.assign(archiveBoxFilters, {
    keyword: '',
    bah: '',
    sjh: '',
    boxNo: '',
    status: '',
  })
}

function resetScanFilters() {
  if (activeTab.value === 'scan') { resetVolume() }
  Object.assign(scanFilters, {
    bah: '',
    sjh: '',
    brxh: '',
    folder: '',
    filename: '',
    btype: undefined,
    afterId: undefined,
  })
}
</script>

<template>
  <MrrPageShell class="data-exchange-page mrr-page-shell--header-tabs">
    <MrrPageHeader
      title="数据导入导出"
      :description="pageDescription"
    >
      <template #badge>
        <MrrInfoTip label="数据交换说明" placement="bottom">
          系统只开放预定义数据集，不接受任意表名、SQL 或服务器路径。<br>
          <span v-if="canImport">统计、装箱和扫描导入时，低位病案号与数字上架号去除前导零后须一致。患者登记其余字段相同但一方缺少上架号时，整批暂停，请核实来源。<br></span>
          <span v-if="!canImport">当前账号只有读取权限。可以按权限导出数据；正式导入患者、统计、装箱和扫描记录需要 record:edit 权限。<br></span>
          导出采用受控行数上限：所有条件导出单次最多返回 100,000 行。可使用服务端游标导出下一卷。每卷独立查询，数据变动后请重新核对。
        </MrrInfoTip>
      </template>
    </MrrPageHeader>

    <MrrSegmentedTabs :model-value="activeTab" label="数据集切换" class="dataset-tabs" @update:model-value="selectDatasetTab">
      <el-tab-pane name="patients" :label="datasetTabLabel('patients')">
        <div class="tab-content">
          <MrrSectionCard title="条件导出" description="导出字段与患者导入模板保持一致，可在本页面重新校验和导入。">
            <MrrFilterBar embedded :focus-ring="false">
              <ExchangeFilterInput v-model="patientFilters.keyword" label="病案号 / 姓名 / 身份证号 / 科室" search-placeholder="病案号/姓名/证件号/科室/病区/床位" />
              <template #actions>
                <MrrFilterActionButton action="reset" @click="resetPatientFilters">
                  重置
                </MrrFilterActionButton>
              </template>
              <template #business>
                <el-button
                  type="primary"
                  plain
                  :icon="Download"
                  :loading="exporting.patients"
                  :disabled="!canReadRecords"
                  @click="exportDataset('patients')"
                >
                  导出 CSV
                </el-button>
              </template>
            </MrrFilterBar>
            <VolumeReceipt v-if="activeTab === 'patients' && volume !== undefined" :receipt="volume" :disabled="!!exporting[activeTab] || !canExport" @next="exportDataset(activeTab, true)" />
          </MrrSectionCard>

          <DatasetImportPanel
            v-if="canImport"
            dataset="patients"
            :active="activeTab === 'patients'"
            title="患者数据导入"
            description="系统会跳过文件内完全重复的行，以及与数据库已有记录完全重复的行。"
            :fields="patientFields"
            max-file-size="单文件不超过 20 MB"
            @imported="resetVolume"
            @write-unconfirmed="resetVolume"
          />
          <MrrSectionCard v-else title="患者数据字段" description="当前账号只能导出；以下为导出文件包含的字段。">
            <div class="mrr-field-grid">
              <div v-for="field in patientFields" :key="field.name" class="mrr-field-item">
                <code>{{ field.name }}</code><span>{{ field.description }}</span>
              </div>
            </div>
          </MrrSectionCard>
        </div>
      </el-tab-pane>

      <el-tab-pane name="statistics" :label="datasetTabLabel('statistics')">
        <div class="tab-content">
          <MrrSectionCard title="条件导出">
            <MrrFilterBar embedded :focus-ring="false">
              <ExchangeFilterInput v-model="statisticsFilters.bah" label="病案号" />
              <ExchangeFilterInput v-model="statisticsFilters.sjh" label="上架号" />
              <ExchangeFilterInput v-model="statisticsFilters.type" label="病案类型" />
              <ExchangeFilterInput v-model="statisticsFilters.keyword" label="患者、科室、设备或负责人" search-placeholder="患者、科室、设备或负责人" />
              <MrrFilterDateRange v-model="statisticsDateRange" label="日期" />
              <template #actions>
                <MrrFilterActionButton action="reset" @click="resetStatisticsFilters">
                  重置
                </MrrFilterActionButton>
              </template>
              <template #business>
                <el-button
                  type="primary"
                  plain
                  :icon="Download"
                  :loading="exporting.statistics"
                  :disabled="!canReadStatistics"
                  @click="exportDataset('statistics')"
                >
                  导出 CSV
                </el-button>
              </template>
            </MrrFilterBar>
            <VolumeReceipt v-if="activeTab === 'statistics' && volume !== undefined" :receipt="volume" :disabled="!!exporting[activeTab] || !canExport" @next="exportDataset(activeTab, true)" />
          </MrrSectionCard>

          <DatasetImportPanel
            v-if="canImport"
            dataset="statistics"
            :active="activeTab === 'statistics'"
            title="统计数据导入"
            description="按上架号匹配已有登记，只更新内容有变化的行。无上架号的记录按完整业务字段去重。新增和更新会触发主档同步。"
            :fields="statisticsFields"
            max-file-size="单文件不超过 50 MB"
            @imported="resetVolume"
            @write-unconfirmed="resetVolume"
          />
        </div>
      </el-tab-pane>

      <el-tab-pane name="archives" :label="datasetTabLabel('archives')">
        <div class="tab-content">
          <MrrSectionCard title="条件导出">
            <template #title-suffix>
              <MrrInfoTip label="病案主档导出说明">
                用于审计、核对和迁移前检查，不作为直接回写模板。病案主档只允许导出。导出保留 mr_archive 的历史兼容属性及回填锚点，不表示已经确认的整行统计来源或当前住院事实。禁止直接导入，以免绕过触发器、破坏 archive_id 关联或制造重复上架号。
              </MrrInfoTip>
            </template>
            <MrrFilterBar embedded :focus-ring="false">
              <ExchangeFilterInput v-model="archiveFilters.bah" label="病案号" />
              <ExchangeFilterInput v-model="archiveFilters.sjh" label="上架号" />
              <ExchangeFilterInput v-model="archiveFilters.patientId" label="患者 ID" />
              <ExchangeFilterInput v-model="archiveFilters.type" label="病案类型" />
              <ExchangeFilterInput v-model="archiveFilters.keyword" label="患者姓名 / 科室 / 设备 / 操作人" search-placeholder="患者姓名 / 科室 / 设备 / 操作人" />
              <MrrFilterDateRange v-model="archiveDateRange" label="日期" />
              <template #actions>
                <MrrFilterActionButton action="reset" @click="resetArchiveFilters">
                  重置
                </MrrFilterActionButton>
              </template>
              <template #business>
                <el-button
                  type="primary"
                  plain
                  :icon="Download"
                  :loading="exporting.archives"
                  :disabled="!canReadRecords"
                  @click="exportDataset('archives')"
                >
                  导出 CSV
                </el-button>
              </template>
            </MrrFilterBar>
            <VolumeReceipt v-if="activeTab === 'archives' && volume !== undefined" :receipt="volume" :disabled="!!exporting[activeTab] || !canExport" @next="exportDataset(activeTab, true)" />
          </MrrSectionCard>

          <MrrSectionCard title="病案主档导出字段" description="导出文件包含以下字段，仅用于核对，不作为导入模板。">
            <div class="mrr-field-grid archive-fields">
              <div v-for="field in archiveFields" :key="field.name" class="mrr-field-item">
                <code>{{ field.name }}</code><span>{{ field.description }}</span>
              </div>
            </div>
          </MrrSectionCard>
        </div>
      </el-tab-pane>

      <el-tab-pane name="archive-boxes" :label="datasetTabLabel('archive-boxes')">
        <div class="tab-content">
          <MrrSectionCard title="条件导出">
            <MrrFilterBar embedded :focus-ring="false">
              <ExchangeFilterInput v-model="archiveBoxFilters.bah" label="病案号" />
              <ExchangeFilterInput v-model="archiveBoxFilters.sjh" label="上架号" />
              <ExchangeFilterInput v-model="archiveBoxFilters.boxNo" label="箱号" />
              <!--
            标签说明这是什么条件，placeholder 只补充格式或示例（DESIGN.md §4.3）。
            下拉选中后占位文字会消失，必须有常驻标签；aria-label 也应是字段名而不是占位文案。
          -->
              <el-select id="archive-box-filters-status" v-model="archiveBoxFilters.status" class="mrr-single-select" clearable placeholder="" aria-label="状态">
                <template #prefix>
                  <label for="archive-box-filters-status" class="mrr-filter-prefix">状态</label>
                </template>
                <el-option v-for="item in statusOptions" :key="item.value" :label="item.label" :value="item.value" />
              </el-select>
              <ExchangeFilterInput v-model="archiveBoxFilters.keyword" label="综合关键字" search-placeholder="编号、箱号、状态或备注" />
              <template #actions>
                <MrrFilterActionButton action="reset" @click="resetArchiveBoxFilters">
                  重置
                </MrrFilterActionButton>
              </template>
              <template #business>
                <el-button
                  type="primary"
                  plain
                  :icon="Download"
                  :loading="exporting['archive-boxes']"
                  :disabled="!canReadRecords"
                  @click="exportDataset('archive-boxes')"
                >
                  导出 CSV
                </el-button>
              </template>
            </MrrFilterBar>
            <VolumeReceipt v-if="activeTab === 'archive-boxes' && volume !== undefined" :receipt="volume" :disabled="!!exporting[activeTab] || !canExport" @next="exportDataset(activeTab, true)" />
          </MrrSectionCard>

          <DatasetImportPanel
            v-if="canImport"
            dataset="archive-boxes"
            :active="activeTab === 'archive-boxes'"
            title="档案装箱导入"
            description="导入前解析稳定 archive_id；无法唯一关联病案主档或同一病案存在冲突时整批拒绝。"
            :fields="archiveBoxFields"
            max-file-size="单文件不超过 20 MB"
            @imported="resetVolume"
            @write-unconfirmed="resetVolume"
          />
        </div>
      </el-tab-pane>

      <el-tab-pane name="scan" :label="datasetTabLabel('scan')">
        <div class="tab-content">
          <MrrSectionCard title="条件导出">
            <template #title-suffix>
              <MrrInfoTip label="扫描记录导出说明" content="按 ID 升序导出，每卷最多 100,000 行。各卷独立查询，数据有变动时请重新核对。" />
            </template>
            <p class="scan-export-notice">
              仅导出有效扫描记录，排除停用及状态未知记录。CSV 不含状态、页码和病案关联，不能用于恢复。
            </p>
            <MrrFilterBar embedded :focus-ring="false">
              <el-input-number
                :id="afterIdInput"
                v-model="scanFilters.afterId"
                class="mrr-filter-field--option scan-start"
                :min="0"
                controls-position="right"
                aria-label="起始 ID（不含）"
              >
                <template #prefix>
                  <label :for="afterIdInput" class="mrr-filter-prefix">起始 ID（不含）</label>
                </template>
              </el-input-number>
              <ExchangeFilterInput v-model="scanFilters.bah" label="病案号" />
              <ExchangeFilterInput v-model="scanFilters.sjh" label="上架号" />
              <ExchangeFilterInput v-model="scanFilters.brxh" label="病人序号" />
              <ExchangeFilterInput v-model="scanFilters.folder" label="目录" />
              <ExchangeFilterInput v-model="scanFilters.filename" label="文件名" />
              <el-input-number
                :id="imageTypeInput"
                v-model="scanFilters.btype"
                class="mrr-filter-field--option scan-type"
                :min="0"
                :max="15"
                controls-position="right"
                aria-label="图片类型"
              >
                <template #prefix>
                  <label :for="imageTypeInput" class="mrr-filter-prefix">图片类型</label>
                </template>
              </el-input-number>
              <template #actions>
                <MrrFilterActionButton action="reset" @click="resetScanFilters">
                  重置
                </MrrFilterActionButton>
              </template>
              <template #business>
                <el-button
                  type="primary"
                  plain
                  :icon="Download"
                  :loading="exporting.scan"
                  :disabled="!canReadRecords"
                  @click="exportScans()"
                >
                  导出 CSV
                </el-button>
              </template>
            </MrrFilterBar>
            <VolumeReceipt v-if="activeTab === 'scan' && volume !== undefined" :receipt="volume" :disabled="!!exporting[activeTab] || !canExport" @next="exportDataset(activeTab, true)" />
          </MrrSectionCard>

          <DatasetImportPanel
            v-if="canImport"
            dataset="scan"
            :active="activeTab === 'scan'"
            title="扫描记录小批量导入"
            description="系统按 folder 和 filename 定位文件，跳过完全重复的记录，已有路径的分类或受保护的文件大小冲突时整批退回。新路径创建扫描记录并关联病案主档。浏览器仅支持小批量导入。全量迁移请使用分卷 CSV 和后端批量处理流程。"
            :fields="scanFields"
            max-file-size="单文件不超过 50 MB"
            @imported="resetVolume"
            @write-unconfirmed="resetVolume"
          />
        </div>
      </el-tab-pane>
    </MrrSegmentedTabs>
  </MrrPageShell>
</template>

<style scoped>
/* 页面级间距、宽度与页头由 MrrPageShell / MrrPageHeader 统一提供，这里只保留页内分组的 16px。 */
.tab-content {
  --exchange-code-width: 184px;
  --mrr-embedded-filter-bottom-space: 0px;
  --mrr-embedded-filter-divider-width: 0px;

  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-4);
  min-width: 0;
}

.scan-export-notice {
  margin: 0 0 var(--mrr-space-3);
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-muted-foreground);
}

/* 常驻标签与八位编号同时可读。容器无法容纳两列时让字段占满一行。 */
.tab-content :deep(.mrr-filter-bar--narrow:not(.mrr-filter-bar--grid) .mrr-filter-bar__fields) {
  grid-template-columns: repeat(auto-fit, minmax(min(100%, var(--exchange-code-width)), 1fr));
}

.tab-content :deep(.mrr-filter-bar:not(.mrr-filter-bar--narrow) .mrr-filter-field--code) {
  flex: 0 1 var(--exchange-code-width);
  width: var(--exchange-code-width);
}

/* 数值字段同时留出标签、分卷游标与步进按钮的宽度。 */
.tab-content :deep(.mrr-filter-bar:not(.mrr-filter-bar--narrow) .scan-start) {
  flex: 0 1 268px;
  width: 268px;
}

.tab-content :deep(.mrr-filter-bar:not(.mrr-filter-bar--narrow) .scan-type) {
  flex: 0 1 160px;
  width: 160px;
}

/* 轨道、滑块、悬停与圆角由公共分段页签负责；本页控制内容间距与窄屏密度。 */
@media (min-width: 960px) {
  .archive-fields {
    --mrr-field-name-width: 20ch;
  }
}

/* 多数据集页签在窄屏需紧凑排布；带满 .el-tabs__header .el-tabs__nav 层级以覆盖公共页签项样式。 */
@media (max-width: 720px) {
  .dataset-tabs :deep(.el-tabs__header .el-tabs__nav .el-tabs__item) {
    padding-inline: 0.55em;
    font-size: var(--mrr-font-size-xs);
  }
}
</style>
