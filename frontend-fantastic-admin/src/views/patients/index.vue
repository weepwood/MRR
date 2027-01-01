<script setup lang="ts">
import type { TableInstance } from 'element-plus'
import type { PatientRecord } from '@/api/modules/patients'
import type { MrrTableAction } from '@/components/MrrTableActions/types'
import type { EffectiveSystemSettings } from '@/utils/system-settings'
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { getPatients } from '@/api/modules/patients'
import { requirePageResult } from '@/api/page-result'
import AppEmpty from '@/components/AppEmpty/index.vue'
import { focusRetryResult } from '@/components/AppError/focus'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrDataTablePanel from '@/components/MrrDataTablePanel/index.vue'
import TablePagination from '@/components/MrrDataTablePanel/TablePagination.vue'
import MrrFilterActionButton from '@/components/MrrFilterActionButton/index.vue'
import MrrFilterBar from '@/components/MrrFilterBar/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrTableActions from '@/components/MrrTableActions/index.vue'
import { useCrudList } from '@/composables/useCrudList'
import { useDesktopTableViewport } from '@/composables/useDesktopTableViewport'
import { useListFilterCache } from '@/composables/useListFilterCache'
import { useTableActionLayout } from '@/composables/useTableActionLayout'
import { useUserStore } from '@/store/modules/user'
import useAuth from '@/utils/composables/useAuth'
import { copyText as copyToClipboard } from '@/utils/copy-text'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { loadEffectiveSystemSettings, readLocalSystemSettings, SYSTEM_SETTINGS_STORAGE_KEY, SYSTEM_SETTINGS_UPDATED_EVENT } from '@/utils/system-settings'
import { tableSequenceColumn } from '@/utils/table-sequence'
import AdmissionDateCell from './components/AdmissionDateCell.vue'
import PatientAnalyticsPanel from './components/PatientAnalyticsPanel.vue'
import PatientEditDialog from './components/PatientEditDialog.vue'

defineOptions({ name: 'PatientsPage' })

const patientHeader = {
  title: '患者管理',
  description: '查询和编辑患者基本信息，并查看身份证完整性与重复患者情况。',
}

type PatientDetailTab = 'patients' | 'missing' | 'multi'

const error = ref('')
const listPanel = ref<InstanceType<typeof MrrDataTablePanel>>()
const listFailure = ref<InstanceType<typeof AppError>>()
const keywordDraft = ref('')
interface PatientsFilterSnapshot { query: { keyword: string }, draft: string, pageSize: number }
const filterCache = useListFilterCache<PatientsFilterSnapshot>('patients')
const revealedIdCards = ref(new Set<string>())
const patientIdCardRevealEnabled = ref(false)
const patientIdCardCopyEnabled = ref(false)
let settingsRequestId = 0
let disposed = false
const editDialogVisible = ref(false)
const editingPatient = ref<PatientRecord>()
const analyticsRefreshKey = ref(0)
const activeDetailTab = ref<PatientDetailTab>('patients')
const detailTabLabels = ref({ missing: '身份证为空记录（—）', multi: '多病案号分组（—）' })
const detailViewOptions = computed(() => [
  { label: '患者表格', value: 'patients' },
  { label: detailTabLabels.value.missing, value: 'missing' },
  { label: detailTabLabels.value.multi, value: 'multi' },
])
const { auth } = useAuth()
const canEditPatients = computed(() => auth('record:edit'))

const userStore = useUserStore()
const readDenied = ref(false)
const canReadPatients = computed(() => userStore.isSessionVerified && auth('record:read'))
const {
  list: tableData,
  clearResults,
  total,
  loadedRowOffset,
  pageNum: page,
  pageSize: size,
  loading,
  query: filters,
  loadData,
  handleSearch: searchPatients,
  resetFilters: resetPatients,
  handlePageChange,
  handleSizeChange,
} = useCrudList<PatientRecord, { keyword: string }>({
  defaultQuery: { keyword: '' },
  immediate: false,
  session: {
    key: () => String(userStore.sessionEpoch),
    allowed: () => canReadPatients.value,
    onReset: () => {
      readDenied.value = false
      keywordDraft.value = ''
      filterCache.clear()
      error.value = ''
      invalidateIdCardSettings()
      editDialogVisible.value = false
      editingPatient.value = undefined
    },
  },
  fetchApi: async (params, { isCurrent, signal }) => {
    if (isCurrent() && !readDenied.value) { error.value = '' }
    try {
      const res = await getPatients({ page: params.page, size: params.size, ...(params.keyword.trim() && { keyword: params.keyword.trim() }) }, signal)
      const result = requirePageResult(res.data, '患者列表')
      if (isCurrent()) {
        revealedIdCards.value.clear()
        if (readDenied.value) {
          readDenied.value = false
          error.value = ''
          void loadIdCardSettings()
        }
      }
      return result
    }
    catch (err: unknown) {
      if (isCurrent()) {
        if (isSessionAccessDenied(err)) {
          clearResults()
          readDenied.value = true
          error.value = '访问权限不足，请重新验证后重试'
        }
        else {
          error.value = err instanceof Error ? err.message : '患者列表加载失败'
        }
        revealedIdCards.value.clear()
      }
      return { list: [], total: 0, page: params.page, size: params.size }
    }
  },
})
// 关键字只在提交时写入列表查询。草稿和查询一起保留在当前会话内存中。
const resultsTable = ref<TableInstance>()
const tableViewport = useDesktopTableViewport(resultsTable, () => tableData.value)
const cachedFilters = canReadPatients.value ? filterCache.restore() : undefined
if (cachedFilters) {
  Object.assign(filters, cachedFilters.query)
  keywordDraft.value = cachedFilters.draft ?? filters.keyword
  if (Number.isSafeInteger(cachedFilters.pageSize) && cachedFilters.pageSize > 0) {
    size.value = cachedFilters.pageSize
  }
}
const draftChanged = computed(() => keywordDraft.value.trim() !== filters.keyword)
watch([() => filters.keyword, keywordDraft, size], () => {
  if (!canReadPatients.value || readDenied.value || disposed) { return }
  filterCache.save({ query: { keyword: filters.keyword }, draft: keywordDraft.value, pageSize: size.value })
})
watch(canEditPatients, (allowed) => {
  if (!allowed) {
    editDialogVisible.value = false
    editingPatient.value = undefined
  }
}, { flush: 'sync' })
watch([() => userStore.sessionEpoch, canReadPatients], ([, allowed]) => {
  if (allowed) { void loadData(); void loadIdCardSettings() }
})

const patientActions: MrrTableAction[] = [
  {
    key: 'edit',
    label: '编辑患者',
    icon: 'i-lucide:pencil',
    tone: 'primary',
    placement: 'inline',
  },
]
const {
  maxInlineActions: patientMaxInlineActions,
  actionColumnWidth: patientActionColumnWidth,
} = useTableActionLayout(patientActions.length, 1)

function handleSearch() {
  if (!canReadPatients.value) { return }
  filters.keyword = keywordDraft.value.trim()
  return searchPatients()
}

function resetFilters() {
  keywordDraft.value = ''
  return resetPatients()
}

async function retryList() {
  await loadData({ reuseSubmitted: !readDenied.value })
  await nextTick()
  if (!canReadPatients.value || disposed || loading.value || activeDetailTab.value !== 'patients') { return }
  focusRetryResult(listPanel.value?.$el, listFailure.value)
}

function refreshAll() {
  void loadData()
  analyticsRefreshKey.value += 1
}

function handleDetailTabChange(value: string | number | boolean | undefined) {
  activeDetailTab.value = value === 'missing' || value === 'multi' ? value : 'patients'
}

function updateDetailTabLabels(labels: { missing: string, multi: string }) {
  detailTabLabels.value = labels
}

function currentPatientAccess() {
  return !disposed && !readDenied.value && canReadPatients.value && userStore.sharedSessionIsCurrent()
}

function handleEdit(row: PatientRecord) {
  if (!currentPatientAccess() || !canEditPatients.value || loading.value || error.value || !tableData.value.includes(row)) { return }
  editingPatient.value = { ...row }
  editDialogVisible.value = true
}

function handlePatientAction(action: string, row: PatientRecord) {
  if (action === 'edit') {
    handleEdit(row)
  }
}

function handlePatientSaved(updated: PatientRecord) {
  if (!currentPatientAccess() || !canEditPatients.value || editingPatient.value?.id !== updated.id) { return }
  const index = tableData.value.findIndex(item => item.id === updated.id)
  if (index >= 0) {
    tableData.value[index] = updated
  }
  refreshAll()
}

function maskIdCard(value?: string) {
  if (!value) { return '—' }
  if (value.length <= 7) { return '*'.repeat(value.length) }
  return `${value.slice(0, 3)}${'*'.repeat(value.length - 7)}${value.slice(-4)}`
}

function isIdCardRevealed(value?: string) {
  return patientIdCardRevealEnabled.value && !!value && revealedIdCards.value.has(value)
}

async function handleIdCardClick(value?: string) {
  // 点击号码只负责「查看 / 隐藏」这一个动作。
  // 复制是敏感动作：必须由独立的显式按钮发起（见模板中的复制按钮），
  // 静默把完整身份证号送进剪贴板（可被云剪贴板同步出内网）是隐私合规隐患。
  if (!currentPatientAccess() || loading.value || error.value || !value || !tableData.value.some(row => row.idCard === value) || !patientIdCardRevealEnabled.value) {
    return
  }
  if (revealedIdCards.value.has(value)) {
    revealedIdCards.value.delete(value)
  }
  else {
    revealedIdCards.value.add(value)
  }
}

async function handleIdCardCopy(value?: string) {
  if (!currentPatientAccess() || loading.value || error.value || !value || !tableData.value.some(row => row.idCard === value) || !patientIdCardCopyEnabled.value) {
    return
  }
  await copyToClipboard(value, { success: '身份证号已复制' })
}

function applyIdCardSettings(settings: EffectiveSystemSettings) {
  patientIdCardRevealEnabled.value = settings.patientIdCardRevealEnabled
  patientIdCardCopyEnabled.value = settings.patientIdCardCopyEnabled
  if (!settings.patientIdCardRevealEnabled) {
    revealedIdCards.value.clear()
  }
}

function invalidateIdCardSettings() {
  settingsRequestId++
  patientIdCardRevealEnabled.value = false
  patientIdCardCopyEnabled.value = false
  revealedIdCards.value.clear()
}

async function loadIdCardSettings() {
  if (disposed || readDenied.value || !canReadPatients.value) { return }
  const requestId = ++settingsRequestId
  const epoch = userStore.sessionEpoch
  const { settings } = await loadEffectiveSystemSettings()
  if (!disposed && !readDenied.value && canReadPatients.value && userStore.sessionEpoch === epoch && requestId === settingsRequestId) {
    applyIdCardSettings(settings)
  }
}

function acceptSettingsUpdate(settings: EffectiveSystemSettings | null) {
  if (disposed || readDenied.value || !canReadPatients.value) { return }
  settingsRequestId++
  if (settings) { applyIdCardSettings(settings) }
  else { invalidateIdCardSettings() }
}

function handleSystemSettingsUpdated(event: Event) {
  acceptSettingsUpdate((event as CustomEvent<EffectiveSystemSettings>).detail ?? null)
}

function handleSettingsStorage(event: StorageEvent) {
  if (event.key === SYSTEM_SETTINGS_STORAGE_KEY || event.key === null) {
    acceptSettingsUpdate(readLocalSystemSettings())
  }
}

onMounted(() => {
  void loadData()
  void loadIdCardSettings()
  window.addEventListener(SYSTEM_SETTINGS_UPDATED_EVENT, handleSystemSettingsUpdated)
  window.addEventListener('storage', handleSettingsStorage)
})

onBeforeUnmount(() => {
  disposed = true
  invalidateIdCardSettings()
  window.removeEventListener('storage', handleSettingsStorage)
  window.removeEventListener(SYSTEM_SETTINGS_UPDATED_EVENT, handleSystemSettingsUpdated)
})
</script>

<template>
  <MrrPageShell compact>
    <MrrPageHeader v-if="!canReadPatients || readDenied" v-bind="patientHeader" />
    <AppError v-if="readDenied" :message="error" @retry="retryList" />
    <PatientAnalyticsPanel
      v-else-if="canReadPatients"
      :key="userStore.sessionEpoch"
      :heading="patientHeader"
      :refresh-key="analyticsRefreshKey"
      :active-tab="activeDetailTab"
      @update:labels="updateDetailTabLabels"
    >
      <template #switch>
        <el-segmented
          :model-value="activeDetailTab"
          aria-label="患者分析视图"
          size="small"
          class="detail-view-switch"
          :options="detailViewOptions"
          @update:model-value="handleDetailTabChange"
        />
      </template>
      <template #patients>
        <MrrDataTablePanel
          ref="listPanel"
          class="mrr-focus-surface"
          role="region"
          tabindex="-1"
          aria-label="患者列表"
          title="患者列表"
          :count="!loading && !error && !total ? 0 : undefined"
          :loading="loading"
          :result-key="tableData"
        >
          <template #filters>
            <MrrFilterBar embedded :draft-changed="draftChanged" :focus-ring="false">
              <div class="mrr-filter-field patient-keyword mrr-filter-field--keyword">
                <el-input
                  id="patients-keyword"
                  v-model="keywordDraft"
                  aria-label="关键词"
                  placeholder="病案号/姓名/证件号/科室/病区/床位"
                  clearable
                  @keyup.enter="handleSearch"
                >
                  <template #prefix>
                    <FaIcon name="i-lucide:search" aria-hidden="true" />
                  </template>
                </el-input>
              </div>
              <template #actions>
                <MrrFilterActionButton action="search" :pending="loading" :busy="loading" @click="handleSearch">
                  查询
                </MrrFilterActionButton>
                <MrrFilterActionButton action="reset" :pending="loading" :busy="loading" @click="resetFilters">
                  重置
                </MrrFilterActionButton>
              </template>
            </MrrFilterBar>
          </template>

          <AppLoading v-if="loading && !tableData.length" type="table" :rows="8" />
          <AppError v-else-if="error" ref="listFailure" :message="error" @retry="retryList" />
          <AppEmpty v-else-if="!tableData.length" :description="filters.keyword ? '没有符合查询条件的患者记录' : '暂无患者记录'" />
          <!-- 短字段使用稳定宽度，科室、病区弹性分配余量，窄屏保留原生横向滚动。 -->
          <el-table v-else ref="resultsTable" v-bind="tableViewport" :data="tableData" stripe class="patients-table">
            <el-table-column v-bind="tableSequenceColumn(loadedRowOffset, tableData.length)" />
            <el-table-column prop="bah" label="病案号" width="132" show-overflow-tooltip>
              <template #default="{ row }">
                <router-link
                  v-if="row.bah"
                  :to="{ path: '/archive', query: { bah: row.bah, from: 'patients' } }"
                  class="bah-link"
                  target="_blank"
                  rel="noopener noreferrer"
                >
                  {{ row.bah }}
                </router-link>
                <span v-else>—</span>
              </template>
            </el-table-column>
            <el-table-column prop="sjh" label="来源上架号" width="138" show-overflow-tooltip>
              <template #default="{ row }">
                {{ row.sjh || '—' }}
              </template>
            </el-table-column>
            <el-table-column prop="name" label="姓名" width="112" show-overflow-tooltip />
            <el-table-column prop="idCard" label="身份证号" width="220">
              <template #default="{ row }">
                <!-- 无身份证号的标本行（导入前/带病案号入院）不渲染任何可点控件 -->
                <div class="id-card-cell">
                  <el-button
                    v-if="patientIdCardRevealEnabled && row.idCard"
                    link
                    class="id-card-toggle"
                    @click="handleIdCardClick(row.idCard)"
                  >
                    {{ isIdCardRevealed(row.idCard) ? row.idCard : maskIdCard(row.idCard) }}
                  </el-button>
                  <span v-else class="patient-id-card">{{ maskIdCard(row.idCard) }}</span>
                  <el-button
                    v-if="patientIdCardCopyEnabled && row.idCard"
                    link
                    class="id-card-copy"
                    :aria-label="`复制身份证号（病案号 ${row.bah}）`"
                    @click="handleIdCardCopy(row.idCard)"
                  >
                    <FaIcon name="i-lucide:copy" class="size-3.5" aria-hidden="true" />
                  </el-button>
                </div>
              </template>
            </el-table-column>
            <el-table-column prop="department" label="科室" min-width="140" show-overflow-tooltip />
            <el-table-column prop="bingqu" label="病区" min-width="130" show-overflow-tooltip />
            <el-table-column prop="chuangwei" label="床位" width="90" show-overflow-tooltip />
            <el-table-column prop="ruyuan" label="入院日期" width="168">
              <template #default="{ row }">
                <AdmissionDateCell :date="row.ruyuan" :time="row.admissiontime" />
              </template>
            </el-table-column>
            <el-table-column prop="admissiontime" label="入院时间" width="176" show-overflow-tooltip />
            <el-table-column prop="id" label="ID" width="108" show-overflow-tooltip />
            <el-table-column
              v-if="canEditPatients"
              label="操作"
              :width="patientActionColumnWidth"
              fixed="right"
              align="center"
            >
              <template #default="{ row }">
                <MrrTableActions
                  :actions="patientActions"
                  :max-inline="patientMaxInlineActions"
                  @select="handlePatientAction($event, row)"
                />
              </template>
            </el-table-column>
          </el-table>

          <template v-if="total > 0 && !error" #pagination>
            <TablePagination :page="page" :size="size" :total="total" @page-change="handlePageChange" @size-change="handleSizeChange" />
          </template>
        </MrrDataTablePanel>
      </template>
    </PatientAnalyticsPanel>

    <PatientEditDialog
      v-if="canReadPatients && !readDenied && canEditPatients"
      :key="userStore.sessionEpoch"
      v-model="editDialogVisible"
      :patient="editingPatient"
      @saved="handlePatientSaved"
    />
  </MrrPageShell>
</template>

<style scoped>
/* 首项保留一行，计数项至少留出七个汉字，避免明细合计变化时挤断名称。 */
@media (max-width: 600px) {
  .detail-view-switch :deep(.el-segmented__item) {
    padding-inline: var(--mrr-space-1);
    font-size: var(--mrr-font-size-xs);
  }

  .detail-view-switch.el-segmented :deep(.el-segmented__item:first-of-type) {
    flex-shrink: 0;
  }

  .detail-view-switch.el-segmented :deep(.el-segmented__item:not(:first-of-type)) {
    min-width: calc(7em + 2 * var(--mrr-space-1));
  }

  .detail-view-switch :deep(.el-segmented__item-label) {
    line-height: var(--mrr-line-height-label);
    line-break: strict;
    word-break: normal;
    overflow-wrap: normal;
    white-space: normal;
  }
}

/* 身份证号用等宽字体：掩码 * 与数字等宽，逐行上下对齐，掩码位数一眼可数。 */
.id-card-toggle,
.id-card-copy,
.patients-table :deep(.patient-id-card) {
  font-family: var(--mrr-font-mono);
  font-size: var(--mrr-font-size-xs);
  letter-spacing: 0.02em;
}

/* 「查看」与「复制」是两个职责分离的显式动作；复制按钮紧贴号码，不抢占点击热区 */
.id-card-cell {
  display: inline-flex;
  gap: var(--mrr-space-1);
  align-items: center;
  min-width: 0;
  max-width: 100%;
}

.id-card-copy {
  flex: 0 0 auto;
  padding: 0 var(--mrr-space-1);
  color: var(--mrr-muted-foreground);
}

.id-card-copy:hover {
  color: var(--mrr-foreground);
}

.bah-link {
  font-variant-numeric: tabular-nums;
  color: var(--mrr-navigation-active-foreground);
  text-decoration: underline;
  text-underline-offset: 2px;
}
</style>
