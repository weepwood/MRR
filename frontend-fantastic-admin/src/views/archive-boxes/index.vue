<script setup lang="ts">
import type { TableInstance } from 'element-plus'
import type {
  ArchiveBoxGroup,
  ArchiveBoxRecord,
  ArchiveBoxRecordPayload,
  ArchiveBoxStatus,
  ArchiveBoxSummary,
} from '@/api/modules/archive-boxes'
import type { MetricTone, MetricValueTone } from '@/components/MrrMetricCard/types'
import type { MrrTableAction } from '@/components/MrrTableActions/types'
import { ElMessage } from 'element-plus'
import { computed, nextTick, onMounted, onScopeDispose, reactive, ref, toRef, useTemplateRef, watch } from 'vue'
import {
  createArchiveBoxRecord,
  deleteArchiveBoxRecord,
  getArchiveBoxGroups,
  getArchiveBoxRecord,
  getArchiveBoxRecords,
  getArchiveBoxSummary,
  updateArchiveBoxRecord,
} from '@/api/modules/archive-boxes'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrDataTablePanel from '@/components/MrrDataTablePanel/index.vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrFilterActionButton from '@/components/MrrFilterActionButton/index.vue'
import MrrFilterBar from '@/components/MrrFilterBar/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import MrrTableActions from '@/components/MrrTableActions/index.vue'
import { useCrudList } from '@/composables/useCrudList'
import { useDesktopTableViewport } from '@/composables/useDesktopTableViewport'
import { useLatestQuery } from '@/composables/useLatestQuery'
import { useTableActionLayout } from '@/composables/useTableActionLayout'
import { useUserStore } from '@/store/modules/user'
import { actionDialog } from '@/ui/components/ActionDialog'
import { vPageSizeLabel } from '@/ui/provider/control-labels'
import { statusOptions } from '@/utils/archive-box-status'
import useAuth from '@/utils/composables/useAuth'
import { getRequestErrorStatus } from '@/utils/request-error-message'
import { tableSequenceColumn } from '@/utils/table-sequence'

defineOptions({ name: 'ArchiveBoxesPage' })

type ViewMode = 'records' | 'boxes'

const activeView = ref<ViewMode>('records')
const defaultRecordFilters = { keyword: '', bah: '', sjh: '', boxNo: '', status: '' as ArchiveBoxStatus | '' }
const sourceBox = ref('')
const resultsPanel = ref<InstanceType<typeof MrrDataTablePanel>>()
const userStore = useUserStore()
const { auth } = useAuth()
const canRead = computed(() => userStore.isSessionVerified && auth('record:read'))
const canEdit = computed(() => canRead.value && auth('record:edit'))
const session = { key: () => String(userStore.sessionEpoch), allowed: () => canRead.value }
const recordsError = ref('')
const boxesError = ref('')
const summaryError = ref('')
const summary = ref<ArchiveBoxSummary>()
const {
  list: records,
  loadedRowOffset: recordRowOffset,
  pageNum: page,
  pageSize: size,
  total,
  loading: recordsLoading,
  query: filters,
  loadData: loadRecords,
  handleSearch,
  resetFilters,
  handlePageChange: changeRecordPage,
  handleSizeChange: changeRecordSize,
  resultVersion: recordVersion,
} = useCrudList<ArchiveBoxRecord, typeof defaultRecordFilters>({
  defaultQuery: defaultRecordFilters,
  defaultPageSize: 20,
  immediate: false,
  session: { ...session, onReset: () => { recordsError.value = '' } },
  fetchApi: async (params, { isCurrent, signal }) => {
    if (isCurrent()) { recordsError.value = '' }
    try {
      return await getArchiveBoxRecords({
        page: params.page,
        size: params.size,
        sortBy: 'updatedAt',
        sortOrder: 'desc',
        ...(params.keyword.trim() && { keyword: params.keyword.trim() }),
        ...(params.bah.trim() && { bah: params.bah.trim() }),
        ...(params.sjh.trim() && { sjh: params.sjh.trim() }),
        ...(params.boxNo.trim() && { boxNo: params.boxNo.trim() }),
        ...(params.status && { status: params.status }),
      }, signal)
    }
    catch (cause: unknown) {
      if (isCurrent()) { recordsError.value = cause instanceof Error ? cause.message : '装箱明细加载失败' }
      return { list: [], total: 0, page: params.page, size: params.size }
    }
  },
})
const {
  list: boxes,
  loadedRowOffset: boxRowOffset,
  pageNum: boxPage,
  pageSize: boxSize,
  total: boxTotal,
  loading: boxesLoading,
  query: boxQuery,
  loadData: loadBoxes,
  handleSearch: searchBoxes,
  resetFilters: resetBoxSearch,
  handlePageChange: changeBoxPage,
  handleSizeChange: changeBoxSize,
} = useCrudList<ArchiveBoxGroup, { keyword: string }>({
  defaultQuery: { keyword: '' },
  defaultPageSize: 100,
  immediate: false,
  session: { ...session, onReset: () => { boxesError.value = '' } },
  fetchApi: async (params, { isCurrent, signal }) => {
    if (isCurrent()) { boxesError.value = '' }
    try {
      return await getArchiveBoxGroups({ page: params.page, size: params.size, ...(params.keyword.trim() && { keyword: params.keyword.trim() }) }, signal)
    }
    catch (cause: unknown) {
      if (isCurrent()) { boxesError.value = cause instanceof Error ? cause.message : '箱号汇总加载失败' }
      return { list: [], total: 0, page: params.page, size: params.size }
    }
  },
})
const boxKeyword = toRef(boxQuery, 'keyword')
const resultsTable = useTemplateRef<TableInstance>('resultsTable')
const activeRows = computed(() => activeView.value === 'records' ? records.value : boxes.value)
const tableViewport = useDesktopTableViewport(resultsTable, activeRows)

// 病案号、上架号、箱号是反查位置的三条主路径，全部留在主行；本页没有需要折叠的
// 低频条件，因此不再渲染「高级筛选」。
const loading = computed(() => activeView.value === 'records' ? recordsLoading.value : boxesLoading.value)
const error = computed(() => activeView.value === 'records' ? recordsError.value : boxesError.value)
const summaryQuery = useLatestQuery(session.allowed)
let disposed = false
let operationGeneration = 0
let editRequest = 0
let originalCodes: ArchiveBoxRecordPayload['originalCodes']
let originalDetails: ArchiveBoxRecordPayload['originalDetails']
let viewGeneration = 0
const deleting = ref(false)

const dialogVisible = ref(false)
const submitting = ref(false)
const editingId = ref<number>()
const form = reactive<ArchiveBoxRecordPayload>({
  bah: '',
  sjh: '',
  boxNo: '',
  expectedBoxNo: '',
  status: 'NORMAL',
  remark: '',
})

const recordActions: MrrTableAction[] = [
  {
    key: 'edit',
    label: '编辑装箱记录',
    icon: 'i-lucide:pencil',
    tone: 'primary',
    placement: 'inline',
  },
  {
    key: 'delete',
    label: '删除装箱记录',
    icon: 'i-lucide:trash-2',
    tone: 'danger',
  },
]
const availableRecordActions = computed(() => recordActions.map(action => ({ ...action, disabled: submitting.value || deleting.value })))
const boxActions: MrrTableAction[] = [
  {
    key: 'view',
    label: '按此箱号查询',
    icon: 'i-lucide:folder-open',
    tone: 'primary',
    placement: 'inline',
  },
]
const {
  maxInlineActions: recordMaxInlineActions,
  actionColumnWidth: recordActionColumnWidth,
} = useTableActionLayout(recordActions.length, 2)
const {
  maxInlineActions: boxMaxInlineActions,
  actionColumnWidth: boxActionColumnWidth,
} = useTableActionLayout(boxActions.length, 1)

const dialogTitle = computed(() => editingId.value ? '编辑装箱记录' : '新增装箱记录')
const isMissing = computed(() => form.status === 'MISSING')

interface MetricCard {
  label: string
  value: number
  note?: string
  icon: string
  tone: MetricTone
  valueTone?: MetricValueTone
}

const metricCards = computed<MetricCard[]>(() => summary.value
  ? [
      {
        label: '装箱病案',
        value: summary.value.totalRecords,
        icon: 'i-lucide:folder-archive',
        tone: 'blue',
      },
      {
        label: '已用箱数',
        value: summary.value.totalBoxes,
        icon: 'i-lucide:package',
        tone: 'green',
      },
      {
        label: '缺失病案',
        value: summary.value.missingCount,
        icon: 'i-lucide:file-question',
        tone: 'danger',
        valueTone: summary.value.missingCount > 0 ? 'danger' : 'default',
      },
      {
        label: '异常记录',
        value: summary.value.abnormalCount,
        icon: 'i-lucide:triangle-alert',
        note: '缺失、错箱、冲突及其他异常',
        tone: 'amber',
        valueTone: summary.value.abnormalCount > 0 ? 'warning' : 'default',
      },
    ]
  : [])

/* 空库/空筛态下数值指标全零时收纳指标区，为表格让出首屏（N5）。 */
const hasMetricActivity = computed(() => metricCards.value.some(card => Number(card.value) > 0))
const resultCount = computed(() => activeView.value === 'records' ? total.value : boxTotal.value)

function statusMeta(status?: string) {
  const option = statusOptions.find(item => item.value === status)
  return {
    label: option?.label ?? (status || '未知'),
    tone: option?.tone ?? 'neutral',
  }
}

function normalizeText(value?: string) {
  return value?.trim() || '-'
}

function formatDateTime(value?: string) {
  if (!value) {
    return '-'
  }
  return value.replace('T', ' ').slice(0, 19)
}

function loadSummary() {
  return summaryQuery.run(
    ({ signal }) => {
      summaryError.value = ''
      return getArchiveBoxSummary(signal)
    },
    (response) => { summary.value = response.data },
    {
      onError(error) {
        summary.value = undefined
        summaryError.value = error instanceof Error ? error.message : '装箱概况加载失败'
      },
    },
  )
}

async function refreshAll() {
  await Promise.all([
    loadSummary(),
    activeView.value === 'records' ? loadRecords() : loadBoxes(),
  ])
}

async function openBox(boxNo: string) {
  if (!canRead.value || loading.value) { return }
  const fromList = activeView.value === 'boxes'
  if (fromList) { sourceBox.value = boxNo }
  activeView.value = 'records'
  // 箱号是独立查询入口，不能把上一次明细的筛选草稿一起提交。
  Object.assign(filters, defaultRecordFilters, { boxNo })
  const pending = handleSearch()
  if (fromList) {
    await nextTick()
    const panel: HTMLElement | undefined = resultsPanel.value?.$el
    if (panel?.isConnected && document.activeElement === document.body) {
      panel.querySelector<HTMLButtonElement>('.archive-box-return')?.focus()
    }
  }
  await pending
}

async function returnToBoxes() {
  const origin = sourceBox.value
  if (!origin || !canRead.value) { return }
  activeView.value = 'boxes'
  const view = viewGeneration
  const key = session.key()
  await loadBoxes({ reuseSubmitted: true })
  await nextTick()
  const panel: HTMLElement | undefined = resultsPanel.value?.$el
  if (!panel?.isConnected || view !== viewGeneration || key !== session.key() || !canRead.value || document.activeElement !== document.body) { return }
  const link = Array.from(panel.querySelectorAll<HTMLButtonElement>('.box-link')).find(button => button.title === origin)
  const target = link ?? panel.querySelector<HTMLElement>('.app-error button, #archive-box-keyword')
  target?.focus()
}

function resetForm() {
  originalCodes = undefined
  originalDetails = undefined
  editingId.value = undefined
  Object.assign(form, {
    bah: '',
    sjh: '',
    boxNo: '',
    expectedBoxNo: '',
    status: 'NORMAL',
    remark: '',
  } satisfies ArchiveBoxRecordPayload)
}

function openCreate() {
  if (!canEdit.value || disposed || submitting.value || deleting.value) { return }
  editRequest++
  resetForm()
  dialogVisible.value = true
}

async function openEdit(selected: ArchiveBoxRecord) {
  if (!canEdit.value || disposed || submitting.value || deleting.value || !selected.id) { return }
  const request = ++editRequest
  const view = viewGeneration
  const version = recordVersion.value
  let row: ArchiveBoxRecord | undefined
  try {
    const response = await getArchiveBoxRecord(selected.id)
    row = response.data
  }
  catch {
    // 详情读取失败时禁止使用列表的历史展示值。
    return
  }
  if (disposed || !canEdit.value || request !== editRequest || view !== viewGeneration
    || version !== recordVersion.value || row?.id !== selected.id) { return }
  editingId.value = row.id
  originalCodes = { bah: row.bah, sjh: row.sjh }
  originalDetails = { boxNo: row.boxNo, expectedBoxNo: row.expectedBoxNo, status: row.status, remark: row.remark }
  Object.assign(form, {
    bah: row.bah ?? '',
    sjh: row.sjh ?? '',
    boxNo: row.boxNo ?? '',
    expectedBoxNo: row.expectedBoxNo ?? '',
    status: row.status,
    remark: row.remark ?? '',
  } satisfies ArchiveBoxRecordPayload)
  dialogVisible.value = true
}

function buildPayload(): ArchiveBoxRecordPayload | null {
  const bah = form.bah?.trim()
  const sjh = form.sjh?.trim()
  const boxNo = form.boxNo?.trim()

  if (!bah && !sjh) {
    ElMessage.warning('病案号和上架号至少填写一项')
    return null
  }
  if (form.status !== 'MISSING' && !boxNo) {
    ElMessage.warning('非缺失状态必须填写实际箱号')
    return null
  }

  return {
    bah: bah || undefined,
    sjh: sjh || undefined,
    boxNo: form.status === 'MISSING' ? undefined : boxNo || undefined,
    expectedBoxNo: form.expectedBoxNo?.trim() || undefined,
    status: form.status,
    remark: form.remark?.trim() || undefined,
  }
}

async function submitForm() {
  if (!canEdit.value || disposed || !dialogVisible.value || submitting.value || deleting.value) { return }
  const payload = buildPayload()
  if (!payload) { return }
  const id = editingId.value
  const token = operationGeneration
  const current = () => !disposed && canEdit.value && operationGeneration === token
  submitting.value = true
  try {
    const response = id
      ? await updateArchiveBoxRecord(id, { ...payload, originalCodes, originalDetails })
      : await createArchiveBoxRecord(payload)
    if (!current()) { return }
    if (!response.data?.id || (id && response.data.id !== id)) {
      ElMessage.warning('无法确认保存结果，请先刷新核对，避免重复提交')
      return
    }
    ElMessage.success(id ? '装箱记录已更新' : '装箱记录已新增')
    dialogVisible.value = false
    await refreshAll()
  }
  catch {
    // API layer reports current failures; leave the form available for retry.
  }
  finally {
    if (current()) { submitting.value = false }
  }
}

async function removeRecord(row: ArchiveBoxRecord) {
  const id = row.id
  if (!id || !canEdit.value || disposed || deleting.value || submitting.value || loading.value || activeView.value !== 'records') { return }
  const expectedVersion = row.editVersion
  if (!expectedVersion) {
    ElMessage.warning('缺少装箱记录版本，请刷新页面后重新核对')
    await loadRecords()
    return
  }
  const token = operationGeneration
  const view = viewGeneration
  const version = recordVersion.value
  const current = () => !disposed && canEdit.value && operationGeneration === token
  editRequest++
  deleting.value = true
  try {
    await actionDialog.confirm(
      `确定删除病案号 ${normalizeText(row.bah)}、上架号 ${normalizeText(row.sjh)} 的装箱记录吗？实际箱号 ${normalizeText(row.boxNo)}，计划箱号 ${normalizeText(row.expectedBoxNo)}。`,
      '删除装箱记录',
      { confirmButtonText: '删除', confirmButtonType: 'danger', cancelButtonText: '取消', type: 'warning' },
    )
    if (!current()) { return }
    if (view !== viewGeneration || version !== recordVersion.value || recordsLoading.value || !records.value.some(record => record.id === id)) {
      ElMessage.warning('装箱列表已变化，请重新确认删除对象')
      return
    }
    await deleteArchiveBoxRecord(id, expectedVersion)
    if (!current()) { return }
    ElMessage.success('装箱记录已删除')
    await refreshAll()
  }
  catch (error) {
    // 冲突只刷新列表。新版记录必须由用户重新确认。
    const status = getRequestErrorStatus(error) ?? Number((error as { code?: number })?.code)
    if (current() && view === viewGeneration && version === recordVersion.value && (status === 409 || status === 404)) {
      await refreshAll()
    }
  }
  finally {
    if (current()) { deleting.value = false }
  }
}

function handleRecordAction(action: string, row: ArchiveBoxRecord) {
  if (action === 'edit') {
    void openEdit(row)
  }
  else if (action === 'delete') {
    void removeRecord(row)
  }
}

function handleBoxAction(action: string, row: ArchiveBoxGroup) {
  if (action === 'view') {
    void openBox(row.boxNo)
  }
}

function handleViewChange(value: string | number | boolean | undefined) {
  const view: ViewMode = value === 'boxes' ? 'boxes' : 'records'
  activeView.value = view
  if (view === 'records') {
    void loadRecords()
  }
  else {
    void loadBoxes()
  }
}

function handleRecordSizeChange() {
  void changeRecordSize(size.value)
}

function handleBoxSizeChange() {
  void changeBoxSize(boxSize.value)
}

function afterEditClosed() {
  if (!dialogVisible.value) { resetForm() }
}
watch(activeView, (view) => {
  viewGeneration++
  if (view === 'boxes') { sourceBox.value = '' }
}, { flush: 'sync' })
function invalidateWrites() {
  editRequest++
  operationGeneration++
  submitting.value = false
  deleting.value = false
  dialogVisible.value = false
  resetForm()
}
watch([session.key, canRead], () => {
  summaryQuery.cancel()
  sourceBox.value = ''
  summary.value = undefined
  summaryError.value = ''
  invalidateWrites()
}, { flush: 'sync' })
watch(canEdit, invalidateWrites, { flush: 'sync' })
watch([session.key, canRead], ([, allowed]) => {
  if (allowed) { void refreshAll() }
})
onScopeDispose(() => {
  disposed = true
  invalidateWrites()
})

onMounted(refreshAll)
</script>

<template>
  <MrrPageShell compact>
    <MrrPageHeader
      title="档案装箱管理"
      description="可按病案反查存放位置。选择箱号后，显示实际箱号包含该内容的装箱记录。"
    >
      <template #actions>
        <el-segmented
          :model-value="activeView"
          aria-label="装箱查看方式"
          size="small"
          :options="[{ label: '装箱明细', value: 'records' }, { label: '箱号视图', value: 'boxes' }]"
          @update:model-value="handleViewChange"
        />
      </template>
    </MrrPageHeader>

    <AppError v-if="summaryError" size="compact" :message="summaryError" @retry="loadSummary" />
    <section v-else-if="hasMetricActivity" class="mrr-metric-grid mrr-metric-grid--four mrr-metric-grid--dense mrr-metric-grid--mobile-compact" aria-label="装箱概况">
      <MrrMetricCard
        v-for="card in metricCards"
        :key="card.label"
        v-bind="card"
      />
    </section>

    <MrrDataTablePanel
      ref="resultsPanel"
      :title="activeView === 'records' ? '装箱明细' : '箱号列表'"
      :count="!loading && !error && !resultCount ? 0 : undefined"
      :loading="loading"
      :result-key="activeRows"
    >
      <template #actions>
        <el-button v-if="sourceBox" class="archive-box-return" @click="returnToBoxes">
          <FaIcon name="i-lucide:arrow-left" aria-hidden="true" />
          返回箱号列表
        </el-button>
      </template>
      <template #filters>
        <MrrFilterBar embedded :focus-ring="false" class="archive-filter-bar">
          <template v-if="activeView === 'records'">
            <div class="mrr-filter-field archive-filter__keyword mrr-filter-field--keyword">
              <el-input id="archive-keyword" v-model="filters.keyword" clearable aria-label="综合搜索" placeholder="编号/箱号/状态/备注" @keyup.enter="handleSearch">
                <template #prefix>
                  <FaIcon name="i-lucide:search" aria-hidden="true" />
                </template>
              </el-input>
            </div>
            <div class="mrr-filter-field archive-filter__field archive-filter__status">
              <!-- 标签说明这是什么条件，placeholder 只补充格式或示例（DESIGN.md §4.3）。 -->
              <el-select id="archive-status" v-model="filters.status" class="mrr-single-select" clearable placeholder="" aria-label="装箱状态">
                <template #prefix>
                  <label for="archive-status" class="mrr-filter-prefix">状态</label>
                </template>
                <el-option v-for="item in statusOptions" :key="item.value" :label="item.label" :value="item.value" />
              </el-select>
            </div>
            <div class="mrr-filter-field archive-filter__field mrr-filter-field--code">
              <el-input id="archive-bah" v-model="filters.bah" clearable aria-label="病案号" @keyup.enter="handleSearch">
                <template #prefix>
                  <label for="archive-bah" class="mrr-filter-prefix">病案号</label>
                </template>
              </el-input>
            </div>
            <div class="mrr-filter-field archive-filter__field mrr-filter-field--code">
              <el-input id="archive-sjh" v-model="filters.sjh" clearable aria-label="上架号" @keyup.enter="handleSearch">
                <template #prefix>
                  <label for="archive-sjh" class="mrr-filter-prefix">上架号</label>
                </template>
              </el-input>
            </div>
            <div class="mrr-filter-field archive-filter__field archive-filter__box mrr-filter-field--code">
              <el-input id="archive-box-number" v-model="filters.boxNo" :title="filters.boxNo" clearable aria-label="实际箱号" @keyup.enter="handleSearch">
                <template #prefix>
                  <label for="archive-box-number" class="mrr-filter-prefix">实际箱号</label>
                </template>
              </el-input>
            </div>
          </template>
          <div v-else class="mrr-filter-field archive-filter__keyword mrr-filter-field--keyword">
            <el-input id="archive-box-keyword" v-model="boxKeyword" clearable aria-label="搜索箱号" placeholder="箱号" @keyup.enter="searchBoxes">
              <template #prefix>
                <FaIcon name="i-lucide:search" aria-hidden="true" />
              </template>
            </el-input>
          </div>
          <template #actions>
            <MrrFilterActionButton action="search" :pending="loading" :busy="loading" @click="activeView === 'records' ? handleSearch() : searchBoxes()">
              查询
            </MrrFilterActionButton>
            <MrrFilterActionButton action="reset" :pending="loading" :busy="loading" @click="activeView === 'records' ? resetFilters() : resetBoxSearch()">
              重置
            </MrrFilterActionButton>
          </template>
          <template v-if="canEdit" #business>
            <el-button type="primary" plain :disabled="submitting || deleting" @click="openCreate">
              <FaIcon name="i-lucide:plus" aria-hidden="true" />新增装箱记录
            </el-button>
          </template>
        </MrrFilterBar>
      </template>

      <AppLoading v-if="loading && !(activeView === 'records' ? records.length : boxes.length)" type="table" :rows="8" />
      <AppError
        v-else-if="error"
        :message="error"
        @retry="activeView === 'records' ? loadRecords({ reuseSubmitted: true }) : loadBoxes({ reuseSubmitted: true })"
      />
      <template v-else-if="activeView === 'records'">
        <AppEmpty v-if="!records.length" description="暂无符合条件的装箱记录" />
        <el-table v-else ref="resultsTable" v-bind="tableViewport" :data="records" stripe>
          <el-table-column v-bind="tableSequenceColumn(recordRowOffset, records.length)" />
          <el-table-column label="病案号" width="104" show-overflow-tooltip>
            <template #default="{ row }">
              <span class="record-code">{{ normalizeText(row.bah) }}</span>
              <small v-if="!row.bah && row.suggestedBah">统计提示 {{ row.suggestedBah }}</small>
            </template>
          </el-table-column>
          <el-table-column label="上架号" width="104" show-overflow-tooltip>
            <template #default="{ row }">
              <span class="record-code">{{ normalizeText(row.sjh) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="实际箱号" min-width="140">
            <template #default="{ row }">
              <el-button
                v-if="row.boxNo"
                link
                type="primary"
                class="box-link mrr-table-text-link"
                :title="row.boxNo"
                @click="openBox(row.boxNo)"
              >
                {{ row.boxNo }}
              </el-button>
              <span v-else class="empty-value">未确认</span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="140" class-name="mrr-table-status-column">
            <template #default="{ row }">
              <MrrStatusTag v-bind="statusMeta(row.status)" />
            </template>
          </el-table-column>
          <el-table-column label="原计划箱号" width="128" show-overflow-tooltip>
            <template #default="{ row }">
              {{ normalizeText(row.expectedBoxNo) }}
            </template>
          </el-table-column>
          <el-table-column prop="remark" label="备注" min-width="160" show-overflow-tooltip>
            <template #default="{ row }">
              {{ normalizeText(row.remark) }}
            </template>
          </el-table-column>
          <el-table-column label="更新时间" width="160">
            <template #default="{ row }">
              {{ formatDateTime(row.updatedAt) }}
            </template>
          </el-table-column>
          <el-table-column
            v-if="canEdit"
            label="操作"
            :width="recordActionColumnWidth"
            fixed="right"
            align="center"
          >
            <template #default="{ row }">
              <MrrTableActions
                :actions="availableRecordActions"
                :max-inline="recordMaxInlineActions"
                @select="handleRecordAction($event, row as ArchiveBoxRecord)"
              />
            </template>
          </el-table-column>
        </el-table>
      </template>
      <template v-else>
        <AppEmpty v-if="!boxes.length" description="暂无箱号记录" />
        <el-table v-else ref="resultsTable" v-bind="tableViewport" :data="boxes" stripe>
          <el-table-column v-bind="tableSequenceColumn(boxRowOffset, boxes.length)" />
          <el-table-column label="箱号" min-width="220">
            <template #default="{ row }">
              <el-button link :auto-insert-space="false" class="box-link mrr-inline-action mrr-table-text-link" :title="row.boxNo" @click="openBox(row.boxNo)">
                <span class="i-lucide:inbox" aria-hidden="true" />
                {{ row.boxNo }}
              </el-button>
            </template>
          </el-table-column>
          <el-table-column prop="recordCount" label="箱内病案" width="112" />
          <el-table-column label="异常记录" width="112" class-name="mrr-table-status-column">
            <template #default="{ row }">
              <el-tag :type="row.abnormalCount ? 'warning' : 'success'" effect="light">
                {{ row.abnormalCount }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="最近更新" width="176">
            <template #default="{ row }">
              {{ formatDateTime(row.updatedAt) }}
            </template>
          </el-table-column>
          <el-table-column
            label="操作"
            :width="boxActionColumnWidth"
            fixed="right"
            align="center"
          >
            <template #default="{ row }">
              <MrrTableActions
                :actions="boxActions"
                :max-inline="boxMaxInlineActions"
                @select="handleBoxAction($event, row as ArchiveBoxGroup)"
              />
            </template>
          </el-table-column>
        </el-table>
      </template>

      <template v-if="resultCount > 0 && !error" #pagination>
        <el-pagination
          v-if="activeView === 'records'"
          v-model:current-page="page"
          v-model:page-size="size"
          v-page-size-label
          :total="total"
          :page-sizes="[10, 20, 50, 100]"
          layout="total, prev, pager, next, jumper, sizes"
          @current-change="changeRecordPage"
          @size-change="handleRecordSizeChange"
        />
        <el-pagination
          v-else
          v-model:current-page="boxPage"
          v-model:page-size="boxSize"
          v-page-size-label
          :total="boxTotal"
          :page-sizes="[10, 20, 50, 100]"
          layout="total, prev, pager, next, jumper, sizes"
          @current-change="changeBoxPage"
          @size-change="handleBoxSizeChange"
        />
      </template>
    </MrrDataTablePanel>

    <MrrDialog
      v-model="dialogVisible"
      align-center
      :title="dialogTitle"
      width="min(620px, calc(100% - 24px))"
      destroy-on-close
      :close-on-click-overlay="!submitting"
      :close-on-press-escape="!submitting"
      :closable="!submitting"
      @close="dialogVisible = false"
      @closed="afterEditClosed"
    >
      <el-form :disabled="submitting" label-position="top" class="mrr-edit-form mrr-edit-form--paired">
        <el-form-item label="病案号">
          <el-input v-model="form.bah" clearable placeholder="可与上架号任选其一" />
        </el-form-item>
        <el-form-item label="上架号">
          <el-input v-model="form.sjh" clearable placeholder="纯数字不足 8 位自动补零" />
        </el-form-item>
        <el-form-item label="实际箱号" :required="!isMissing">
          <el-input
            v-model="form.boxNo"
            clearable
            :disabled="isMissing"
            placeholder="病案当前实际存放箱号"
          />
        </el-form-item>
        <el-form-item label="原计划箱号">
          <el-input v-model="form.expectedBoxNo" clearable placeholder="异常记录建议填写" />
        </el-form-item>
        <el-form-item label="装箱状态" class="mrr-edit-form__full">
          <el-select v-model="form.status">
            <el-option
              v-for="item in statusOptions"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="备注" class="mrr-edit-form__full">
          <el-input
            v-model="form.remark"
            type="textarea"
            :rows="4"
            maxlength="1000"
            show-word-limit
            word-limit-position="outside"
            placeholder="记录错箱、冲突、查找过程或其他说明"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="submitting" @click="dialogVisible = false">
          取消
        </el-button>
        <el-button type="primary" :loading="submitting" @click="submitForm">
          保存
        </el-button>
      </template>
    </MrrDialog>
  </MrrPageShell>
</template>

<style scoped>
/*
 * 装箱明细主行有综合搜索、状态、病案号、上架号、实际箱号五个条件，它们都是
 * 反查存放位置的主路径，因此不收进高级筛选，而是收紧宽度预算：
 * 综合搜索基准 180px（宽屏仍可伸展到 360px），病案号和上架号各 140px。
 * 实际箱号的前缀与编号都较长，窄屏时与状态各占一整行。
 */
.archive-filter-bar :deep(.archive-filter__keyword) {
  flex: 1 1 180px;
  max-width: 360px;
}

.archive-filter-bar:not(.mrr-filter-bar--narrow) :deep(.mrr-filter-field--code) {
  flex: 0 1 140px;
  width: 140px;
}

.archive-filter-bar:not(.mrr-filter-bar--narrow) :deep(.archive-filter__box) {
  flex-basis: 208px;
  width: 208px;
}

.archive-filter-bar.mrr-filter-bar--narrow :deep(.archive-filter__status),
.archive-filter-bar.mrr-filter-bar--narrow :deep(.archive-filter__box) {
  grid-column: 1 / -1;
}

.record-code,
.box-link {
  font-variant-numeric: tabular-nums;
  letter-spacing: 0.04em;
}

/*
 * 「未确认」原为危险红：它表示尚待确认存放位置，是待办而非错误，
 * 与指标卡「尚未确认实际存放位置」同口径改为警示色；文字仍保留，不只靠颜色。
 */
.empty-value {
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-tone-warning-ink);
}

.box-link {
  --mrr-inline-action-weight: 600;

  padding: 0;
  font-weight: 600;
}

.box-link.el-button {
  padding-inline: var(--mrr-space-1);
  color: var(--mrr-navigation-active-foreground);
  text-decoration: underline;
  text-underline-offset: 2px;
  outline-offset: -2px;
}
</style>
