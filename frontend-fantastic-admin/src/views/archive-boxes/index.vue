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
import { computed, nextTick, onMounted, onScopeDispose, reactive, ref, shallowRef, toRef, useTemplateRef, watch } from 'vue'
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
import MrrSummaryDialog from '@/components/MrrSummaryDialog/index.vue'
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

import ArchiveBoxBatchLookup from './ArchiveBoxBatchLookup.vue'

defineOptions({ name: 'ArchiveBoxesPage' })

type ViewMode = 'records' | 'boxes'

const activeView = ref<ViewMode>('records')
const defaultRecordFilters = { keyword: '', bah: '', sjh: '', boxNo: '', status: '' as ArchiveBoxStatus | '' }
const sourceBox = ref('')
const batchOpen = ref(false)
type RecordQuery = typeof defaultRecordFilters & { page: number, size: number }
let submittedRecords: RecordQuery | undefined
// 仅保留明细进入箱号前的一层位置。返回重新查询，不缓存旧行或写入浏览器存储。
const recordOrigin = shallowRef<{
  submitted: RecordQuery
  draft: typeof defaultRecordFilters
  total: number
  rowId?: number
  boxNo: string
}>()
const resultsPanel = ref<InstanceType<typeof MrrDataTablePanel>>()
const userStore = useUserStore()
const { auth } = useAuth()
const canRead = computed(() => userStore.isSessionVerified && auth('record:read'))
const canEdit = computed(() => canRead.value && auth('record:edit'))
// 按筛选栏可用宽度决定是否显示文字。箱号视图只有一个条件，只读用户也少一个新增按钮。
const actionLabelWidth = computed(() => {
  // 五个输入框的紧凑基准宽度，加上四个框间距和一处按钮间距。
  const fields = activeView.value === 'records' ? 108 + 152 + 128 * 2 + 152 + 4 * 5 : 0
  return fields + (canEdit.value ? 324 : 246)
})
const session = { key: () => String(userStore.sessionEpoch), allowed: () => canRead.value && userStore.sharedSessionIsCurrent() }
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
  handleSearch: searchRecords,
  resetFilters: resetRecords,
  handlePageChange: changeRecordPage,
  handleSizeChange: changeRecordSize,
  resultVersion: recordVersion,
} = useCrudList<ArchiveBoxRecord, typeof defaultRecordFilters>({
  defaultQuery: defaultRecordFilters,
  defaultPageSize: 20,
  immediate: false,
  session: { ...session, onReset: () => { recordsError.value = '' } },
  fetchApi: async (params, { isCurrent, signal }) => {
    if (isCurrent()) {
      submittedRecords = { ...params }
      recordsError.value = ''
    }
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
  value: number | string
  note?: string
  icon: string
  tone: MetricTone
  valueTone?: MetricValueTone
}

const metricCards = computed<MetricCard[]>(() => [
  {
    label: '装箱病案',
    value: summary.value?.totalRecords ?? '未知',
    icon: 'i-lucide:folder-archive',
    tone: 'blue',
  },
  {
    label: '已用箱数',
    value: summary.value?.totalBoxes ?? '未知',
    icon: 'i-lucide:package',
    tone: 'green',
  },
  {
    label: '缺失病案',
    value: summary.value?.missingCount ?? '未知',
    icon: 'i-lucide:file-question',
    tone: 'danger',
    valueTone: (summary.value?.missingCount ?? 0) > 0 ? 'danger' : 'default',
  },
  {
    label: '异常记录',
    value: summary.value?.abnormalCount ?? '未知',
    icon: 'i-lucide:triangle-alert',
    note: '缺失、错箱、冲突及其他异常',
    tone: 'amber',
    valueTone: (summary.value?.abnormalCount ?? 0) > 0 ? 'warning' : 'default',
  },
])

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

function handleSearch() {
  recordOrigin.value = undefined
  return searchRecords()
}

function resetFilters() {
  recordOrigin.value = undefined
  return resetRecords()
}

async function openBox(boxNo: string, rowId?: number) {
  if (!canRead.value || loading.value) { return }
  const fromList = activeView.value === 'boxes'
  if (fromList) { sourceBox.value = boxNo }
  else if (!sourceBox.value && !recordOrigin.value && submittedRecords) {
    recordOrigin.value = { submitted: submittedRecords, draft: { ...filters }, total: total.value, rowId, boxNo }
  }
  activeView.value = 'records'
  // 箱号是独立查询入口，不能把上一次明细的筛选草稿一起提交。
  Object.assign(filters, defaultRecordFilters, { boxNo })
  const pending = searchRecords()
  if (fromList || recordOrigin.value) {
    await nextTick()
    const panel: HTMLElement | undefined = resultsPanel.value?.$el
    // 同表切换时表格可能会复用原箱号按钮，让键盘操作也能直接返回。
    const focused = document.activeElement
    if (panel?.isConnected && (focused === document.body || (focused?.matches('.box-link') && panel.contains(focused)))) {
      panel.querySelector<HTMLButtonElement>('.archive-box-return')?.focus()
    }
  }
  await pending
}

async function returnToRecords() {
  const origin = recordOrigin.value
  if (!origin || !canRead.value || activeView.value !== 'records' || disposed) { return }
  recordOrigin.value = undefined
  const view = viewGeneration
  const key = session.key()
  const { page: previousPage, size: previousSize, ...query } = origin.submitted
  // 同时还原总数，防止分页器按箱内条数把原页码截回第一页。
  total.value = origin.total
  page.value = previousPage
  size.value = previousSize
  Object.assign(filters, query)
  // useCrudList 同步截取提交参数。未提交输入只回到输入框，失败重试仍使用提交快照。
  const pending = loadRecords()
  const submitted = submittedRecords
  Object.assign(filters, origin.draft)
  await pending
  await nextTick()
  const panel: HTMLElement | undefined = resultsPanel.value?.$el
  if (!panel?.isConnected || view !== viewGeneration || key !== session.key() || !canRead.value
    || submitted !== submittedRecords || document.activeElement !== document.body) { return }
  const link = Array.from(panel.querySelectorAll<HTMLButtonElement>('.box-link')).find(button =>
    origin.rowId != null ? button.dataset.rowId === String(origin.rowId) : button.title === origin.boxNo)
  const target = link ?? panel.querySelector<HTMLElement>(recordsError.value ? '.app-error button' : '#archive-bah')
  target?.focus()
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

function ownsEdit() {
  return !disposed && canEdit.value && userStore.sharedSessionIsCurrent()
}

function openCreate() {
  if (!ownsEdit() || submitting.value || deleting.value) { return }
  editRequest++
  resetForm()
  dialogVisible.value = true
}

async function openEdit(selected: ArchiveBoxRecord) {
  if (!ownsEdit() || submitting.value || deleting.value || !selected.id) { return }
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
  if (!ownsEdit() || request !== editRequest || view !== viewGeneration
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
  if (!ownsEdit() || !dialogVisible.value || submitting.value || deleting.value) { return }
  const payload = buildPayload()
  if (!payload) { return }
  const id = editingId.value
  const token = operationGeneration
  const current = () => ownsEdit() && operationGeneration === token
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
    if (operationGeneration === token) { submitting.value = false }
  }
}

async function removeRecord(row: ArchiveBoxRecord) {
  const id = row.id
  if (!id || !ownsEdit() || deleting.value || submitting.value || loading.value || activeView.value !== 'records') { return }
  const expectedVersion = row.editVersion
  if (!expectedVersion) {
    ElMessage.warning('缺少装箱记录版本，请刷新页面后重新核对')
    await loadRecords()
    return
  }
  const token = operationGeneration
  const view = viewGeneration
  const version = recordVersion.value
  const current = () => ownsEdit() && operationGeneration === token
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
    if (operationGeneration === token) { deleting.value = false }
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
  if (view === 'boxes') {
    sourceBox.value = ''
    recordOrigin.value = undefined
  }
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
  batchOpen.value = false
  submittedRecords = undefined
  recordOrigin.value = undefined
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
      <template v-if="canRead" #badge>
        <MrrSummaryDialog
          title="装箱数据概览"
          description="前四项为全部装箱数据，下方两项对应当前视图和已提交的筛选。"
          :busy="summaryQuery.loading.value || loading"
          :message="summaryError ? '装箱概况不可用，请关闭后重试。' : error ? '当前列表不可用，请关闭后重试。' : ''"
        >
          <MrrMetricCard v-for="card in metricCards" :key="card.label" v-bind="card" />
          <MrrMetricCard :label="activeView === 'records' ? '匹配装箱记录' : '匹配箱号数'" icon="i-lucide:search" tone="teal" :value="loading || error ? '未知' : resultCount" />
          <MrrMetricCard :label="activeView === 'records' ? '本页装箱记录' : '本页箱号数'" icon="i-lucide:list" tone="violet" :value="loading || error ? '未知' : activeRows.length" />
          <template #note>
            异常记录包含缺失、错箱、冲突及其他异常。缺失病案已计入异常记录，两者不能相加。
          </template>
        </MrrSummaryDialog>
      </template>
    </MrrPageHeader>

    <AppError v-if="summaryError" size="compact" :message="summaryError" @retry="loadSummary" />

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
        <el-button v-else-if="recordOrigin" class="archive-box-return" @click="returnToRecords">
          <FaIcon name="i-lucide:arrow-left" aria-hidden="true" />
          返回原查询
        </el-button>
      </template>
      <template #filters>
        <MrrFilterBar embedded :focus-ring="false" :tight-below="activeView === 'records' ? 1224 : 0" class="archive-filter-bar">
          <template v-if="activeView === 'records'">
            <div class="mrr-filter-field archive-filter__keyword mrr-filter-field--keyword">
              <el-input id="archive-keyword" v-model="filters.keyword" clearable aria-label="综合搜索" @keyup.enter="handleSearch">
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
              <el-input id="archive-box-number" v-model="filters.boxNo" :title="filters.boxNo" clearable aria-label="箱号" @keyup.enter="handleSearch">
                <template #prefix>
                  <label for="archive-box-number" class="mrr-filter-prefix">箱号</label>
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
          <template #actions="{ width }">
            <MrrFilterActionButton action="search" aria-label="查询" title="查询" :pending="loading" :busy="loading" @click="activeView === 'records' ? handleSearch() : searchBoxes()">
              <span v-if="width >= actionLabelWidth">查询</span>
            </MrrFilterActionButton>
            <MrrFilterActionButton action="reset" aria-label="重置" title="重置" :pending="loading" :busy="loading" @click="activeView === 'records' ? resetFilters() : resetBoxSearch()">
              <span v-if="width >= actionLabelWidth">重置</span>
            </MrrFilterActionButton>
          </template>
          <template #business>
            <el-button type="primary" plain :disabled="!canRead" @click="batchOpen = true">
              <FaIcon name="i-lucide:file-search" aria-hidden="true" />批量查档
            </el-button>
            <el-button v-if="canEdit" type="primary" plain :disabled="submitting || deleting" @click="openCreate">
              <FaIcon name="i-lucide:plus" aria-hidden="true" />新增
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
          <el-table-column label="实际箱号" min-width="156">
            <template #default="{ row }">
              <el-button
                v-if="row.boxNo"
                link
                type="primary"
                class="box-link mrr-table-text-link"
                :title="row.boxNo"
                :data-row-id="row.id"
                @click="openBox(row.boxNo, row.id)"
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

    <ArchiveBoxBatchLookup v-if="batchOpen && canRead" v-model="batchOpen" />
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
          <el-input v-model="form.bah" clearable placeholder="按原始病案号填写" />
        </el-form-item>
        <el-form-item label="上架号">
          <el-input v-model="form.sjh" clearable placeholder="按原值填写，保留前导零" />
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
/* 五个常用条件始终保留。宽屏给完整状态、八位编号及清除按钮留出空间。 */
.archive-filter-bar :deep(.archive-filter__keyword) {
  flex-basis: 180px;
}

.archive-filter-bar.mrr-filter-bar--adaptive :deep(.archive-filter__keyword) {
  flex-basis: 158px;
}

.archive-filter-bar:not(.mrr-filter-bar--narrow) :deep(.archive-filter__field) {
  flex: 1 1 146px;
  max-width: 160px;
}

.archive-filter-bar:not(.mrr-filter-bar--narrow) :deep(.archive-filter__status) {
  flex-basis: 160px;
  max-width: 176px;
}

.archive-filter-bar:not(.mrr-filter-bar--narrow) :deep(.archive-filter__box) {
  flex-basis: 196px;
  max-width: 208px;
}

/* 图标模式和图文模式保留相同的左右留白，不压缩按钮来容纳文字。 */
.archive-filter-bar.mrr-filter-bar :deep(.mrr-filter-bar__commands) {
  --mrr-button-padding-x: var(--mrr-button-padding-x-sm);
  --mrr-button-icon-gap: var(--mrr-field-icon-gap);
}

.archive-filter-bar :deep(.mrr-filter-bar__actions .el-button) {
  min-width: var(--mrr-control-height);
}

.archive-filter-bar.mrr-filter-bar :deep(.mrr-filter-bar__commands),
.archive-filter-bar.mrr-filter-bar :deep(.mrr-filter-bar__actions),
.archive-filter-bar.mrr-filter-bar :deep(.mrr-filter-bar__business) {
  column-gap: var(--mrr-field-icon-gap);
}

/* 1280px 展开侧栏并保留滚动条后可用约 950px。留出框内标签、完整编号和清除按钮的空间。 */
.archive-filter-bar.mrr-filter-bar--tight :deep(.el-input__prefix-inner > :last-child) {
  margin-inline-end: var(--mrr-space-1);
}

.archive-filter-bar.mrr-filter-bar--tight :deep(.el-input__suffix-inner > .el-input__clear) {
  margin-inline-start: 0;
}

.archive-filter-bar.mrr-filter-bar--tight :deep(.el-select__wrapper) {
  gap: var(--mrr-space-1);
}

.archive-filter-bar.mrr-filter-bar--tight :deep(.archive-filter__keyword) {
  flex-basis: 108px;
}

.archive-filter-bar.mrr-filter-bar--tight :deep(.archive-filter__field) {
  flex-basis: 128px;
}

.archive-filter-bar.mrr-filter-bar--tight :deep(.archive-filter__status) {
  flex-basis: 152px;
}

.archive-filter-bar.mrr-filter-bar--tight :deep(.archive-filter__box) {
  flex-basis: 152px;
}

.archive-filter-bar.mrr-filter-bar--narrow :deep(.archive-filter__status),
.archive-filter-bar.mrr-filter-bar--narrow :deep(.archive-filter__box) {
  grid-column: 1 / -1;
}

@media (max-width: 389px) {
  .archive-filter-bar.mrr-filter-bar--narrow :deep(.mrr-filter-field--code) {
    grid-column: 1 / -1;
  }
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
