<script setup lang="ts">
import type { TableInstance } from 'element-plus'
import type { ScanRecord } from '@/api/types'
import type { MrrTableAction } from '@/components/MrrTableActions/types'
import { useMediaQuery } from '@vueuse/core'
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { batchDownloadRecords, getScanCursor } from '@/api/modules/records'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrCursorPagination from '@/components/MrrCursorPagination/index.vue'
import MrrDataTablePanel from '@/components/MrrDataTablePanel/index.vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrFilterActionButton from '@/components/MrrFilterActionButton/index.vue'
import MrrFilterBar from '@/components/MrrFilterBar/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import MrrTableActions from '@/components/MrrTableActions/index.vue'
import { useTableDetailFocus } from '@/components/MrrTableActions/useTableDetailFocus'
import MrrWorkspaceSwitch from '@/components/MrrWorkspaceSwitch/index.vue'
import { useDesktopTableViewport } from '@/composables/useDesktopTableViewport'
import { useListFilterCache } from '@/composables/useListFilterCache'
import { useTableActionLayout } from '@/composables/useTableActionLayout'
import { getMedicalRecordTypeLabel, MEDICAL_RECORD_TYPES } from '@/constants/medical-record-types'
import { migrationStatusTag } from '@/constants/migration-status'
import { useMenuStore } from '@/store/modules/menu'
import { useUserStore } from '@/store/modules/user'
import { downloadBlob } from '@/utils/file-download'
import { notify } from '@/utils/notification'
import { checkSessionPermission } from '@/utils/permission'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { tableSequenceColumn } from '@/utils/table-sequence'

defineOptions({ name: 'RecordsPage' })
const isNarrowScreen = useMediaQuery('(max-width: 760px)')

// 业务状态（非 CRUD 通用部分）
const downloading = ref(false)
const detailVisible = ref(false)
const currentRecord = ref<ScanRecord | null>(null)
const selectedIds = ref<(string | number)[]>([])
const MAX_BATCH_DOWNLOAD_COUNT = 200
const selectionLimitExceeded = computed(() => selectedIds.value.length > MAX_BATCH_DOWNLOAD_COUNT)
const tableRef = ref<TableInstance | null>(null)
const userStore = useUserStore()
const menu = useMenuStore()
const sessionEpoch = userStore.sessionEpoch
const { auth } = useAuth()
// 同一会话刷新个人资料也可能失去读取权，沿用菜单的管理员、继承权限和配置口径。
const canRead = computed(() => userStore.sessionEpoch === sessionEpoch && auth('record:read'))
const canDownload = computed(() => canRead.value
  && checkSessionPermission(userStore.profile?.roleCode, userStore.permissions, 'record:download'))
let pendingDownload: AbortController | undefined
function cancelDownload() {
  pendingDownload?.abort()
  pendingDownload = undefined
  downloading.value = false
}
watch(canDownload, (allowed) => {
  if (!allowed) { cancelDownload() }
}, { flush: 'sync' })
onBeforeUnmount(cancelDownload)
let disposed = false
function sessionIsCurrent() {
  return !disposed && canRead.value && userStore.sharedSessionIsCurrent()
}
const detailFocus = useTableDetailFocus(detailVisible, sessionIsCurrent)
function recordId(row: ScanRecord): string | number | undefined {
  const value: unknown = row.id
  if (typeof value === 'number' && Number.isSafeInteger(value) && value > 0) { return value }
  if (typeof value === 'string' && /^\d+$/.test(value) && /[1-9]/.test(value)) { return value }
}
function isSelectable(row: ScanRecord) { return recordId(row) !== undefined }

const error = ref('')

const typeOptions = [
  { label: '全部类型', value: '' },
  ...MEDICAL_RECORD_TYPES.map(item => ({
    label: item.label,
    value: String(item.value),
  })),
]

const recordActions: MrrTableAction[] = [
  {
    key: 'detail',
    label: '查看详情',
    icon: 'i-lucide:eye',
    tone: 'primary',
    placement: 'inline',
  },
]
const {
  maxInlineActions: recordMaxInlineActions,
  actionColumnWidth: recordActionColumnWidth,
} = useTableActionLayout(recordActions.length, 1)

// 大表按稳定 ID 游标读取，显示已加载范围，不把估算当精确总数。
const list = ref<ScanRecord[]>([])
const tableViewport = useDesktopTableViewport(tableRef, () => list.value)
// 原表保留到成功换页，同一实例替换行后也要按已选 ID 恢复勾选。
watch([tableRef, list], ([table, rows]) => {
  if (!table || !sessionIsCurrent()) { return }
  const ids = new Set(selectedIds.value.map(String))
  for (const row of rows) {
    const id = recordId(row)
    if (id !== undefined && ids.has(String(id))) { table.toggleRowSelection(row, true) }
  }
}, { flush: 'post' })
const loading = ref(false)
const pageNum = ref(1)
const pageSize = ref(20)
const query = reactive({ bah: '', brxh: '', sjh: '', openerNo: '', btype: '', legacyContains: false })
const appliedQuery = ref({ ...query })

// KeepAlive 瘦身：本页不再缓存组件实例（routes meta.cache: false），只保存筛选状态。
// setup 阶段读回上次离开时的 query / appliedQuery / pageSize，重挂载后 onMounted 的
// loadData 会按恢复后的已提交条件从第一批重新加载；游标栈（cursors）无法也不需要
// 恢复——跨批位置属于一次查询的临时状态，重新进入页面从第一批看起即可。
interface RecordsFilterSnapshot { query: typeof query, appliedQuery: typeof appliedQuery.value, pageSize: number }
const filterCache = useListFilterCache<RecordsFilterSnapshot>('records')
const cachedFilters = canRead.value ? filterCache.restore() : undefined
if (cachedFilters) {
  Object.assign(query, cachedFilters.query)
  appliedQuery.value = { ...cachedFilters.appliedQuery }
  if (Number.isSafeInteger(cachedFilters.pageSize) && cachedFilters.pageSize > 0) {
    pageSize.value = cachedFilters.pageSize
  }
}
watch(
  [() => ({ ...query }), appliedQuery, pageSize],
  () => {
    if (sessionIsCurrent()) { filterCache.save({ query: { ...query }, appliedQuery: { ...appliedQuery.value }, pageSize: pageSize.value }) }
  },
  { deep: true },
)
const unapplied = computed(() => JSON.stringify(query) !== JSON.stringify(appliedQuery.value))

// 主行留三个最常查的编号（病案号、上架号）与类型；病人序号、扫描人员这类低频条件
// 才折进高级筛选。计数只表示「填了几项」，不代表已提交（见 MrrFilterBar 的 props 注释）。
const advancedKeys = ['brxh', 'openerNo'] as const
function advancedSnapshot(values: typeof query) {
  return [...advancedKeys.map(key => values[key].trim()), values.legacyContains ? '1' : '']
}
const advancedCount = computed(() => advancedSnapshot(query).filter(Boolean).length)
const appliedAdvancedCount = computed(() => advancedSnapshot(appliedQuery.value).filter(Boolean).length)
const advancedDirty = computed(() => JSON.stringify(advancedSnapshot(query)) !== JSON.stringify(advancedSnapshot(appliedQuery.value)))
const appliedConditions = computed(() => ([
  ['病案号', appliedQuery.value.bah.trim()],
  ['病人序号', appliedQuery.value.brxh.trim()],
  ['上架号', appliedQuery.value.sjh.trim()],
  ['扫描人员', appliedQuery.value.openerNo.trim()],
  ['类型', appliedQuery.value.btype ? typeLabel(appliedQuery.value.btype) : ''],
] as const).filter(([, value]) => value))
// 用「·」分隔而不是「；」+ 冒号：条件再写成「病案号：00789508；类型：门诊」会变成
// 一层套一层的标签，念起来更绕；这一行也不再加「已提交」之类的前缀，直接就是条件本身。
// 没有条件时不写「全部记录」占位：那一行只是在说「没筛选」，表格自己就是全部记录。
const appliedSummary = computed(() => appliedConditions.value.map(([label, value]) => `${label} ${value}`).join(' · '))
// 条件摘要与「改过但没提交」的提示共用一个工具条；两者都没有时整行不渲染，
// 包括它下面那条分隔线——否则空行会横在筛选栏与表头之间，只制造噪音。
const hasQueryContext = computed(() => appliedConditions.value.length > 0 || appliedQuery.value.legacyContains || unapplied.value)
const cursors = ref<number[]>([0])
const cursorRowOffsets = ref<number[]>([0])
const loadedRowOffset = computed(() => cursorRowOffsets.value[pageNum.value - 1] ?? 0)
const nextCursor = ref<number | undefined>()
const hasMore = ref(false)
const retryPage = ref(1)
let version = 0
let pendingRead: AbortController | undefined

// 翻批只请求目标页。当前行、游标与序号偏移是同一份成功结果，不能提前切换。
async function loadData(target = 1) {
  if (!sessionIsCurrent()) { return }
  const forward = target === pageNum.value + 1
  const cursor = forward ? nextCursor.value : cursors.value[target - 1]
  const offset = forward ? loadedRowOffset.value + list.value.length : cursorRowOffsets.value[target - 1]
  if (cursor == null || offset == null) { return }

  const current = ++version
  pendingRead?.abort()
  const controller = new AbortController()
  pendingRead = controller
  loading.value = true
  error.value = ''
  try {
    const submitted = appliedQuery.value
    const filters = { bah: submitted.bah.trim() || undefined, sjh: submitted.sjh.trim() || undefined, brxh: submitted.brxh.trim() || undefined, openerNo: submitted.openerNo.trim() || undefined, btype: submitted.btype ? Number(submitted.btype) : undefined }
    const res = await getScanCursor(filters, cursor, pageSize.value, submitted.legacyContains, controller.signal)
    if (current !== version || !sessionIsCurrent()) { return }
    const page = res.data
    if (!page || !Array.isArray(page.list) || page.list.length > pageSize.value || typeof page.hasMore !== 'boolean') {
      throw new Error('记录响应格式异常，请重试')
    }
    let last = cursor
    for (const row of page.list) {
      if (row?.id == null || !Number.isSafeInteger(row.id) || row.id <= last) {
        throw new Error('记录顺序异常，请重新查询')
      }
      last = row.id
    }
    if (page.hasMore && (!page.list.length || page.nextCursorId !== last)) {
      throw new Error('记录游标异常，请重新查询')
    }
    // 只截断失效的后续历史，顺序翻页不再复制全部游标。
    cursors.value.length = target - 1
    cursorRowOffsets.value.length = target - 1
    cursors.value.push(cursor)
    cursorRowOffsets.value.push(offset)
    pageNum.value = target
    list.value = page.list.slice()
    hasMore.value = page.hasMore
    nextCursor.value = page.hasMore ? page.nextCursorId : undefined
  }
  catch (exception) {
    if (current !== version || !sessionIsCurrent()) { return }
    retryPage.value = target
    if (isSessionAccessDenied(exception)) { clearProtectedResults() }
    const message = exception instanceof Error && exception.message ? exception.message : '记录读取失败'
    error.value = list.value.length ? `第 ${target} 页读取失败，仍显示第 ${pageNum.value} 页。${message}` : message
  }
  finally {
    if (pendingRead === controller) { pendingRead = undefined }
    if (current === version && sessionIsCurrent()) { loading.value = false }
  }
}
function clearResults() {
  list.value = []
  pageNum.value = 1
  cursors.value = [0]
  cursorRowOffsets.value = [0]
  hasMore.value = false
  nextCursor.value = undefined
  retryPage.value = 1
}
function reloadFirstBatch() {
  // 新查询或每批条数变化时旧行不再代表当前口径，不能留在新条件下。
  clearResults()
  void loadData()
}
function clearSelectedRows() {
  selectedIds.value = []
  tableRef.value?.clearSelection()
}
function handleSearch() {
  // 新查询口径：点「查询」意味着换了一组结果集，旧选择的行可能已不在结果中，
  // 继续保留会让批量下载下到用户当前看不到的行，因此仅在此处（与 resetFilters）清空已选；
  // 同一查询内的翻批不清空，见 loadData 注释。
  clearSelectedRows()
  appliedQuery.value = { ...query }
  reloadFirstBatch()
}
function resetFilters() {
  // 重置同样是新查询：经 handleSearch 统一清空已选，避免两处口径漂移。
  Object.assign(query, { bah: '', brxh: '', sjh: '', openerNo: '', btype: '', legacyContains: false })
  handleSearch()
}
const maxReachablePage = computed(() => pageNum.value + (hasMore.value && nextCursor.value != null ? 1 : 0))
function jumpToPage(target: number) {
  if (loading.value || !Number.isSafeInteger(target) || target < 1 || target > maxReachablePage.value || target === pageNum.value) { return }
  void loadData(target)
}
onMounted(() => loadData())
onBeforeUnmount(() => { disposed = true; version++; pendingRead?.abort() })
function clearProtectedResults() {
  detailFocus.clear()
  clearSelectedRows()
  clearResults()
  currentRecord.value = null
  detailVisible.value = false
}
watch(canRead, (allowed) => {
  if (allowed) {
    void loadData()
    return
  }
  version++
  pendingRead?.abort()
  clearProtectedResults()
  filterCache.clear()
  loading.value = false
  error.value = ''
  Object.assign(query, { bah: '', brxh: '', sjh: '', openerNo: '', btype: '', legacyContains: false })
  appliedQuery.value = { ...query }
}, { flush: 'sync' })

function handleSelectionChange(rows: ScanRecord[]) {
  if (loading.value || !list.value.length || !sessionIsCurrent()) { return }
  const visibleIds = new Set(list.value.map(recordId).filter(id => id !== undefined).map(String))
  const selection = new Map(selectedIds.value.filter(id => !visibleIds.has(String(id))).map(id => [String(id), id]))
  for (const row of rows) {
    const id = recordId(row)
    if (id !== undefined && visibleIds.has(String(id))) { selection.set(String(id), id) }
  }
  selectedIds.value = [...selection.values()]
}

function openDetail(row: ScanRecord) {
  currentRecord.value = row
  detailVisible.value = true
}

function handleRecordAction(action: string, row: ScanRecord) {
  if (action === 'detail' && !loading.value && sessionIsCurrent()) {
    openDetail(row)
  }
}

// The synchronous scan endpoint writes an un-commented ZIP with one file per selected ID.
// Only read the fixed end record, never inflate medical images in the browser.
async function hasBatchDirectory(blob: Blob, count: number) {
  if (!(blob instanceof Blob) || blob.size < 22) { return false }
  const end = new DataView(await blob.slice(-22).arrayBuffer())
  const length = end.getUint32(12, true)
  const offset = end.getUint32(16, true)
  return end.getUint32(0, true) === 0x06054B50 && end.getUint32(4, true) === 0
    && end.getUint16(8, true) === count && end.getUint16(10, true) === count
    && end.getUint16(20, true) === 0 && length >= count * 46 && offset >= count * 30
    && offset + length === blob.size - 22
}

async function handleBatchDownload() {
  if (!canDownload.value || loading.value || error.value || downloading.value || !list.value.length || !sessionIsCurrent()) { return }
  if (!selectedIds.value.length) {
    notify.warning('请先选择要下载的记录')
    return
  }

  if (selectionLimitExceeded.value) {
    notify.warning(`每次最多下载 ${MAX_BATCH_DOWNLOAD_COUNT} 条记录，请减少选择数量`)
    return
  }
  const ids = [...selectedIds.value]
  const controller = new AbortController()
  pendingDownload = controller
  const current = () => pendingDownload === controller && canDownload.value && sessionIsCurrent()
  downloading.value = true
  try {
    const blob = await batchDownloadRecords(ids, controller.signal)
    if (!current()) { return }
    const complete = await hasBatchDirectory(blob, ids.length)
    if (!current()) { return }
    if (!complete) {
      notify.error('下载包不完整，请重新下载')
      return
    }
    downloadBlob(blob, `scan-batch-${Date.now()}.zip`)
    notify.success('批量下载已开始')
  }
  catch {
    if (current()) { notify.error('批量下载失败，请重试') }
  }
  finally {
    if (pendingDownload === controller) {
      pendingDownload = undefined
      downloading.value = false
    }
  }
}

function typeLabel(value?: number | string | null) {
  // 0 是已登记的暂未分类状态，不是缺失值，也不扩展可写类型字典。
  if (value === 0 || value === '0') { return '00-暂未分类' }
  return getMedicalRecordTypeLabel(value, '-')
}
</script>

<template>
  <MrrPageShell class="records-page">
    <MrrPageHeader
      title="扫描页数据"
      description="按完整编号检索，支持兼容包含查询；按批次读取，不统计全量总数。"
    >
      <template v-if="menu.hasWorkspaceSwitch('/records')" #workspace>
        <MrrWorkspaceSwitch workspace="scan" current="/records" />
      </template>
    </MrrPageHeader>

    <AppError v-if="!canRead" message="无权查看扫描记录" :retryable="false" />
    <MrrDataTablePanel v-else role="region" aria-label="扫描记录" :loading="loading && !!list.length" :result-key="list">
      <template #filters>
        <MrrFilterBar
          embedded :focus-ring="false" class="records-filter-bar"
          :advanced-count="advancedCount" :applied-advanced-count="appliedAdvancedCount" :advanced-dirty="advancedDirty"
        >
          <div class="mrr-filter-field records-filter__field mrr-filter-field--code">
            <el-input id="records-bah" v-model="query.bah" clearable aria-label="病案号" @keyup.enter="handleSearch">
              <template #prefix>
                <label for="records-bah" class="mrr-filter-prefix">病案号</label>
              </template>
            </el-input>
          </div>
          <div class="mrr-filter-field records-filter__field mrr-filter-field--code">
            <el-input id="records-sjh" v-model="query.sjh" clearable aria-label="上架号" @keyup.enter="handleSearch">
              <template #prefix>
                <label for="records-sjh" class="mrr-filter-prefix">上架号</label>
              </template>
            </el-input>
          </div>
          <div class="mrr-filter-field records-filter__field records-filter__field--type">
            <!--
              标签说明这是什么条件，placeholder 只补充格式或示例（DESIGN.md §4.3）。
              这里原先只有 placeholder「全部类型」，选中后字段名就消失了，与其余四个
              带常驻标签的输入框不是一套；补上标签后 placeholder 与标签语义重复，故置空。
            -->
            <el-select id="records-btype" v-model="query.btype" class="mrr-single-select" clearable placeholder="" aria-label="类型">
              <template #prefix>
                <label for="records-btype" class="mrr-filter-prefix">类型</label>
              </template>
              <el-option v-for="item in typeOptions" :key="item.value" :label="item.label" :value="item.value" />
            </el-select>
          </div>
          <!--
            低频条件收进折叠区：主行留病案号、上架号与类型，病人序号、扫描人员与
            「兼容包含查询」放在高级筛选里。折叠区不清值、不提交，计数只提示填了几项。
          -->
          <template #advanced>
            <div class="mrr-filter-field records-filter__field mrr-filter-field--code">
              <el-input id="records-brxh" v-model="query.brxh" clearable aria-label="病人序号" @keyup.enter="handleSearch">
                <template #prefix>
                  <label for="records-brxh" class="mrr-filter-prefix">病人序号</label>
                </template>
              </el-input>
            </div>
            <div class="mrr-filter-field records-filter__field mrr-filter-field--code">
              <el-input id="records-opener" v-model="query.openerNo" clearable aria-label="扫描人员" @keyup.enter="handleSearch">
                <template #prefix>
                  <label for="records-opener" class="mrr-filter-prefix">扫描人员</label>
                </template>
              </el-input>
            </div>
            <div class="mrr-filter-field records-filter__field mrr-filter-field--option">
              <el-checkbox id="records-legacy-contains" v-model="query.legacyContains" class="records-legacy-option">
                兼容包含查询
              </el-checkbox>
            </div>
          </template>
          <template #actions>
            <MrrFilterActionButton action="search" :pending="loading" :busy="loading" @click="handleSearch">
              查询
            </MrrFilterActionButton>
            <MrrFilterActionButton action="reset" :pending="loading" :busy="loading" @click="resetFilters">
              重置
            </MrrFilterActionButton>
          </template>
          <!--
            批量下载跟着「高级筛选」排在查询行末尾，与查询操作同一排，不再单独占表格
            上方的一行。它是「对已选行做的事」，与查询不在一个语境，所以用描边按钮
            靠行尾摆放（与数据交换页的导出按钮同一套写法），不跟「查询」抢主按钮。
          -->
          <template #business>
            <span class="records-batch-actions__count" role="status" title="同一次查询内跨批选择；新查询清空已选">已选 {{ selectedIds.length }} 条</span>
            <el-button :disabled="loading || !selectedIds.length" @click="clearSelectedRows">
              清空已选
            </el-button>
            <span v-if="selectionLimitExceeded" role="status">每次最多下载 {{ MAX_BATCH_DOWNLOAD_COUNT }} 条</span>
            <el-button type="primary" plain :loading="downloading" :disabled="!canDownload || loading || !!error || !list.length || !selectedIds.length || selectionLimitExceeded" @click="handleBatchDownload">
              <FaIcon name="i-lucide:download" aria-hidden="true" />
              批量下载
            </el-button>
          </template>
        </MrrFilterBar>
      </template>

      <template v-if="hasQueryContext" #toolbar>
        <!--
          工具条只回答一个问题：这批数据是按什么条件查出来的，所以只留一行条件摘要。
          没有条件时整行不渲染（连分隔线一起），不写「全部记录」占位——列表本来就是
          已提交的那一批，一句「没筛选」既没信息量又占掉一行。匹配方式只在真影响行为的
          兼容包含时以警示色出现在同一行；「精确编号」是默认值，写出来更没必要。批次与
          条数在底部游标分页里已经有了（页脚「本页 N 条」+ 页码），不在这里重复。
          批量下载在筛选栏，与查询同一排。
        -->
        <div class="records-query-context" aria-live="polite">
          <p v-if="appliedConditions.length || appliedQuery.legacyContains" class="records-query-context__applied">
            <strong v-if="appliedSummary">{{ appliedSummary }}</strong>
            <span v-if="appliedQuery.legacyContains" class="records-query-context__mode" title="兼容包含查询：较短关键词可能超时">兼容包含</span>
          </p>
          <p v-if="unapplied" class="records-query-context__pending">
            筛选条件已修改，点击“查询”后生效；翻批仍按上一次查询的条件。
          </p>
        </div>
      </template>

      <AppLoading v-if="loading && !list.length" type="table" :rows="8" />
      <AppEmpty v-else-if="!list.length && !error" description="当前条件未找到扫描记录" action-text="重置条件" @action="resetFilters" />
      <el-table
        v-else-if="list.length"
        ref="tableRef"
        v-bind="tableViewport"
        :data="list"
        row-key="id"
        stripe
        class="records-table"
        @select="handleSelectionChange"
        @select-all="handleSelectionChange"
      >
        <el-table-column type="selection" width="48" :selectable="isSelectable" />
        <el-table-column v-bind="tableSequenceColumn(loadedRowOffset, list.length)" />
        <!-- 短字段使用稳定宽度，文件名及目录弹性分配余量，窄屏保留原生横向滚动；列宽预算保证 1440px 下操作列完整可见。 -->
        <el-table-column prop="bah" label="病案号" width="104" show-overflow-tooltip />
        <el-table-column prop="brxh" label="病人序号" width="88" show-overflow-tooltip />
        <el-table-column prop="sjh" label="上架号" width="96" show-overflow-tooltip />
        <el-table-column prop="btype" label="类型" width="116" show-overflow-tooltip>
          <template #default="{ row }">
            {{ typeLabel(row.btype) }}
          </template>
        </el-table-column>
        <el-table-column prop="pages" label="页数" width="64" show-overflow-tooltip />
        <el-table-column prop="migrationStatus" label="迁移状态" min-width="120" class-name="mrr-table-status-column">
          <template #default="{ row }">
            <MrrStatusTag
              v-if="row.migrationStatus"
              :title="row.migrationStatus"
              v-bind="migrationStatusTag(row.migrationStatus)"
            />
            <span v-else class="text-muted">-</span>
          </template>
        </el-table-column>
        <el-table-column prop="openerNo" label="扫描人员" width="96" show-overflow-tooltip />
        <el-table-column prop="filename" label="文件名" min-width="168" show-overflow-tooltip />
        <el-table-column prop="folder" label="目录" min-width="96" show-overflow-tooltip />
        <el-table-column
          label="操作"
          :width="recordActionColumnWidth"
          fixed="right"
          align="center"
        >
          <template #default="{ row }">
            <MrrTableActions
              :key="row.id"
              :actions="recordActions"
              :max-inline="recordMaxInlineActions"
              @select="handleRecordAction($event, row)"
            />
          </template>
        </el-table-column>
      </el-table>
      <AppError v-if="error" :class="{ 'records-batch-error': list.length }" :size="list.length ? 'compact' : 'default'" :message="error" @retry="loadData(retryPage)" />

      <template #pagination>
        <MrrCursorPagination
          :page="pageNum"
          :max-reachable-page="maxReachablePage"
          :page-size="pageSize"
          :page-sizes="[10, 20, 50, 100]"
          :loading="loading"
          :can-previous="pageNum > 1"
          :can-next="hasMore"
          @jump="jumpToPage"
          @size-change="size => { pageSize = size; reloadFirstBatch() }"
        >
          <template #summary>
            <span v-if="list.length || (!loading && !error)">本页 {{ list.length }} 条</span>
          </template>
        </MrrCursorPagination>
      </template>
    </MrrDataTablePanel>

    <MrrDialog v-model="detailVisible" align-center title="记录详情" width="720px" :footer="false" :destroy-on-close="false" :close-on-click-overlay="false" @closed="detailFocus.restore">
      <el-descriptions v-if="currentRecord" direction="vertical" class="mrr-detail-descriptions" :column="isNarrowScreen ? 1 : 2" border>
        <el-descriptions-item label="病案号">
          {{ currentRecord.bah || '-' }}
        </el-descriptions-item>
        <el-descriptions-item label="病人序号">
          {{ currentRecord.brxh || '-' }}
        </el-descriptions-item>
        <el-descriptions-item label="上架号">
          {{ currentRecord.sjh || '-' }}
        </el-descriptions-item>
        <el-descriptions-item label="类型">
          {{ typeLabel(currentRecord.btype) }}
        </el-descriptions-item>
        <el-descriptions-item label="页数">
          {{ currentRecord.pages || '-' }}
        </el-descriptions-item>
        <el-descriptions-item label="扫描人员">
          {{ currentRecord.openerNo || '-' }}
        </el-descriptions-item>
        <el-descriptions-item label="上传标记">
          {{ currentRecord.uploadFlag === 0 ? '0' : currentRecord.uploadFlag || '-' }}
        </el-descriptions-item>
        <el-descriptions-item label="迁移状态">
          <MrrStatusTag
            v-if="currentRecord.migrationStatus"
            :title="currentRecord.migrationStatus"
            v-bind="migrationStatusTag(currentRecord.migrationStatus)"
          />
          <span v-else>-</span>
        </el-descriptions-item>
        <el-descriptions-item label="文件大小">
          {{ currentRecord.fileSize ? `${(currentRecord.fileSize / 1024).toFixed(1)} KB` : '-' }}
        </el-descriptions-item>
        <el-descriptions-item label="文件名" :span="isNarrowScreen ? 1 : 2">
          {{ currentRecord.filename || '-' }}
        </el-descriptions-item>
        <el-descriptions-item label="目录" :span="isNarrowScreen ? 1 : 2">
          {{ currentRecord.folder || '-' }}
        </el-descriptions-item>
        <el-descriptions-item label="MD5" :span="isNarrowScreen ? 1 : 2">
          {{ currentRecord.checksumMd5 || '-' }}
        </el-descriptions-item>
      </el-descriptions>
    </MrrDialog>
  </MrrPageShell>
</template>

<style scoped>
/* 长表翻批后让失败原因、重试按钮一起留在刚才分页器所在的视区。 */
@media (min-width: 761px) {
  .records-batch-error {
    flex-flow: row wrap;
    gap: var(--mrr-space-2);
  }

  .records-batch-error :deep(.app-error-icon),
  .records-batch-error :deep(.app-error-text) {
    margin-bottom: 0;
  }
}

.records-legacy-option {
  height: var(--mrr-input-height);
  min-height: var(--mrr-input-height);
  margin-right: 0;
  white-space: nowrap;
}

.records-query-context {
  display: grid;
  flex: 1 1 320px;
  gap: var(--mrr-space-1);
  min-width: 0;
  font-size: var(--mrr-font-size-sm);
  line-height: 1.5;
  color: var(--mrr-muted-foreground);

  /* break-word 而不是 anywhere：只在整词放不下时才断，不会把「01-病案首页」拦腰截断。 */
  overflow-wrap: break-word;
}

.records-query-context p {
  margin: 0;
}

/* 一段普通行内文本：条件按词自然折行，兼容包含小标跟在末尾。
 * 不用 flex——flex 会把每个条件当成独立块，短条件会被拆成参差的几行。 */
.records-query-context__applied strong {
  font-weight: var(--mrr-font-weight-label);
  color: var(--mrr-foreground);
}

/* 兼容包含会改变匹配语义、也可能超时：用警示色小标挂在这一行末尾。 */
.records-query-context__mode {
  display: inline-block;
  padding: 0 6px;
  margin-left: var(--mrr-space-2);
  font-size: var(--mrr-font-size-xs);
  line-height: 1.5;
  color: var(--mrr-tone-warning);
  white-space: nowrap;
  background: var(--mrr-tone-warning-soft);
  border: 1px solid var(--mrr-tone-warning-border);
  border-radius: var(--mrr-radius-pill);
}

/* 批量下载与「已选 N 条」现在放在筛选栏的 #business 槽里（与查询同一排），
 * 间距由该槽的 gap 提供，这里只负责文字样式。 */
.records-batch-actions__count {
  font-size: var(--mrr-font-size-sm);
  font-variant-numeric: tabular-nums;
  color: var(--mrr-muted-foreground);
  white-space: nowrap;
}

/*
 * 类型下拉带常驻标签后，标签占掉了值的一部分空间：默认 144px、--code 160px 都放不下
 * 最长的「04-术后病程录」（需约 166px），值被截成「04-术后病…」。筛选条件被截断会让人
 * 判断错当前条件，所以这里比同排的编号字段宽一档。
 *
 * 主行现在是病案号 160 + 上架号 160 + 类型 172 + 查询/重置/高级筛选 267 + 已选与
 * 批量下载 162，加上间距共约 961px；1440 视口的内容区 1126px 仍能单行放下。窗口更窄
 * （约 1300 以下）时命令组整体换到第二行：查询在左、已选与批量下载在右，
 * 单独把业务组留下来那半行空白不会再出现（见 MrrFilterBar 的 __commands 注释）。
 */
.records-filter-bar :deep(.records-filter__field--type) {
  flex: 0 1 172px;
  width: 172px;
}

.records-query-context__pending {
  padding-left: var(--mrr-space-2);
  color: var(--mrr-foreground);
  border-left: 3px solid var(--mrr-tone-warning);
}

.text-muted {
  color: var(--text-secondary);
}
</style>
