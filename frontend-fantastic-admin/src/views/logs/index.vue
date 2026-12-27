<script setup lang="ts">
import type { TableInstance } from 'element-plus'
import type { LogRecord, PaginatedResult } from '@/api/types'
import type { MrrTableAction } from '@/components/MrrTableActions/types'
/* eslint-disable antfu/if-newline, curly, vue/singleline-html-element-content-newline */
import { useMediaQuery } from '@vueuse/core'
import { computed, onBeforeUnmount, onDeactivated, ref, useTemplateRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getLogById, searchSystemLogs } from '@/api/modules/logs'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrDataTablePanel from '@/components/MrrDataTablePanel/index.vue'
import TablePagination from '@/components/MrrDataTablePanel/TablePagination.vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrFilterActionButton from '@/components/MrrFilterActionButton/index.vue'
import MrrFilterDateRange from '@/components/MrrFilterBar/FilterDateRange.vue'
import MrrFilterBar from '@/components/MrrFilterBar/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrTableActions from '@/components/MrrTableActions/index.vue'
import { useTableDetailFocus } from '@/components/MrrTableActions/useTableDetailFocus'
import MrrUserSearchSelect from '@/components/MrrUserSearchSelect/index.vue'
import { useCrudList } from '@/composables/useCrudList'
import { useDesktopTableViewport } from '@/composables/useDesktopTableViewport'
import { useInitialTableLayout } from '@/composables/useInitialTableLayout'
import { useTableActionLayout } from '@/composables/useTableActionLayout'
import { httpStatusTone } from '@/constants/http-status'
import { useUserStore } from '@/store/modules/user'
import useVisibleInterval from '@/utils/composables/useVisibleInterval'
import { copyText } from '@/utils/copy-text'
import { formatDateTime, isRedactedLogText } from '@/utils/display-format'
import { sameLogIdentity } from '@/utils/log-identity'
import { checkSessionPermission } from '@/utils/permission'
import { isPositiveBigintId } from '@/utils/positive-bigint-id'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { tableSequenceColumn } from '@/utils/table-sequence'
import UserOperationAudit from './UserOperationAudit.vue'

defineOptions({ name: 'LogsPage' })

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const canReadRuntimeErrors = computed(() => checkSessionPermission(
  userStore.profile.roleCode,
  userStore.permissions,
  'system:error:read',
))

const detailVisible = ref(false)
const resultsTable = useTemplateRef<TableInstance>('resultsTable')
useInitialTableLayout(resultsTable)
const isNarrowScreen = useMediaQuery('(max-width: 760px)')
const currentLog = ref<LogRecord | null>(null)
const repairActions = new Map([
  ['PROPOSED', '提交工单'],
  ['APPROVED', '审批通过'],
  ['APPLIED', '执行关联'],
  ['VERIFIED', '复验通过'],
  ['CANCELLED', '取消工单'],
  ['COMPENSATED', '补偿关联'],
  ['SUPERSEDED', '旧单被替代'],
])

function repairDescription(value: string) {
  const invalid = '工单事件格式异常，请按请求号核对原始审计记录'
  if (typeof value !== 'string' || value.length > 100) return invalid
  const entries = value.split(', ')
  if (entries.length > 2) return invalid
  if (entries.length === 2 && (!entries[0].startsWith('SUPERSEDED #') || !entries[1].startsWith('PROPOSED #'))) return invalid
  let previousId = ''
  const events: string[] = []
  for (const entry of entries) {
    const match = /^([A-Z]+) #(\d+)$/.exec(entry)
    if (!match || !repairActions.has(match[1]) || !isPositiveBigintId(match[2]) || previousId === match[2]) return invalid
    previousId = match[2]
    events.push(`${repairActions.get(match[1])} · 事件 #${match[2]}`)
  }
  return events.join('；')
}

const auditDescription = computed(() => {
  const log = currentLog.value
  const description = log?.auditDescription || '-'
  if (log?.auditAction === 'REPAIR_EVENT') return repairDescription(description)
  if (log?.auditAction !== 'EXPORT_TRANSFER') { return description }
  const parts = /^(WRITTEN|INTERRUPTED|NOT_STARTED) offset=(\d+) length=(\d+) written=(\d+) count=(RECORDED|READ_ONLY|UNCONFIRMED)$/.exec(description)
  if (!parts) { return description }
  const [, result, offset, length, written, count] = parts
  const status = result === 'WRITTEN' ? '服务端已写出' : result === 'INTERRUPTED' ? '传输中断' : '未开始写出'
  const counter = count === 'RECORDED' ? '已计入尝试' : count === 'READ_ONLY' ? '只读未计数' : '计数未确认'
  return `${status} · 偏移 ${offset} 字节 · 已写出 ${written} / ${length} 字节 · ${counter}。无法确认客户端收齐。`
})
const detailLoading = ref(false)
const detailError = ref('')
const detailTarget = ref<LogRecord | null>(null)
const canReadLogs = computed(() => userStore.isSessionVerified && checkSessionPermission(userStore.profile.roleCode, userStore.permissions, 'log:read'))
const detailFocus = useTableDetailFocus(detailVisible, () => canReadLogs.value && route.path === '/logs')
let detailGeneration = 0
let detailController: AbortController | undefined
const error = ref('')
const listStale = ref(false)

const methodOptions = ['GET', 'POST', 'PUT', 'DELETE', 'PATCH', 'OPTIONS']
const statusOptions = [
  { label: '全部', value: '' },
  { label: '2xx', value: '2' },
  { label: '4xx', value: '4' },
  { label: '5xx', value: '5' },
  { label: '200', value: '200' },
  { label: '401', value: '401' },
  { label: '403', value: '403' },
  { label: '404', value: '404' },
  { label: '500', value: '500' },
]

const logActions: MrrTableAction[] = [
  {
    key: 'detail',
    label: '查看详情',
    icon: 'i-lucide:eye',
    tone: 'primary',
    placement: 'inline',
  },
]
const {
  maxInlineActions: logMaxInlineActions,
  actionColumnWidth: logActionColumnWidth,
} = useTableActionLayout(logActions.length, 1)

interface LogsQuery {
  keyword: string
  username: string
  clientIp: string
  requestUri: string
  method: string
  responseStatus: string
  timeRange: string[]
}

const defaultQuery: LogsQuery = {
  keyword: '',
  username: '',
  clientIp: '',
  requestUri: '',
  method: '',
  responseStatus: '',
  timeRange: [],
}
const routeRequestId = computed(() => {
  const id = typeof route.query.requestId === 'string' ? route.query.requestId.trim() : ''
  return /^[0-9a-f]{16}$/.test(id) ? `request-id:${id}` : id
})
const linkedRequestId = ref(routeRequestId.value)

type AdvancedKey = 'clientIp' | 'requestUri' | 'method' | 'responseStatus'
const advancedKeys: AdvancedKey[] = ['clientIp', 'requestUri', 'method', 'responseStatus']
function advancedSnapshot(values: Partial<Record<AdvancedKey, unknown>>) {
  return advancedKeys.map(key => String(values[key] ?? '').trim())
}
const appliedAdvanced = ref<string[] | null>(null)

const { clearResults, list, total, loadedRowOffset, loading, resultVersion, pageNum, pageSize, query, handleSearch, handlePageChange, handleSizeChange, loadData } = useCrudList<
  LogRecord,
  LogsQuery
>({
  session: { resetQuery: defaultQuery, key: () => userStore.token, allowed: () => canReadLogs.value, onReset: () => { appliedAdvanced.value = null; error.value = ''; listStale.value = false; linkedRequestId.value = ''; closeDetail() } },
  fetchApi: async (params, { isCurrent, silent, signal }) => {
    const { page, size, keyword, username, clientIp, requestUri, method, responseStatus, timeRange } = params
    const apiParams: Parameters<typeof searchSystemLogs>[0] = { page, size }
    if (keyword?.trim()) apiParams.keyword = keyword.trim()
    if (username?.trim()) apiParams.username = username.trim()
    if (clientIp?.trim()) apiParams.clientIp = clientIp.trim()
    if (requestUri?.trim()) apiParams.requestUri = requestUri.trim()
    if (method) apiParams.method = method
    if (responseStatus) apiParams.responseStatus = responseStatus
    if (timeRange?.length === 2) {
      apiParams.startTime = timeRange[0]
      apiParams.endTime = timeRange[1]
    }
    try {
      const response = await searchSystemLogs(apiParams, userStore.token, { signal, silent })
      if (isCurrent()) {
        appliedAdvanced.value = advancedSnapshot(apiParams)
        error.value = ''
        listStale.value = false
      }
      return response
    }
    catch (e: unknown) {
      if (isCurrent() && isSessionAccessDenied(e)) {
        clearResults()
        error.value = e instanceof Error ? e.message : '访问权限不足，请重试'
        return undefined
      }
      if (isCurrent()) { listStale.value = silent && !!appliedAdvanced.value && !error.value }
      // 静默轮询失败返回 undefined：useCrudList 保留现有列表，不进空态/错误态。
      if (silent) { return undefined }
      const msg = e instanceof Error ? e.message : '加载日志记录失败'
      if (isCurrent()) { error.value = msg; appliedAdvanced.value = null }
      return { list: [], total: 0, page: 1, size: 20 } as PaginatedResult<LogRecord>
    }
  },
  defaultQuery: { ...defaultQuery, keyword: linkedRequestId.value },
})

// 静默刷新只替换数据，不打断用户当前阅读的位置。
const tableViewport = useDesktopTableViewport(resultsTable, resultVersion)

const advancedCount = computed(() => advancedSnapshot(query).filter(Boolean).length)
const appliedAdvancedCount = computed(() => appliedAdvanced.value?.filter(Boolean).length)
const advancedDirty = computed(() => appliedAdvanced.value !== null && JSON.stringify(advancedSnapshot(query)) !== JSON.stringify(appliedAdvanced.value))

function searchFromStart(keyword = '') {
  Object.assign(query, defaultQuery, { keyword, timeRange: [] })
  return handleSearch()
}

// 监听路径以覆盖两页之间携带同一个 Request ID 的跳转。
watch([() => route.path, routeRequestId], ([path, requestId]) => {
  if (path !== '/logs' || (!requestId && !linkedRequestId.value)) { return }
  linkedRequestId.value = requestId
  detailVisible.value = false
  void searchFromStart(requestId)
})

function locateOperation(id: string) {
  if (!canReadLogs.value || !/^[0-9a-f]{16}$/.test(id)) { return }
  if (route.query.requestId === id) { return searchFromStart(`request-id:${id}`) }
  return router.replace({ query: { ...route.query, requestId: id } })
}

function handleFilterEnter(event: Event | KeyboardEvent) {
  if (!(event instanceof KeyboardEvent) || event.isComposing || event.repeat) { return }
  event.preventDefault()
  void handleSearch()
}

function resetFilters() {
  if (linkedRequestId.value) {
    return router.replace({ query: { ...route.query, requestId: undefined } })
  }
  return searchFromStart()
}

/** 30 秒静默轮询：页面隐藏时跳过，重新可见立即补一次；失败保留旧数据。 */
const REFRESH_INTERVAL_MS = 30_000
async function silentRefresh() {
  if (route.path !== '/logs' || document.hidden || loading.value) { return }
  await loadData({ silent: true })
}

// 隐藏标签页、KeepAlive 失活时暂停，卸载自动清理；见 DESIGN.md §7。
useVisibleInterval(silentRefresh, REFRESH_INTERVAL_MS)

/** 失败请求可用 Request ID 到运行错误中心查找相关记录。 */
function openRelatedErrors(row: LogRecord | null) {
  const requestId = row?.requestId
  if (!canReadRuntimeErrors.value || !requestId) { return }
  detailVisible.value = false
  void router.push({ path: '/runtime-errors', query: { requestId } })
}

function clearDetail() {
  detailGeneration++
  detailController?.abort()
  detailController = undefined
  detailLoading.value = false
  detailError.value = ''
  detailTarget.value = null
  currentLog.value = null
}

function closeDetail() {
  detailFocus.clear()
  detailVisible.value = false
  clearDetail()
}

watch(detailVisible, (visible) => { if (!visible) clearDetail() }, { flush: 'sync' })
watch([() => userStore.token, canReadLogs, () => route.path], closeDetail, { flush: 'sync' })
onDeactivated(closeDetail)
onBeforeUnmount(closeDetail)

async function openDetail(row: LogRecord) {
  if (!canReadLogs.value || route.path !== '/logs' || row.id == null) { return }
  clearDetail()
  const generation = detailGeneration
  const controller = new AbortController()
  detailController = controller
  detailTarget.value = row
  detailVisible.value = true
  detailLoading.value = true
  const isCurrent = () => generation === detailGeneration && detailVisible.value && canReadLogs.value && route.path === '/logs'
  try {
    const response = await getLogById(row.id, controller.signal, userStore.token)
    if (!isCurrent()) { return }
    if (!response.data || !sameLogIdentity(row, response.data)) {
      throw new Error('Unexpected log identity')
    }
    currentLog.value = response.data
  }
  catch (failure) {
    if (!isCurrent()) { return }
    if (isSessionAccessDenied(failure)) {
      clearResults()
      error.value = '访问权限已失效，请核对授权后刷新'
      return
    }
    detailError.value = '无法读取访问日志详情，请重试'
  }
  finally {
    if (isCurrent()) { detailLoading.value = false; detailController = undefined }
  }
}

function retryDetail() {
  if (detailTarget.value) { void openDetail(detailTarget.value) }
}

function handleLogAction(action: string, row: LogRecord) {
  if (action === 'detail') {
    void openDetail(row)
  }
}

function formatExecuteTime(value: unknown) {
  if (value === null || value === undefined || value === '') return '-'
  return `${value} ms`
}

function methodTagType(method: string) {
  if (method === 'GET') return 'primary'
  if (method === 'POST') return 'success'
  if (method === 'DELETE') return 'danger'
  if (method === 'PUT' || method === 'PATCH') return 'warning'
  return 'info'
}
</script>

<template>
  <MrrPageShell compact>
    <MrrPageHeader title="日志管理" description="按请求 ID、接口、用户和时间追溯访问记录。">
      <template #actions>
        <UserOperationAudit @locate="locateOperation" />
      </template>
    </MrrPageHeader>

    <div v-if="listStale" class="list-status" role="status">列表自动刷新失败，显示上次成功的数据。</div>
    <MrrDataTablePanel title="日志记录" :loading="loading" :result-key="resultVersion">
      <template #filters>
        <el-form label-position="top" @submit.prevent>
          <MrrFilterBar embedded :focus-ring="false" :advanced-count="advancedCount" :applied-advanced-count="appliedAdvancedCount" :advanced-dirty="advancedDirty">
            <el-form-item class="mrr-filter-field--keyword mrr-filter-field--request" label="关键字" for="logs-keyword">
              <el-input
                id="logs-keyword"
                v-model="query.keyword"
                clearable
                placeholder="request-id:编号"
                title="输入关键字或 request-id:请求号"
                @keydown.enter="handleFilterEnter"
              />
            </el-form-item>
            <el-form-item label="访问时间" class="mrr-filter-field--datetime">
              <MrrFilterDateRange v-model="query.timeRange" label="访问时间" with-time hint="（未选择则不限时间）" />
            </el-form-item>
            <el-form-item class="mrr-filter-field--keyword mrr-filter-field--username" label="用户" for="logs-username">
              <MrrUserSearchSelect
                id="logs-username"
                v-model="query.username"
                placeholder="输入用户名"
                @update:model-value="handleSearch"
              />
            </el-form-item>
            <template #advanced>
              <el-form-item label="客户端 IP" for="logs-client-ip">
                <el-input id="logs-client-ip" v-model="query.clientIp" clearable placeholder="127.0.0.1" @keydown.enter="handleFilterEnter" />
              </el-form-item>
              <el-form-item class="mrr-filter-field--keyword" label="请求 URI" for="logs-request-uri">
                <el-input id="logs-request-uri" v-model="query.requestUri" clearable placeholder="真实路径或接口模板" @keydown.enter="handleFilterEnter" />
              </el-form-item>
              <el-form-item label="方法" for="logs-method">
                <el-select id="logs-method" v-model="query.method" class="mrr-single-select" clearable placeholder="全部请求方法">
                  <el-option v-for="item in methodOptions" :key="item" :label="item" :value="item" />
                </el-select>
              </el-form-item>
              <el-form-item label="状态码" for="logs-status">
                <el-select id="logs-status" v-model="query.responseStatus" class="mrr-single-select" clearable placeholder="全部状态码">
                  <el-option v-for="item in statusOptions" :key="item.label" :label="item.label" :value="item.value" />
                </el-select>
              </el-form-item>
            </template>
            <template #actions>
              <MrrFilterActionButton action="search" :pending="loading" :busy="loading" @click="handleSearch">
                查询
              </MrrFilterActionButton>
              <MrrFilterActionButton action="reset" :pending="loading" :busy="loading" @click="resetFilters">重置</MrrFilterActionButton>
            </template>
          </MrrFilterBar>
        </el-form>
      </template>

      <!-- 只有首次（列表为空）用骨架；已有结果时再次查询保留表格，由面板显示进度条（§5.1）。 -->
      <AppLoading v-if="loading && !list.length" type="table" :rows="8" />
      <AppError v-else-if="error" :message="error" @retry="loadData" />
      <AppEmpty
        v-else-if="!list.length"
        :description="linkedRequestId && query.keyword === linkedRequestId ? '未找到该 Request ID 对应的访问日志' : '暂无日志记录'"
      />
      <el-table v-else ref="resultsTable" v-bind="tableViewport" :data="list" stripe>
        <el-table-column v-bind="tableSequenceColumn(loadedRowOffset, list.length)" />
        <el-table-column prop="accessTime" label="访问时间" width="176">
          <template #default="{ row }">{{ formatDateTime(row.accessTime) }}</template>
        </el-table-column>
        <el-table-column prop="requestId" label="Request ID" min-width="200">
          <template #default="{ row }">
            <div v-if="row.requestId" class="mrr-table-inline-content">
              <span class="log-mono mrr-table-inline-content__text" :title="row.requestId">{{ row.requestId }}</span>
              <el-button
                link type="primary" class="copy-link" aria-label="复制 Request ID"
                @click="copyText(row.requestId, { success: 'Request ID 已复制' })"
              >
                <FaIcon name="i-lucide:copy" aria-hidden="true" />
              </el-button>
            </div>
            <template v-else>-</template>
          </template>
        </el-table-column>
        <el-table-column prop="username" label="用户" width="132" show-overflow-tooltip>
          <template #default="{ row }">{{ row.username || '-' }}</template>
        </el-table-column>
        <el-table-column prop="clientIp" label="客户端 IP" width="148" show-overflow-tooltip>
          <template #default="{ row }"><span class="log-mono">{{ row.clientIp || '-' }}</span></template>
        </el-table-column>
        <el-table-column prop="method" label="方法" width="92" class-name="mrr-table-status-column">
          <template #default="{ row }">
            <el-tag :type="methodTagType(row.method)">{{ row.method || '-' }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="requestUri" label="真实请求 URI" min-width="280" show-overflow-tooltip>
          <template #default="{ row }"><span class="log-mono">{{ row.requestUri || '-' }}</span></template>
        </el-table-column>
        <el-table-column prop="responseStatus" label="状态码" width="92" class-name="mrr-table-status-column">
          <template #default="{ row }">
            <MrrStatusTag :tone="httpStatusTone(row.responseStatus)" :label="String(row.responseStatus || '-')" />
          </template>
        </el-table-column>
        <el-table-column prop="executeTime" label="耗时" width="100" align="right">
          <template #default="{ row }">{{ formatExecuteTime(row.executeTime) }}</template>
        </el-table-column>
        <el-table-column
          label="操作"
          :width="logActionColumnWidth"
          fixed="right"
          align="center"
        >
          <template #default="{ row }">
            <MrrTableActions
              :key="row.id"
              :actions="logActions"
              :max-inline="logMaxInlineActions"
              @select="handleLogAction($event, row)"
            />
          </template>
        </el-table-column>
      </el-table>

      <template #pagination>
        <TablePagination :page="pageNum" :size="pageSize" :total="total" @size-change="handleSizeChange" @page-change="handlePageChange" />
      </template>
    </MrrDataTablePanel>

    <MrrDialog v-model="detailVisible" align-center title="接口访问审计详情" sizing="detail" width="min(900px, 92vw)" class="log-detail" :destroy-on-close="false" :footer="false" @closed="detailFocus.restore">
      <AppLoading v-if="detailLoading" :cols="isNarrowScreen ? 1 : 2" :rows="isNarrowScreen ? 6 : 10" />
      <AppError v-else-if="detailError" :message="detailError" @retry="retryDetail" />
      <el-descriptions v-else-if="currentLog" direction="vertical" class="mrr-detail-descriptions" :column="isNarrowScreen ? 1 : 2" border>
        <el-descriptions-item label="日志 ID">{{ currentLog.id || '-' }}</el-descriptions-item>
        <el-descriptions-item label="Request ID">
          <span class="detail-value">{{ currentLog.requestId || '-' }}</span>
          <el-button
            v-if="currentLog.requestId" link type="primary" class="detail-link"
            @click="copyText(currentLog.requestId, { success: 'Request ID 已复制' })"
          >
            复制
          </el-button>
          <el-button
            v-if="canReadRuntimeErrors && Number(currentLog.responseStatus) >= 400 && currentLog.requestId"
            link type="warning" class="detail-link"
            @click="openRelatedErrors(currentLog)"
          >
            查看相关运行错误
          </el-button>
        </el-descriptions-item>
        <el-descriptions-item label="用户">{{ currentLog.username || '-' }}</el-descriptions-item>
        <el-descriptions-item label="客户端 IP">{{ currentLog.clientIp || '-' }}</el-descriptions-item>
        <el-descriptions-item label="请求方法">{{ currentLog.method || '-' }}</el-descriptions-item>
        <el-descriptions-item label="状态码">{{ currentLog.responseStatus || '-' }}</el-descriptions-item>
        <el-descriptions-item label="访问时间">{{ formatDateTime(currentLog.accessTime) }}</el-descriptions-item>
        <el-descriptions-item label="耗时">{{ formatExecuteTime(currentLog.executeTime) }}</el-descriptions-item>
        <el-descriptions-item label="真实请求 URI" :span="isNarrowScreen ? 1 : 2">
          <span class="detail-value">{{ currentLog.requestUri || '-' }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="接口模板" :span="isNarrowScreen ? 1 : 2">
          <span class="detail-value">{{ currentLog.endpointTemplate || '-' }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="Referer" :span="isNarrowScreen ? 1 : 2">
          <span class="detail-value">{{ currentLog.referer || '-' }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="Query String" :span="isNarrowScreen ? 1 : 2">
          <pre class="detail-pre">{{ currentLog.queryString || '-' }}</pre>
        </el-descriptions-item>
        <el-descriptions-item label="Request Body" :span="isNarrowScreen ? 1 : 2">
          <pre class="detail-pre">{{ currentLog.requestBody || '-' }}</pre>
        </el-descriptions-item>
        <el-descriptions-item label="审计动作">{{ currentLog.auditAction || '-' }}</el-descriptions-item>
        <el-descriptions-item label="审计目标">{{ currentLog.auditTarget || '-' }}</el-descriptions-item>
        <el-descriptions-item label="审计描述" :span="isNarrowScreen ? 1 : 2">
          <span class="detail-value">{{ auditDescription }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="异常信息" :span="isNarrowScreen ? 1 : 2">
          <el-alert
            v-if="isRedactedLogText(currentLog.errorMessage)" type="info" :closable="false" show-icon
            title="该记录写入时异常正文被整体脱敏，原始内容未落盘、无法恢复；修复后新产生的记录会显示异常类名。"
          />
          <pre v-else class="detail-pre error-detail">{{ currentLog.errorMessage || '-' }}</pre>
        </el-descriptions-item>
        <el-descriptions-item label="User-Agent" :span="isNarrowScreen ? 1 : 2">
          <span class="detail-value">{{ currentLog.userAgent || '-' }}</span>
        </el-descriptions-item>
      </el-descriptions>
    </MrrDialog>
  </MrrPageShell>
</template>

<style scoped>
.list-status {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

/* Request ID、IP、URI 是要逐字比对或复制的标识符，用等宽字体。 */
.log-mono {
  font-family: var(--mrr-font-mono);
  font-size: var(--mrr-font-size-xs);
}

.copy-link {
  vertical-align: middle;
}

@media (max-width: 760px) {
  :global(.log-detail .el-descriptions__label) {
    width: 38%;
  }
}

:global(.log-detail .el-descriptions__table) {
  table-layout: fixed;
}

:global(.log-detail .el-descriptions__cell) {
  overflow-wrap: anywhere;
}

.detail-value,
.detail-pre {
  overflow-wrap: anywhere;
}

.detail-link {
  margin-left: var(--mrr-space-2);
}

/* 与运行错误中心的详情代码块同一外观：浅底、等宽、小圆角，长参数一眼能与普通字段区分。 */
.detail-pre {
  box-sizing: border-box;
  max-height: 260px;
  padding: var(--mrr-space-2) var(--mrr-space-3);
  margin: 0;
  overflow: auto;
  font-family: var(--mrr-font-mono);
  font-size: var(--mrr-font-size-xs);
  line-height: 1.6;
  white-space: pre-wrap;
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-md);
}

.error-detail {
  color: var(--el-color-danger);
}
</style>
