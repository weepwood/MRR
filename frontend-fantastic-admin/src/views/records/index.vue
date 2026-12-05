<script setup lang="ts">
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
import MrrFilterActionButton from '@/components/MrrFilterActionButton/index.vue'
import MrrFilterBar from '@/components/MrrFilterBar/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import MrrTableActions from '@/components/MrrTableActions/index.vue'
import { useListFilterCache } from '@/composables/useListFilterCache'
import { useTableActionLayout } from '@/composables/useTableActionLayout'
import { getMedicalRecordTypeLabel, MEDICAL_RECORD_TYPES } from '@/constants/medical-record-types'
import { migrationStatusTag } from '@/constants/migration-status'
import { useUserStore } from '@/store/modules/user'
import { notify } from '@/utils/notification'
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
const tableRef = ref<{ clearSelection: () => void, toggleRowSelection: (row: ScanRecord, selected: boolean) => void } | null>(null)
const userStore = useUserStore()
const sessionEpoch = userStore.sessionEpoch
let disposed = false
function sessionIsCurrent() {
  return !disposed && userStore.sessionEpoch === sessionEpoch
}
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
watch(tableRef, (table) => {
  if (!table || !sessionIsCurrent()) { return }
  const ids = new Set(selectedIds.value.map(String))
  for (const row of list.value) {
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
const cachedFilters = filterCache.restore()
if (cachedFilters) {
  Object.assign(query, cachedFilters.query)
  appliedQuery.value = { ...cachedFilters.appliedQuery }
  if (Number.isSafeInteger(cachedFilters.pageSize) && cachedFilters.pageSize > 0) {
    pageSize.value = cachedFilters.pageSize
  }
}
watch(
  [() => ({ ...query }), appliedQuery, pageSize],
  () => filterCache.save({ query: { ...query }, appliedQuery: { ...appliedQuery.value }, pageSize: pageSize.value }),
  { deep: true },
)
const unapplied = computed(() => JSON.stringify(query) !== JSON.stringify(appliedQuery.value))
const appliedSummary = computed(() => {
  const fields = [
    ['病案号', appliedQuery.value.bah.trim()],
    ['病人序号', appliedQuery.value.brxh.trim()],
    ['上架号', appliedQuery.value.sjh.trim()],
    ['扫描人员', appliedQuery.value.openerNo.trim()],
    ['类型', appliedQuery.value.btype ? typeLabel(appliedQuery.value.btype) : ''],
  ]
  return fields.filter(([, value]) => value).map(([label, value]) => `${label}：${value}`).join('；') || '全部记录'
})
const cursors = ref<number[]>([0])
const cursorRowOffsets = ref<number[]>([0])
const loadedRowOffset = computed(() => cursorRowOffsets.value[pageNum.value - 1] ?? 0)
const nextCursor = ref<number | undefined>()
const hasMore = ref(false)
let version = 0
async function loadData() {
  if (!sessionIsCurrent()) { return }
  const current = ++version
  loading.value = true
  list.value = []
  // 勾选只保存记录 ID，不依赖会在加载/错误/空态中销毁的表格实例。
  error.value = ''
  hasMore.value = false
  nextCursor.value = undefined
  try {
    const submitted = appliedQuery.value
    const filters = { bah: submitted.bah.trim() || undefined, sjh: submitted.sjh.trim() || undefined, brxh: submitted.brxh.trim() || undefined, openerNo: submitted.openerNo.trim() || undefined, btype: submitted.btype ? Number(submitted.btype) : undefined }
    const cursor = cursors.value[pageNum.value - 1] || 0
    const res = submitted.legacyContains
      ? await getScanCursor(filters, cursor, pageSize.value, true)
      : await getScanCursor(filters, cursor, pageSize.value)
    if (current !== version || !sessionIsCurrent()) { return }
    if (!Array.isArray(res.data?.list)) { throw new Error('记录响应格式异常，请重试') }
    list.value = res.data.list
    hasMore.value = res.data.hasMore
    nextCursor.value = res.data.nextCursorId
    cursors.value = cursors.value.slice(0, pageNum.value)
    cursorRowOffsets.value = cursorRowOffsets.value.slice(0, pageNum.value)
  }
  catch (exception) {
    if (current === version && sessionIsCurrent()) { error.value = exception instanceof Error ? exception.message : '记录读取失败'; list.value = []; hasMore.value = false }
  }
  finally {
    if (current === version && sessionIsCurrent()) { loading.value = false }
  }
}
function reloadFirstBatch() {
  pageNum.value = 1
  cursors.value = [0]
  cursorRowOffsets.value = [0]
  hasMore.value = false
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
  if (target === pageNum.value + 1) {
    if (!hasMore.value || nextCursor.value == null) { return }
    cursors.value[pageNum.value] = nextCursor.value
    cursorRowOffsets.value[pageNum.value] = loadedRowOffset.value + list.value.length
  }
  if (cursors.value[target - 1] === undefined) { return }
  pageNum.value = target
  void loadData()
}
onMounted(loadData)
onBeforeUnmount(() => { disposed = true; version++ })
watch(() => userStore.sessionEpoch, () => {
  version++
  clearSelectedRows()
  list.value = []
  currentRecord.value = null
  detailVisible.value = false
  loading.value = false
  error.value = ''
  Object.assign(query, { bah: '', brxh: '', sjh: '', openerNo: '', btype: '', legacyContains: false })
  appliedQuery.value = { ...query }
}, { flush: 'sync' })

function handleSelectionChange(rows: ScanRecord[]) {
  if (loading.value || error.value || !sessionIsCurrent()) { return }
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
  if (action === 'detail') {
    openDetail(row)
  }
}

async function handleBatchDownload() {
  if (loading.value || error.value || downloading.value || !list.value.length || !sessionIsCurrent()) { return }
  if (!selectedIds.value.length) {
    notify.warning('请先选择要下载的记录')
    return
  }

  if (selectionLimitExceeded.value) {
    notify.warning(`每次最多下载 ${MAX_BATCH_DOWNLOAD_COUNT} 条记录，请减少选择数量`)
    return
  }
  downloading.value = true
  try {
    const result = await batchDownloadRecords([...selectedIds.value])
    if (!sessionIsCurrent()) { return }
    const blob = result instanceof Blob ? result : result?.data
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = `scan-batch-${Date.now()}.zip`
    link.click()
    URL.revokeObjectURL(url)
    notify.success('批量下载已开始')
  }
  catch (error: any) {
    if (sessionIsCurrent()) { notify.error(error?.message || '批量下载失败') }
  }
  finally {
    downloading.value = false
  }
}

function typeLabel(value: unknown) {
  return value ? getMedicalRecordTypeLabel(value as number | string) : '-'
}
</script>

<template>
  <MrrPageShell class="records-page">
    <MrrPageHeader
      title="记录管理"
      description="按完整编号检索，支持兼容包含查询；按批次读取，不统计全量总数。"
    />

    <MrrDataTablePanel title="扫描记录" description="按条件查询，结果按批次读取。">
      <template #filters>
        <MrrFilterBar embedded :focus-ring="false" class="records-filter-bar">
          <div class="mrr-filter-field records-filter__field mrr-filter-field--code">
            <el-input id="records-bah" v-model="query.bah" clearable aria-label="病案号" @keyup.enter="handleSearch">
              <template #prefix>
                <label for="records-bah" class="mrr-filter-prefix">病案号</label>
              </template>
            </el-input>
          </div>
          <div class="mrr-filter-field records-filter__field mrr-filter-field--code">
            <el-input id="records-brxh" v-model="query.brxh" clearable aria-label="病人序号" @keyup.enter="handleSearch">
              <template #prefix>
                <label for="records-brxh" class="mrr-filter-prefix">病人序号</label>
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
          <div class="mrr-filter-field records-filter__field mrr-filter-field--code">
            <el-input id="records-opener" v-model="query.openerNo" clearable aria-label="扫描人员" @keyup.enter="handleSearch">
              <template #prefix>
                <label for="records-opener" class="mrr-filter-prefix">扫描人员</label>
              </template>
            </el-input>
          </div>
          <div class="mrr-filter-field records-filter__field">
            <el-select id="records-btype" v-model="query.btype" class="mrr-single-select" clearable aria-label="类型" placeholder="全部类型">
              <el-option v-for="item in typeOptions" :key="item.value" :label="item.label" :value="item.value" />
            </el-select>
          </div>
          <div class="mrr-filter-field records-filter__field mrr-filter-field--option">
            <el-checkbox id="records-legacy-contains" v-model="query.legacyContains" class="records-legacy-option">
              兼容包含查询
            </el-checkbox>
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

      <template #toolbar>
        <div class="records-query-context" aria-live="polite">
          <p><strong>已提交条件：</strong>{{ appliedSummary }}</p>
          <p>匹配方式：{{ appliedQuery.legacyContains ? '兼容包含（较短关键词可能超时）' : '精确编号' }}</p>
          <p v-if="unapplied" class="records-query-context__pending">
            筛选条件已修改，点击“查询”后生效；翻批仍使用已提交条件。
          </p>
        </div>
        <!--
          批量下载作用于表格里勾选的行，放在表格工具条，紧挨着它操作的对象；
          原来放在页头，与勾选框隔着指标卡和筛选栏，用户不容易把两者联系起来。
        -->
        <div class="records-batch-actions">
          <div class="records-batch-summary" role="status" aria-label="当前批次概况">
            <span>第 <strong>{{ pageNum }}</strong> 批</span>
            <span>当前批 <strong>{{ list.length }}</strong> 条</span>
          </div>
          <span class="records-batch-actions__count" role="status" title="同一次查询内跨批选择；新查询清空已选">已选 {{ selectedIds.length }} 条</span>
          <span v-if="selectionLimitExceeded" role="status">每次最多下载 {{ MAX_BATCH_DOWNLOAD_COUNT }} 条</span>
          <el-button :disabled="!selectedIds.length" @click="clearSelectedRows">
            清空已选
          </el-button>
          <el-button type="primary" :loading="downloading" :disabled="loading || !!error || !list.length || !selectedIds.length || selectionLimitExceeded" @click="handleBatchDownload">
            <FaIcon name="i-lucide:download" aria-hidden="true" />
            批量下载
          </el-button>
        </div>
      </template>

      <AppLoading v-if="loading && !list.length" type="table" :rows="8" />
      <AppError v-else-if="error" :message="error" @retry="loadData" />
      <AppEmpty v-else-if="!list.length" description="当前条件未找到扫描记录" action-text="重置条件" @action="resetFilters" />
      <el-table
        v-else
        ref="tableRef"
        v-loading="loading"
        :data="list"
        row-key="id"
        stripe
        class="records-table"
        @select="handleSelectionChange"
        @select-all="handleSelectionChange"
      >
        <el-table-column type="selection" width="48" :selectable="isSelectable" />
        <el-table-column v-bind="tableSequenceColumn(loadedRowOffset, list.length)" />
        <!-- 短字段使用稳定宽度，文件名及目录弹性分配余量，窄屏保留原生横向滚动。 -->
        <el-table-column prop="bah" label="病案号" width="128" show-overflow-tooltip />
        <el-table-column prop="brxh" label="病人序号" width="112" show-overflow-tooltip />
        <el-table-column prop="sjh" label="上架号" width="120" show-overflow-tooltip />
        <el-table-column prop="filename" label="文件名" min-width="240" show-overflow-tooltip />
        <el-table-column prop="btype" label="类型" width="136" show-overflow-tooltip>
          <template #default="{ row }">
            {{ typeLabel(row.btype) }}
          </template>
        </el-table-column>
        <el-table-column prop="pages" label="页数" width="80" show-overflow-tooltip />
        <el-table-column prop="openerNo" label="扫描人员" width="112" show-overflow-tooltip />
        <el-table-column prop="folder" label="目录" min-width="140" show-overflow-tooltip />
        <el-table-column prop="migrationStatus" label="迁移状态" min-width="132" class-name="mrr-table-status-column">
          <template #default="{ row }">
            <MrrStatusTag
              v-if="row.migrationStatus"
              :title="row.migrationStatus"
              v-bind="migrationStatusTag(row.migrationStatus)"
            />
            <span v-else class="text-muted">-</span>
          </template>
        </el-table-column>
        <el-table-column
          label="操作"
          :width="recordActionColumnWidth"
          fixed="right"
          align="center"
        >
          <template #default="{ row }">
            <MrrTableActions
              :actions="recordActions"
              :max-inline="recordMaxInlineActions"
              @select="handleRecordAction($event, row)"
            />
          </template>
        </el-table-column>
      </el-table>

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
            <span v-if="!loading && !error">本页 {{ list.length }} 条</span>
          </template>
        </MrrCursorPagination>
      </template>
    </MrrDataTablePanel>

    <el-dialog v-model="detailVisible" align-center title="记录详情" width="720px" :close-on-click-modal="false">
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
          {{ currentRecord.uploadFlag || '-' }}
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
    </el-dialog>
  </MrrPageShell>
</template>

<style scoped>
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
  line-height: 1.6;
  color: var(--mrr-muted-foreground);
  overflow-wrap: anywhere;
}

.records-query-context p {
  margin: 0;
}

.records-batch-actions {
  display: flex;
  flex: 0 1 auto;
  flex-wrap: wrap;
  gap: var(--mrr-space-3);
  align-items: center;
}

.records-batch-summary {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: baseline;
  font-size: var(--mrr-font-size-sm);
  font-variant-numeric: tabular-nums;
  color: var(--mrr-muted-foreground);
}

.records-batch-summary strong {
  color: var(--mrr-foreground);
}

.records-batch-actions__count {
  font-size: var(--mrr-font-size-sm);
  font-variant-numeric: tabular-nums;
  color: var(--mrr-muted-foreground);
}

.records-query-context strong {
  color: var(--mrr-foreground);
}

.records-query-context__pending {
  padding-left: var(--mrr-space-2);
  color: var(--mrr-foreground);
  border-left: 3px solid var(--mrr-tone-warning);
}

@media (max-width: 760px) {
  .records-batch-actions {
    justify-content: space-between;
    width: 100%;
  }
}

.text-muted {
  color: var(--text-secondary);
}
</style>
