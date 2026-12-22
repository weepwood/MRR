<script setup lang="ts">
import type { ImageAuditFilterParams } from '@/api/modules/logs'
/* eslint-disable antfu/if-newline, curly, style/indent-binary-ops, vue/singleline-html-element-content-newline */
import type { ImageAuditAnalytics, LogRecord } from '@/api/types'
import type { MrrTableAction } from '@/components/MrrTableActions/types'
import { useMediaQuery } from '@vueuse/core'
import { ElMessage } from 'element-plus'
import { computed, onMounted, onScopeDispose, ref, watch } from 'vue'
import { exportImageAuditLogs, getImageAuditAnalytics, getLogById, searchImageAuditLogs } from '@/api/modules/logs'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrDataTablePanel from '@/components/MrrDataTablePanel/index.vue'
import TablePagination from '@/components/MrrDataTablePanel/TablePagination.vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrFilterActionButton from '@/components/MrrFilterActionButton/index.vue'
import MrrFilterBar from '@/components/MrrFilterBar/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrTableActions from '@/components/MrrTableActions/index.vue'
import MrrUserSearchSelect from '@/components/MrrUserSearchSelect/index.vue'
import { useCrudList } from '@/composables/useCrudList'
import { useTableActionLayout } from '@/composables/useTableActionLayout'
import { httpStatusTone } from '@/constants/http-status'
import { useUserStore } from '@/store/modules/user'
import { rangePickerPopperOptions } from '@/ui/provider/picker-options'
import { formatDateTime } from '@/utils/display-format'
import { checkSessionPermission } from '@/utils/permission'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { tableSequenceColumn } from '@/utils/table-sequence'
import { actionLabel, actionOptions, protectedTarget, targetLabel } from './audit-display'
import AuditAnalytics from './components/AuditAnalytics.vue'

defineOptions({ name: 'ImageAuditPage' })

const userStore = useUserStore()
const canReadAudit = computed(() => userStore.isSessionVerified && checkSessionPermission(userStore.profile.roleCode, userStore.permissions, 'log:read'))
const detailVisible = ref(false)
const detailLoading = ref(false)
const detailError = ref('')
const detailTarget = ref<LogRecord | null>(null)
let detailGeneration = 0
let detailController: AbortController | undefined
let exportGeneration = 0
const isNarrowScreen = useMediaQuery('(max-width: 760px)')
const currentLog = ref<LogRecord | null>(null)
const error = ref('')
const analyticsError = ref('')
const analyticsLoading = ref(true)
const exportLoading = ref(false)

const detailActions: MrrTableAction[] = [{
  key: 'detail',
  label: '查看审计详情',
  icon: 'i-lucide:eye',
  tone: 'primary',
  placement: 'inline',
}]
const {
  maxInlineActions: detailMaxInlineActions,
  actionColumnWidth: detailActionColumnWidth,
} = useTableActionLayout(detailActions.length, 1)

function createEmptyAnalytics(): ImageAuditAnalytics {
  return {
    totalAccesses: 0,
    uniqueUsers: 0,
    uniqueTargets: 0,
    abnormalAccesses: 0,
    averageDurationMs: 0,
    trend: [],
    actionDistribution: [],
    topUsers: [],
    topTargets: [],
  }
}

const analytics = ref<ImageAuditAnalytics>(createEmptyAnalytics())
const statusOptions = [
  { label: '全部', value: '' },
  { label: '2xx', value: '2' },
  { label: '4xx', value: '4' },
  { label: '5xx', value: '5' },
  { label: '200', value: '200' },
  { label: '302', value: '302' },
  { label: '404', value: '404' },
]

interface AuditQuery {
  keyword: string
  username: string
  clientIp: string
  auditAction: string
  responseStatus: string
  timeRange: string[]
}

interface AuditIdentifiers {
  bah: string
  sjh: string
  idCard: string
}

function buildAuditParams(source: AuditQuery): ImageAuditFilterParams {
  const params: ImageAuditFilterParams = {}
  for (const [key, value] of Object.entries({
    keyword: source.keyword,
    username: source.username,
    clientIp: source.clientIp,
    auditAction: source.auditAction,
    responseStatus: source.responseStatus,
  })) {
    const trimmed = String(value || '').trim()
    if (trimmed) params[key as keyof ImageAuditFilterParams] = trimmed
  }
  if (source.timeRange?.length === 2) {
    params.startTime = source.timeRange[0]
    params.endTime = source.timeRange[1]
  }
  return params
}

function parseEncodedParams(value?: string) {
  const params = new URLSearchParams()
  if (!value) return params
  const source = value.startsWith('?') ? value.slice(1) : value
  for (const pair of source.split('&')) {
    const separator = pair.indexOf('=')
    if (separator < 0) continue
    const key = pair.slice(0, separator)
    const rawValue = pair.slice(separator + 1)
    try {
      params.set(decodeURIComponent(key.replaceAll('+', ' ')), decodeURIComponent(rawValue.replaceAll('+', ' ')))
    }
    catch {
      params.set(key, rawValue)
    }
  }
  return params
}

function parseJsonIdentifiers(body?: string) {
  if (!body?.trim().startsWith('{')) return {} as Record<string, unknown>
  try {
    return JSON.parse(body) as Record<string, unknown>
  }
  catch {
    return {} as Record<string, unknown>
  }
}

function auditIdentifiers(row?: LogRecord | null): AuditIdentifiers {
  if (!row) return { bah: '-', sjh: '-', idCard: '-' }
  const queryParams = parseEncodedParams(row.queryString)
  const body = parseJsonIdentifiers(row.requestBody)
  const target = String(row.auditTarget || '').trim()
  let bah = String(row.bah || queryParams.get('bah') || body.bah || '').trim()
  let sjh = String(row.sjh || queryParams.get('sjh') || body.sjh || '').trim()
  const idCard = String(
    row.patientId
      || queryParams.get('idCard')
      || queryParams.get('idcard')
      || queryParams.get('patientId')
      || queryParams.get('patientid')
      || body.idCard
      || body.idcard
      || body.patientId
      || body.patientid
      || '',
  ).trim()

  if (target && target !== 'search' && !protectedTarget(target)) {
    if (target.startsWith('sjh:')) {
      sjh ||= target.slice(4)
    }
    else if (target.includes(':')) {
      const [targetBah, targetSjh] = target.split(':', 2)
      bah ||= targetBah
      sjh ||= targetSjh
    }
    else {
      bah ||= target
    }
  }

  const display = (value: string) => protectedTarget(value) ? '已脱敏' : value || '-'
  return { bah: display(bah), sjh: display(sjh), idCard: display(idCard) }
}

type AdvancedKey = 'clientIp' | 'auditAction' | 'responseStatus'
const advancedKeys: AdvancedKey[] = ['clientIp', 'auditAction', 'responseStatus']
function advancedSnapshot(values: Partial<Record<AdvancedKey, unknown>>) {
  return advancedKeys.map(key => String(values[key] ?? '').trim())
}
// 分页和导出只使用已提交的条件，输入框中的草稿留给下一次查询。
const submittedFilters = ref<ImageAuditFilterParams>({})
const appliedAdvanced = ref<string[] | null>(null)

const {
  clearResults,
  list,
  total,
  loadedRowOffset,
  loading,
  resultVersion,
  pageNum,
  pageSize,
  query,
  loadData: loadListData,
  resetFilters: resetListFilters,
  handleSizeChange,
  handlePageChange,
} = useCrudList<LogRecord, AuditQuery>({
  session: { key: () => userStore.token, allowed: () => canReadAudit.value, onReset: resetAuditSession },
  fetchApi: async (params, { isCurrent }) => {
    error.value = ''
    try {
      const { page, size } = params
      const apiParams = submittedFilters.value
      const response = await searchImageAuditLogs({ ...apiParams, page, size }, userStore.token)
      if (isCurrent()) { appliedAdvanced.value = advancedSnapshot(apiParams) }
      return response
    }
    catch (err: unknown) {
      const message = err instanceof Error ? err.message : ''
      if (isCurrent() && isSessionAccessDenied(err)) {
        clearResults()
        error.value = message || '访问权限不足，请重试'
        return undefined
      }
      if (isCurrent()) { error.value = message || '加载失败'; appliedAdvanced.value = null }
      return { list: [], total: 0, page: 1, size: 20 }
    }
  },
  defaultQuery: { keyword: '', username: '', clientIp: '', auditAction: '', responseStatus: '', timeRange: [] },
  immediate: false,
})

const draftChanged = computed(() => JSON.stringify(buildAuditParams(query)) !== JSON.stringify(submittedFilters.value))
const rows = computed(() => list.value.map(row => ({ ...row, identifiers: auditIdentifiers(row) })))
const hasProtectedTargets = computed(() => list.value.some(row => protectedTarget(row.auditTarget ?? '')))
const advancedCount = computed(() => advancedSnapshot(query).filter(Boolean).length)
const appliedAdvancedCount = computed(() => appliedAdvanced.value?.filter(Boolean).length)
const advancedDirty = computed(() => appliedAdvanced.value !== null && JSON.stringify(advancedSnapshot(query)) !== JSON.stringify(appliedAdvanced.value))
let analyticsGeneration = 0
let disposed = false
function clearDetail() {
  detailGeneration++
  detailController?.abort()
  detailController = undefined
  detailLoading.value = false
  detailError.value = ''
  detailTarget.value = null
  currentLog.value = null
}
function resetAuditSession() {
  submittedFilters.value = {}
  appliedAdvanced.value = null
  analyticsGeneration++
  exportGeneration++
  analytics.value = createEmptyAnalytics()
  analyticsLoading.value = false
  analyticsError.value = ''
  error.value = ''
  exportLoading.value = false
  detailVisible.value = false
  clearDetail()
}
watch(detailVisible, (visible) => { if (!visible) clearDetail() }, { flush: 'sync' })
onScopeDispose(() => {
  disposed = true
  resetAuditSession()
})

async function loadAnalytics() {
  if (disposed || !canReadAudit.value) return
  const token = ++analyticsGeneration
  const isCurrent = () => !disposed && token === analyticsGeneration && canReadAudit.value
  analyticsLoading.value = true
  analyticsError.value = ''
  try {
    const res = await getImageAuditAnalytics(submittedFilters.value, userStore.token)
    if (!isCurrent()) return
    analytics.value = {
      totalAccesses: res.data?.totalAccesses ?? 0,
      uniqueUsers: res.data?.uniqueUsers ?? 0,
      uniqueTargets: res.data?.uniqueTargets ?? 0,
      abnormalAccesses: res.data?.abnormalAccesses ?? 0,
      averageDurationMs: res.data?.averageDurationMs ?? 0,
      trend: res.data?.trend ?? [],
      actionDistribution: res.data?.actionDistribution ?? [],
      topUsers: res.data?.topUsers ?? [],
      topTargets: res.data?.topTargets ?? [],
    }
  }
  catch (err: unknown) {
    if (!isCurrent()) return
    if (isSessionAccessDenied(err)) {
      clearResults()
      error.value = err instanceof Error ? err.message : '访问权限不足，请重试'
      analyticsError.value = error.value
      return
    }
    analytics.value = createEmptyAnalytics()
    analyticsError.value = err instanceof Error ? err.message : '分析数据加载失败'
  }
  finally {
    if (isCurrent()) analyticsLoading.value = false
  }
}

async function loadData() {
  submittedFilters.value = buildAuditParams(query)
  await Promise.all([loadListData(), loadAnalytics()])
}

async function handleSearch() {
  pageNum.value = 1
  await loadData()
}

function handleFilterEnter(event: Event | KeyboardEvent) {
  if (!(event instanceof KeyboardEvent) || event.isComposing || event.repeat) { return }
  event.preventDefault()
  void handleSearch()
}

async function resetFilters() {
  submittedFilters.value = {}
  await Promise.all([resetListFilters(), loadAnalytics()])
}

async function openDetail(row: LogRecord) {
  if (!canReadAudit.value || row.id == null) return
  clearDetail()
  const generation = detailGeneration
  const controller = new AbortController()
  detailController = controller
  detailTarget.value = row
  detailVisible.value = true
  detailLoading.value = true
  const isCurrent = () => !disposed && generation === detailGeneration && canReadAudit.value && detailVisible.value
  try {
    const res = await getLogById(row.id, controller.signal, userStore.token)
    if (!isCurrent()) return
    if (!res.data || String(res.data.id) !== String(row.id) || (row.requestId && res.data.requestId !== row.requestId)) throw new Error('Unexpected audit identity')
    currentLog.value = res.data
  }
  catch {
    if (isCurrent()) detailError.value = '无法读取审计详情，请重试'
  }
  finally {
    if (isCurrent()) { detailLoading.value = false; detailController = undefined }
  }
}
function retryDetail() {
  if (detailTarget.value) void openDetail(detailTarget.value)
}

function handleDetailAction(action: string, row: LogRecord) {
  if (action === 'detail') {
    void openDetail(row)
  }
}

async function exportAudit(scope: 'all' | 'user' | 'target', value?: string) {
  if (disposed || !canReadAudit.value || exportLoading.value) return
  if (scope === 'all' ? loading.value || error.value : analyticsLoading.value || analyticsError.value) return
  const generation = ++exportGeneration
  const isCurrent = () => !disposed && generation === exportGeneration && canReadAudit.value
  exportLoading.value = true
  try {
    const response = await exportImageAuditLogs({ ...submittedFilters.value, scope, value }, userStore.token)
    if (!isCurrent()) return
    const blob = response.data
    if (!(blob instanceof Blob)) throw new TypeError('导出接口未返回有效的文件数据')
    const disposition = String(response.headers?.['content-disposition'] || '')
    const matchedName = disposition.match(/filename=([^;]+)/i)?.[1]?.replaceAll('"', '')
    const filename = matchedName || `image-audit-${scope}-${Date.now()}.csv`
    const url = URL.createObjectURL(blob)
    const anchor = document.createElement('a')
    anchor.href = url
    anchor.download = filename
    document.body.appendChild(anchor)
    anchor.click()
    anchor.remove()
    URL.revokeObjectURL(url)
    ElMessage.success('审计数据已导出')
  }
  catch (err: unknown) {
    if (isCurrent()) ElMessage.error((err instanceof Error ? err.message : '') || '导出失败')
  }
  finally {
    if (isCurrent()) exportLoading.value = false
  }
}

onMounted(loadData)
</script>

<template>
  <MrrPageShell compact>
    <MrrPageHeader title="病案图片访问审计" description="按用户和访问目标追溯影像访问，导出已查询范围内的明细。">
      <template #actions>
        <el-button :loading="loading || analyticsLoading" @click="() => loadData()"><FaIcon name="i-lucide:refresh-cw" aria-hidden="true" />刷新</el-button>
      </template>
    </MrrPageHeader>

    <el-form label-position="top" @submit.prevent>
      <MrrFilterBar class="audit-filter-bar" :focus-ring="false" :advanced-count="advancedCount" :applied-advanced-count="appliedAdvancedCount" :advanced-dirty="advancedDirty">
        <el-form-item class="mrr-filter-field--keyword" label="关键字" for="audit-keyword"><el-input id="audit-keyword" v-model="query.keyword" clearable placeholder="病案号、上架号等" @keydown.enter="handleFilterEnter" /></el-form-item>
        <el-form-item label="访问时间" class="mrr-filter-field--datetime"><el-date-picker v-model="query.timeRange" aria-label="访问时间" type="datetimerange" :popper-options="rangePickerPopperOptions" range-separator="至" start-placeholder="开始时间" end-placeholder="结束时间" value-format="YYYY-MM-DD HH:mm:ss" format="YYYY-MM-DD HH:mm:ss" /></el-form-item>
        <el-form-item class="mrr-filter-field--keyword" label="用户" for="audit-username"><MrrUserSearchSelect id="audit-username" v-model="query.username" placeholder="搜索已存在用户名" @update:model-value="handleSearch" /></el-form-item>
        <template #advanced>
          <el-form-item label="客户端 IP" for="audit-client-ip"><el-input id="audit-client-ip" v-model="query.clientIp" clearable placeholder="127.0.0.1" @keydown.enter="handleFilterEnter" /></el-form-item>
          <el-form-item label="访问类型" for="audit-action"><el-select id="audit-action" v-model="query.auditAction" class="mrr-single-select" clearable placeholder="全部访问类型"><el-option v-for="item in actionOptions" :key="item.value" :label="item.label" :value="item.value" /></el-select></el-form-item>
          <el-form-item label="状态码" for="audit-status"><el-select id="audit-status" v-model="query.responseStatus" class="mrr-single-select" clearable placeholder="全部状态码"><el-option v-for="item in statusOptions" :key="item.label" :label="item.label" :value="item.value" /></el-select></el-form-item>
        </template>
        <template #actions><MrrFilterActionButton action="search" :pending="loading || analyticsLoading" :busy="loading" @click="handleSearch">查询</MrrFilterActionButton><MrrFilterActionButton action="reset" :pending="loading || analyticsLoading" :busy="loading" @click="resetFilters">重置</MrrFilterActionButton></template>
      </MrrFilterBar>
      <p v-if="draftChanged" class="draft-notice" role="status">
        筛选条件已修改。翻页和导出仍使用上次查询条件，请点击查询后再查看新结果。
      </p>
    </el-form>

    <el-alert v-if="analyticsError" type="error" show-icon :closable="false" :title="`分析数据加载失败：${analyticsError}`" />
    <AuditAnalytics v-else :analytics="analytics" :loading="analyticsLoading" @export-user="value => exportAudit('user', value)" @export-target="value => exportAudit('target', value)" />

    <MrrDataTablePanel title="最近访问明细" :loading="loading" :result-key="resultVersion">
      <!--
        页头原有一个「导出当前明细」，与这里的「导出明细」调用同一个导出（scope=all），两处同名不同字。
        只保留明细卡头这一处：导出的就是这张表的当前筛选结果，按钮应紧挨它的对象。
      -->
      <template #actions>
        <el-button :disabled="loading || !!error" :loading="exportLoading" @click="exportAudit('all')"><FaIcon name="i-lucide:download" aria-hidden="true" />导出当前明细</el-button>
      </template>
      <AppLoading v-if="loading && !list.length" type="table" :rows="8" />
      <AppError v-else-if="error" :message="error" @retry="loadListData" />
      <AppEmpty v-else-if="!list.length" description="暂无审计记录" />
      <el-table v-else :data="rows" stripe>
        <el-table-column v-bind="tableSequenceColumn(loadedRowOffset, list.length)" />
        <el-table-column prop="accessTime" label="访问时间" width="176"><template #default="{ row }">{{ formatDateTime(row.accessTime) }}</template></el-table-column>
        <el-table-column prop="username" label="用户" width="132" show-overflow-tooltip><template #default="{ row }">{{ row.username || '-' }}</template></el-table-column>
        <el-table-column v-if="hasProtectedTargets" label="脱敏目标" width="168" show-overflow-tooltip>
          <template #default="{ row }">{{ protectedTarget(row.auditTarget || '') ? targetLabel(row.auditTarget) : '-' }}</template>
        </el-table-column>
        <el-table-column prop="auditDescription" label="访问类型" min-width="194" class-name="mrr-table-status-column"><template #default="{ row }"><el-tag effect="plain">{{ row.auditDescription || actionLabel(row.auditAction) }}</el-tag></template></el-table-column>
        <el-table-column prop="responseStatus" label="状态码" width="92" class-name="mrr-table-status-column"><template #default="{ row }"><MrrStatusTag :tone="httpStatusTone(row.responseStatus)" :label="String(row.responseStatus || '-')" /></template></el-table-column>
        <el-table-column prop="executeTime" label="耗时(ms)" width="105" align="right" />
        <el-table-column prop="clientIp" label="客户端 IP" width="148" show-overflow-tooltip><template #default="{ row }"><span class="audit-mono">{{ row.clientIp || '-' }}</span></template></el-table-column>
        <el-table-column label="病案号" width="128" show-overflow-tooltip><template #default="{ row }">{{ row.identifiers.bah }}</template></el-table-column>
        <el-table-column label="上架号" width="128" show-overflow-tooltip><template #default="{ row }">{{ row.identifiers.sjh }}</template></el-table-column>
        <el-table-column label="身份证号" width="190" show-overflow-tooltip><template #default="{ row }"><span class="audit-mono">{{ row.identifiers.idCard }}</span></template></el-table-column>
        <el-table-column label="操作" :width="detailActionColumnWidth" fixed="right" align="center">
          <template #default="{ row }">
            <MrrTableActions
              :actions="detailActions"
              :max-inline="detailMaxInlineActions"
              @select="handleDetailAction($event, row)"
            />
          </template>
        </el-table-column>
      </el-table>
      <template #pagination>
        <TablePagination :page="pageNum" :size="pageSize" :total="total" @size-change="handleSizeChange" @page-change="handlePageChange" />
      </template>
    </MrrDataTablePanel>

    <MrrDialog v-model="detailVisible" align-center title="审计详情" sizing="detail" width="min(820px, 92vw)" class="audit-detail" :destroy-on-close="false" :footer="false">
      <AppLoading v-if="detailLoading" :cols="isNarrowScreen ? 1 : 2" :rows="isNarrowScreen ? 6 : 8" />
      <AppError v-else-if="detailError" :message="detailError" @retry="retryDetail" />
      <el-descriptions v-else-if="currentLog" direction="vertical" class="mrr-detail-descriptions" :column="isNarrowScreen ? 1 : 2" border>
        <el-descriptions-item label="Request ID">{{ currentLog.requestId || '-' }}</el-descriptions-item>
        <el-descriptions-item label="用户">{{ currentLog.username || '-' }}</el-descriptions-item>
        <el-descriptions-item label="访问类型">{{ currentLog.auditDescription || actionLabel(currentLog.auditAction) }}</el-descriptions-item>
        <el-descriptions-item v-if="currentLog.auditTarget && protectedTarget(currentLog.auditTarget)" label="脱敏目标">{{ targetLabel(currentLog.auditTarget) }}</el-descriptions-item>
        <el-descriptions-item label="病案号">{{ auditIdentifiers(currentLog).bah }}</el-descriptions-item>
        <el-descriptions-item label="上架号">{{ auditIdentifiers(currentLog).sjh }}</el-descriptions-item>
        <el-descriptions-item label="身份证号">{{ auditIdentifiers(currentLog).idCard }}</el-descriptions-item>
        <el-descriptions-item label="客户端 IP">{{ currentLog.clientIp || '-' }}</el-descriptions-item>
        <el-descriptions-item label="状态码">{{ currentLog.responseStatus || '-' }}</el-descriptions-item>
        <el-descriptions-item label="访问时间" :span="isNarrowScreen ? 1 : 2">{{ formatDateTime(currentLog.accessTime) }}</el-descriptions-item>
        <el-descriptions-item label="请求 URI" :span="isNarrowScreen ? 1 : 2">{{ currentLog.requestUri || '-' }}</el-descriptions-item>
        <el-descriptions-item label="接口模板" :span="isNarrowScreen ? 1 : 2">{{ currentLog.endpointTemplate || '-' }}</el-descriptions-item>
        <el-descriptions-item label="Referer" :span="isNarrowScreen ? 1 : 2">{{ currentLog.referer || '-' }}</el-descriptions-item>
        <el-descriptions-item label="查询参数" :span="isNarrowScreen ? 1 : 2">{{ currentLog.queryString || '-' }}</el-descriptions-item>
      </el-descriptions>
    </MrrDialog>
  </MrrPageShell>
</template>

<style scoped>
.draft-notice {
  margin: var(--mrr-space-2) 0 0;
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-tone-warning-ink);
}

/*
 * 三个主行条件（关键字、访问时间、用户）与查询/重置/高级筛选在桌面宽度下必须同排。
 * 默认基准 280+420+280 会占满整行并把命令组挤到第二行左对齐；在 1280px 及以上把
 * 两个关键字字段基准收到 148px、时间范围收到 360px 并允许它多占伸展空间（上限
 * 460px），1440px 下时间范围仍有约 400px。更窄的视口沿用默认换行与窄屏单列规则。
 */
@media (min-width: 1280px) {
  .audit-filter-bar :deep(.el-form-item.mrr-filter-field--keyword) {
    flex: 1 1 148px;
    width: 148px;
  }

  .audit-filter-bar :deep(.mrr-filter-bar__row .el-form-item.mrr-filter-field--datetime) {
    flex: 1 2 360px;
    width: 360px;
    max-width: 460px;
  }
}

:global(.audit-detail .el-descriptions__table) {
  table-layout: fixed;
}

:global(.audit-detail .el-descriptions__cell) {
  overflow-wrap: anywhere;
}

/* 身份证号（含掩码）与 IP 用等宽字体，逐行对齐，与患者管理页同一处理。 */
.audit-mono {
  font-family: var(--mrr-font-mono);
  font-size: var(--mrr-font-size-xs);
}
</style>
