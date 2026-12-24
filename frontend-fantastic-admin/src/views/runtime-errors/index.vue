<script setup lang="ts">
import type { TableInstance } from 'element-plus'
import type {
  SystemErrorEvent,
  SystemErrorOverview,
} from '@/api/modules/system-errors'
import type { MrrTableAction } from '@/components/MrrTableActions/types'
/* eslint-disable vue/singleline-html-element-content-newline */
import { useMediaQuery } from '@vueuse/core'
import { RefreshCw as Refresh } from 'lucide-vue-next'
import { computed, nextTick, onBeforeUnmount, onDeactivated, onMounted, ref, useTemplateRef, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  getSystemErrorDetail,
  getSystemErrorOverview,
  listSystemErrorModules,
  searchSystemErrors,
} from '@/api/modules/system-errors'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrDataTablePanel from '@/components/MrrDataTablePanel/index.vue'
import TablePagination from '@/components/MrrDataTablePanel/TablePagination.vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrFilterActionButton from '@/components/MrrFilterActionButton/index.vue'
import MrrFilterBar from '@/components/MrrFilterBar/index.vue'
import MrrMetricCard from '@/components/MrrMetricCard/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrTableActions from '@/components/MrrTableActions/index.vue'
import { useCrudList } from '@/composables/useCrudList'
import { useInitialTableLayout } from '@/composables/useInitialTableLayout'
import { useTableActionLayout } from '@/composables/useTableActionLayout'
import { useUserStore } from '@/store/modules/user'
import useVisibleInterval from '@/utils/composables/useVisibleInterval'
import { copyText } from '@/utils/copy-text'
import { formatDateTime, isRedactedLogText } from '@/utils/display-format'
import { checkSessionPermission } from '@/utils/permission'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { tableSequenceColumn } from '@/utils/table-sequence'

defineOptions({ name: 'RuntimeErrorsPage' })
const resultsTable = useTemplateRef<TableInstance>('resultsTable')
useInitialTableLayout(resultsTable)
const isNarrowScreen = useMediaQuery('(max-width: 760px)')

const detailActions: MrrTableAction[] = [{ key: 'detail', label: '详情', icon: 'i-lucide:eye', tone: 'primary', placement: 'inline' }]
const { maxInlineActions: detailMaxInlineActions, actionColumnWidth: detailActionColumnWidth } = useTableActionLayout(1, 1)

const userStore = useUserStore()
const router = useRouter()
const route = useRoute()
/** 访问日志只要求 log:read。没有权限就不显示入口，避免落到 403 页面。 */
const canReadAccessLogs = computed(() => checkSessionPermission(
  userStore.profile.roleCode,
  userStore.permissions,
  'log:read',
))
const error = ref('')
const detailVisible = ref(false)
const detailLoading = ref(false)
const detailError = ref('')
const detailTarget = ref<SystemErrorEvent | null>(null)
const canReadErrors = computed(() => userStore.isSessionVerified && checkSessionPermission(
  userStore.profile.roleCode,
  userStore.permissions,
  'system:error:read',
))
let detailGeneration = 0
let detailController: AbortController | undefined
let detailReturnId: string | undefined
let detailReturnTrigger: Element | null = null

async function restoreDetailFocus() {
  const id = detailReturnId
  const original = detailReturnTrigger
  detailReturnId = undefined
  detailReturnTrigger = null
  await nextTick()
  const revision = detailGeneration
  // Run after Element Plus has released the native focus trap.
  await new Promise<void>(resolve => requestAnimationFrame(() => resolve()))
  // Only fall back when the original action was replaced by a responsive layout.
  if (!id || original?.isConnected || revision !== detailGeneration || detailVisible.value || !canReadErrors.value || route.path !== '/runtime-errors') { return }
  const active = document.activeElement
  if (active && active !== document.body && active !== document.documentElement && !active.closest('.el-dialog')) { return }
  const row = [...document.querySelectorAll<HTMLElement>('.runtime-errors-page [data-error-action-id]')].find(el => el.dataset.errorActionId === id)
  row?.querySelector<HTMLButtonElement>('button:not([disabled])')?.focus()
}

const current = ref<SystemErrorEvent | null>(null)
const lastRefreshedAt = ref<Date | null>(null)

function emptyOverview(): SystemErrorOverview {
  return {
    totalGroups: 0,
    totalOccurrences: 0,
    openGroups: 0,
    acknowledgedGroups: 0,
    resolvedGroups: 0,
    errorGroups: 0,
    warnGroups: 0,
    recentOccurrences: 0,
  }
}
const overview = ref<SystemErrorOverview>(emptyOverview())
const overviewReady = ref(false)
const overviewLoading = ref(false)
const overviewError = ref(false)
let overviewGeneration = 0

function resetOverview() {
  overviewGeneration++
  overview.value = emptyOverview()
  overviewReady.value = false
  overviewLoading.value = false
  overviewError.value = false
}

function overviewValue(value: number) {
  return overviewReady.value ? value : '—'
}

const defaultQuery = {
  keyword: '',
  level: '',
  module: '',
  range: '',
}
const routeRequestId = computed(() => typeof route.query.requestId === 'string' ? route.query.requestId.trim() : '')
const linkedRequestId = ref(routeRequestId.value)

/** 模块筛选项：去重后的已有模块名；拉取失败不阻断筛选（下拉仍可手输）。 */
const moduleOptions = ref<string[]>([])
let moduleGeneration = 0

async function loadModules() {
  if (!canReadErrors.value) { return }
  const generation = ++moduleGeneration
  try {
    const response = await listSystemErrorModules(userStore.token)
    if (generation !== moduleGeneration || !canReadErrors.value) { return }
    moduleOptions.value = Array.isArray(response.data) ? response.data : []
  }
  catch {
    if (generation === moduleGeneration) { moduleOptions.value = [] }
  }
}

/** 时间范围 → 后端 since 参数（本地时区 ISO 格式，后端 LocalDateTime 解析）。 */
function rangeStart(range: string) {
  const pad = (value: number) => String(value).padStart(2, '0')
  const format = (date: Date) => `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`
  const now = new Date()
  if (range === 'today') {
    const startOfDay = new Date(now)
    startOfDay.setHours(0, 0, 0, 0)
    return format(startOfDay)
  }
  if (range === '24h') { return format(new Date(now.getTime() - 24 * 3600 * 1000)) }
  if (range === '7d') { return format(new Date(now.getTime() - 7 * 24 * 3600 * 1000)) }
  return undefined
}

const applied = ref<{ module: string, level: string }>()
const listStale = ref(false)
const { clearResults, query, list, total, loadedRowOffset, loading, resultVersion, pageNum: page, pageSize: size, loadData, handleSearch, handlePageChange, handleSizeChange } = useCrudList<SystemErrorEvent, typeof defaultQuery>({
  session: {
    resetQuery: defaultQuery,
    key: () => userStore.token,
    allowed: () => canReadErrors.value,
    onReset: () => {
      resetOverview()
      applied.value = undefined
      listStale.value = false
      lastRefreshedAt.value = null
      error.value = ''
      linkedRequestId.value = ''
      moduleGeneration++
      moduleOptions.value = []
      closeDetail()
    },
  },
  defaultQuery: { ...defaultQuery, keyword: linkedRequestId.value },
  fetchApi: async ({ page, size, keyword, level, module, range }, { isCurrent, silent, signal }) => {
    void loadOverview()
    try {
      const pageResult = await searchSystemErrors({
        page,
        size,
        keyword: keyword.trim() || undefined,
        level: level || undefined,
        module: module.trim() || undefined,
        since: rangeStart(range),
      }, userStore.token, { signal, silent })
      if (isCurrent()) {
        error.value = ''
        listStale.value = false
        applied.value = { module: module.trim(), level }
        lastRefreshedAt.value = new Date()
      }
      return pageResult
    }
    catch (exception: unknown) {
      if (isCurrent() && isSessionAccessDenied(exception)) {
        clearResults()
        error.value = exception instanceof Error ? exception.message : '访问权限不足，请重试'
        return undefined
      }
      if (isCurrent()) { listStale.value = silent && !!lastRefreshedAt.value && !error.value }
      if (isCurrent() && !silent) {
        error.value = exception instanceof Error ? exception.message : '加载运行错误失败'
      }
      return undefined
    }
  },
})

// 高级筛选只收模块与级别；计数表示「填了几项」，不代表已提交。
const advancedCount = computed(() => [query.module.trim(), query.level].filter(Boolean).length)
const appliedFilters = computed(() => [applied.value?.module, applied.value?.level].filter(Boolean))
const advancedDirty = computed(() => !!applied.value && (query.module.trim() !== applied.value.module || query.level !== applied.value.level))

async function loadOverview() {
  if (!canReadErrors.value || route.path !== '/runtime-errors') { return }
  const generation = ++overviewGeneration
  const token = userStore.token
  const isCurrent = () => generation === overviewGeneration && token === userStore.token
    && canReadErrors.value && route.path === '/runtime-errors'
  overviewLoading.value = true
  try {
    const response = await getSystemErrorOverview(token)
    if (!isCurrent()) { return }
    if (!response.data) { throw new Error('Missing runtime error overview') }
    overview.value = response.data
    overviewReady.value = true
    overviewError.value = false
  }
  catch (exception) {
    if (!isCurrent()) { return }
    if (isSessionAccessDenied(exception)) {
      clearResults()
      error.value = exception instanceof Error ? exception.message : '访问权限不足，请重试'
      return
    }
    overviewError.value = true
  }
  finally {
    if (isCurrent()) { overviewLoading.value = false }
  }
}

function searchFromStart(keyword = '') {
  Object.assign(query, defaultQuery, { keyword })
  return handleSearch()
}

function resetFilters() {
  if (linkedRequestId.value) {
    return router.replace({ query: { ...route.query, requestId: undefined } })
  }
  return searchFromStart()
}

// 监听路径以覆盖两页之间携带同一个 Request ID 的跳转。
watch([() => route.path, routeRequestId], ([path, requestId]) => {
  if (path !== '/runtime-errors' || (!requestId && !linkedRequestId.value)) { return }
  linkedRequestId.value = requestId
  detailVisible.value = false
  void searchFromStart(requestId)
})

/** 30 秒静默轮询：页面隐藏时暂停，重新可见立即补一次。 */
const REFRESH_INTERVAL_MS = 30_000
function silentRefresh() {
  if (route.path === '/runtime-errors' && !document.hidden && !loading.value) {
    void loadData({ silent: true })
  }
}

onMounted(() => {
  void loadModules()
})

// 隐藏标签页、KeepAlive 失活时暂停，卸载自动清理；见 DESIGN.md §7。
useVisibleInterval(silentRefresh, REFRESH_INTERVAL_MS)

function clearDetail() {
  detailGeneration++
  detailController?.abort()
  detailController = undefined
  current.value = null
  detailTarget.value = null
  detailLoading.value = false
  detailError.value = ''
}

function closeDetail() {
  detailVisible.value = false
  clearDetail()
}

watch(detailVisible, (visible) => { if (!visible) { clearDetail() } }, { flush: 'sync' })
watch([() => userStore.token, canReadErrors, () => route.path], () => {
  detailReturnId = undefined
  detailReturnTrigger = null
  closeDetail()
}, { flush: 'sync' })
onDeactivated(() => {
  overviewGeneration++
  overviewLoading.value = false
  closeDetail()
})
onBeforeUnmount(() => {
  resetOverview()
  closeDetail()
})

async function openDetail(row: SystemErrorEvent) {
  if (!canReadErrors.value || route.path !== '/runtime-errors') { return }
  if (!detailVisible.value) {
    detailReturnId = String(row.id)
    detailReturnTrigger = document.activeElement
  }
  clearDetail()
  const generation = detailGeneration
  const controller = new AbortController()
  detailController = controller
  detailTarget.value = row
  detailVisible.value = true
  detailLoading.value = true
  const isCurrent = () => generation === detailGeneration && detailVisible.value
    && canReadErrors.value && route.path === '/runtime-errors'
  try {
    const response = await getSystemErrorDetail(row.id, controller.signal, userStore.token)
    if (!isCurrent()) { return }
    if (!response.data || response.data.id !== row.id || response.data.errorId !== row.errorId) {
      throw new Error('Unexpected system error identity')
    }
    current.value = response.data
  }
  catch (failure) {
    if (!isCurrent()) { return }
    if (isSessionAccessDenied(failure)) {
      clearResults()
      error.value = '访问权限已失效，请核对授权后刷新'
      return
    }
    detailError.value = '无法读取运行错误详情，请重试'
  }
  finally {
    if (isCurrent()) {
      detailLoading.value = false
      detailController = undefined
    }
  }
}

function retryDetail() {
  if (detailTarget.value) { void openDetail(detailTarget.value) }
}

function openAccessLog(requestId?: string) {
  if (!requestId || !canReadAccessLogs.value) { return }
  detailVisible.value = false
  void router.push({ path: '/logs', query: { requestId } })
}

/** 指标卡点击即按级别套用筛选；再点同卡视为取消。 */
function applyLevelFilter(level: string) {
  query.level = applied.value?.level === level ? '' : level
  handleSearch()
}

/** 表格里的模块名点击即按该模块筛选，再点同值取消。 */
function filterByModule(module?: string) {
  if (!module) { return }
  query.module = applied.value?.module === module ? '' : module
  handleSearch()
}

/**
 * 摘要展示统一口径：正文为占位符（历史整体脱敏）或为空时，
 * 回退显示异常类型——这是该记录上始终有值、最能说明问题的字段，
 * 不再渲染「正文未保存」之类的解释性标签。
 */
function summaryDisplay(row: SystemErrorEvent) {
  const summary = row.messageSummary || ''
  if (!summary.trim() || isRedactedLogText(summary)) { return row.exceptionType || '-' }
  return summary
}

function levelTone(level: string) {
  return level === 'ERROR' ? 'danger' : 'warning'
}
</script>

<template>
  <MrrPageShell compact class="runtime-errors-page">
    <MrrPageHeader
      title="运行错误中心"
      description="集中查看后端 WARN / ERROR，按指纹合并重复事件，并通过错误编号、Request ID 关联接口访问日志。"
    >
      <template #meta>
        <span class="auto-refresh-note" aria-live="polite">每 30 秒自动刷新<template v-if="lastRefreshedAt"> · 列表上次 {{ formatDateTime(lastRefreshedAt) }}</template></span>
      </template>
      <template #actions>
        <el-button :loading="loading" @click="loadData()">
          <el-icon><Refresh /></el-icon>
          刷新
        </el-button>
      </template>
    </MrrPageHeader>

    <section class="mrr-metric-grid mrr-metric-grid--four mrr-metric-grid--mobile-compact" :aria-busy="overviewLoading" aria-label="运行错误概览">
      <MrrMetricCard icon="i-lucide:circle-x" label="ERROR 错误组" :value="overviewValue(overview.errorGroups)" :tone="overviewReady && overview.errorGroups > 0 ? 'danger' : 'slate'" :value-tone="overviewReady && overview.errorGroups > 0 ? 'danger' : undefined" action-label="点击仅看 ERROR 错误组" @activate="applyLevelFilter('ERROR')" />
      <MrrMetricCard icon="i-lucide:triangle-alert" label="WARN 错误组" :value="overviewValue(overview.warnGroups)" :tone="overviewReady && overview.warnGroups > 0 ? 'warning' : 'slate'" :value-tone="overviewReady && overview.warnGroups > 0 ? 'warning' : undefined" action-label="点击仅看 WARN 错误组" @activate="applyLevelFilter('WARN')" />
      <MrrMetricCard icon="i-lucide:activity" label="近24小时活跃错误组" :value="overviewValue(overview.recentOccurrences)" note="按最后发生时间统计" />
      <MrrMetricCard icon="i-lucide:layers" label="累计错误组" :value="overviewValue(overview.totalGroups)" :note="overviewReady ? `累计 ${overview.totalOccurrences} 次` : undefined" action-label="点击查看全部错误组" @activate="resetFilters" />
    </section>
    <div v-if="listStale" class="overview-status" role="status">列表自动刷新失败，显示上次成功的数据。</div>
    <div v-if="overviewError" class="overview-status">
      <span role="status">{{ overviewReady ? '概览刷新失败，显示上次成功的数据。' : '概览加载失败，不影响错误列表。' }}</span>
      <el-button size="small" :loading="overviewLoading" @click="loadOverview">重试概览</el-button>
    </div>

    <MrrDataTablePanel title="运行错误组" :loading="loading" :result-key="resultVersion" class="runtime-errors-panel">
      <template #filters>
        <!--
          筛选栏对齐用户管理页模式：搜索框用「图标 + placeholder」，下拉用框内常驻标签。
          标签说明这是什么条件，placeholder 只补充格式或示例（DESIGN.md §4.3）——下拉选中后
          占位文字会消失，没有常驻标签就看不出当前是哪个条件。
        -->
        <MrrFilterBar embedded :focus-ring="false" :advanced-count="advancedCount" :applied-advanced-count="appliedFilters.length" :advanced-dirty="advancedDirty">
          <div class="runtime-errors-filter__field runtime-errors-filter__keyword mrr-filter-field--keyword">
            <el-input
              id="runtime-errors-keyword"
              v-model="query.keyword"
              clearable
              aria-label="关键字"
              placeholder="错误编号 / Request ID / 异常 / 消息"
              @keyup.enter="handleSearch"
            >
              <template #prefix><FaIcon name="i-lucide:search" aria-hidden="true" /></template>
            </el-input>
          </div>
          <div class="runtime-errors-filter__field runtime-errors-filter__select">
            <el-select id="runtime-errors-range" v-model="query.range" class="mrr-single-select" clearable placeholder="" aria-label="时间范围" @change="handleSearch">
              <template #prefix>
                <label for="runtime-errors-range" class="mrr-filter-prefix">时间</label>
              </template>
              <el-option label="今天" value="today" />
              <el-option label="近 24 小时" value="24h" />
              <el-option label="近 7 天" value="7d" />
            </el-select>
          </div>
          <!-- 模块与级别是低频条件，收进折叠区；折叠区不清值、不提交。 -->
          <template #summary>
            <span v-if="appliedFilters.length"> · {{ appliedFilters.join(' · ') }}</span>
          </template>
          <template #advanced>
            <div class="runtime-errors-filter__field runtime-errors-filter__select">
              <el-select
                id="runtime-errors-module"
                v-model="query.module"
                class="mrr-single-select"
                clearable
                filterable
                allow-create
                default-first-option
                aria-label="模块"
                placeholder=""
                @change="handleSearch"
              >
                <template #prefix>
                  <label for="runtime-errors-module" class="mrr-filter-prefix">模块</label>
                </template>
                <el-option v-for="moduleName in moduleOptions" :key="moduleName" :label="moduleName" :value="moduleName" />
              </el-select>
            </div>
            <div class="runtime-errors-filter__field runtime-errors-filter__select">
              <el-select id="runtime-errors-level" v-model="query.level" class="mrr-single-select" clearable placeholder="" aria-label="级别">
                <template #prefix>
                  <label for="runtime-errors-level" class="mrr-filter-prefix">级别</label>
                </template>
                <el-option label="ERROR" value="ERROR" />
                <el-option label="WARN" value="WARN" />
              </el-select>
            </div>
          </template>
          <template #actions>
            <MrrFilterActionButton action="search" :pending="loading" :busy="loading" @click="handleSearch">
              查询
            </MrrFilterActionButton>
            <MrrFilterActionButton action="reset" :pending="loading" :busy="loading" @click="resetFilters">重置</MrrFilterActionButton>
          </template>
        </MrrFilterBar>
      </template>

      <AppLoading v-if="loading && !list.length" type="table" :rows="8" />
      <AppError v-else-if="error" :message="error" @retry="loadData()" />
      <AppEmpty
        v-else-if="!list.length"
        :description="linkedRequestId && query.keyword === linkedRequestId ? '未找到相关运行错误。错误组仅保留最近一次关联的 Request ID。' : '暂无运行错误事件'"
      />
      <el-table v-else ref="resultsTable" :data="list" stripe class="runtime-errors-table">
        <el-table-column v-bind="tableSequenceColumn(loadedRowOffset, list.length)" />
        <el-table-column prop="lastSeenAt" label="最后发生" width="176">
          <template #default="{ row }">{{ formatDateTime(row.lastSeenAt) }}</template>
        </el-table-column>
        <el-table-column prop="errorId" label="错误编号" width="184" show-overflow-tooltip>
          <template #default="{ row }"><span class="detail-code runtime-errors__id">{{ row.errorId || '-' }}</span></template>
        </el-table-column>
        <el-table-column prop="level" label="级别" width="112" class-name="mrr-table-status-column">
          <template #default="{ row }">
            <MrrStatusTag :tone="levelTone(row.level)" :label="row.level" />
          </template>
        </el-table-column>
        <el-table-column prop="module" label="模块" min-width="132">
          <template #default="{ row }">
            <el-button link :auto-insert-space="false" class="module-filter mrr-inline-action mrr-table-text-link" :title="`点击按模块 ${row.module} 筛选`" @click="filterByModule(row.module)">
              {{ row.module || '-' }}
            </el-button>
          </template>
        </el-table-column>
        <el-table-column prop="occurrenceCount" label="次数" width="90" align="right" />
        <el-table-column prop="recent24hCount" label="近24h" width="90" align="right">
          <template #default="{ row }">
            <span :class="{ 'recent-hot': (row.recent24hCount ?? 0) >= 10 }" :title="row.recent24hCount == null ? '尚未统计' : `最近 24 小时发生 ${row.recent24hCount} 次（最多统计最近 50 次）`">
              {{ row.recent24hCount ?? '—' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="错误摘要" min-width="300" show-overflow-tooltip>
          <template #default="{ row }">
            <span>{{ summaryDisplay(row as SystemErrorEvent) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="requestId" label="Request ID" width="176" show-overflow-tooltip>
          <template #default="{ row }"><span class="detail-code runtime-errors__id">{{ row.requestId || '-' }}</span></template>
        </el-table-column>
        <el-table-column label="操作" :width="detailActionColumnWidth" fixed="right" align="center">
          <template #default="{ row }">
            <MrrTableActions :data-error-action-id="String(row.id)" :actions="detailActions" :max-inline="detailMaxInlineActions" @select="openDetail(row as SystemErrorEvent)" />
          </template>
        </el-table-column>
      </el-table>

      <template #pagination>
        <TablePagination :page="page" :size="size" :total="total" @size-change="handleSizeChange" @page-change="handlePageChange" />
      </template>
    </MrrDataTablePanel>

    <MrrDialog v-model="detailVisible" align-center title="运行错误详情" sizing="detail" width="880px" :destroy-on-close="false" :footer="false" @closed="restoreDetailFocus">
      <div v-if="current && canReadAccessLogs && current?.requestId" class="detail-links">
        <el-button size="small" @click="openAccessLog(current?.requestId)">
          查看访问记录
        </el-button>
      </div>
      <AppLoading v-if="detailLoading" :cols="isNarrowScreen ? 1 : 2" :rows="isNarrowScreen ? 6 : 10" />
      <AppError v-else-if="detailError" :message="detailError" @retry="retryDetail" />
      <div v-else-if="current" class="error-detail-content">
        <h3 class="error-detail-heading">事件概况</h3>
        <el-descriptions direction="vertical" class="mrr-detail-descriptions" :column="isNarrowScreen ? 1 : 2" border>
          <el-descriptions-item label="错误编号">
            <code class="detail-code">{{ current.errorId }}</code>
            <el-button link type="primary" @click="copyText(current?.errorId || '', { success: '错误编号已复制' })">
              复制
            </el-button>
          </el-descriptions-item>
          <el-descriptions-item label="级别">
            <MrrStatusTag :tone="levelTone(current.level)" :label="current.level" />
          </el-descriptions-item>
          <el-descriptions-item label="累计次数">{{ current.occurrenceCount }}</el-descriptions-item>
          <el-descriptions-item label="模块">{{ current.module || '-' }}</el-descriptions-item>
          <el-descriptions-item label="首次发生">{{ formatDateTime(current.firstSeenAt) }}</el-descriptions-item>
          <el-descriptions-item label="最后发生">{{ formatDateTime(current.lastSeenAt) }}</el-descriptions-item>
        </el-descriptions>
        <h3 class="error-detail-heading">请求与技术信息</h3>
        <el-descriptions direction="vertical" class="mrr-detail-descriptions" :column="isNarrowScreen ? 1 : 2" border>
          <el-descriptions-item label="线程">{{ current.threadName || '-' }}</el-descriptions-item>
          <el-descriptions-item label="Request ID">
            <code class="detail-code">{{ current.requestId || '-' }}</code>
            <el-button v-if="current?.requestId" link type="primary" @click="copyText(current?.requestId || '', { success: 'Request ID 已复制' })">
              复制
            </el-button>
          </el-descriptions-item>
          <el-descriptions-item label="记录器">{{ current.loggerName }}</el-descriptions-item>
          <el-descriptions-item label="异常类型">{{ current.exceptionType || '-' }}</el-descriptions-item>
        </el-descriptions>
        <section class="error-detail-diagnostics" aria-labelledby="error-summary-heading">
          <h3 id="error-summary-heading" class="error-detail-heading">错误摘要</h3>
          <pre class="detail-pre summary-pre">{{ summaryDisplay(current) }}</pre>
        </section>
        <section class="error-detail-diagnostics" aria-labelledby="error-stack-heading">
          <h3 id="error-stack-heading" class="error-detail-heading">异常堆栈</h3>
          <pre class="detail-pre">{{ current.stackTrace || '该事件没有异常堆栈。' }}</pre>
        </section>
      </div>
    </MrrDialog>
  </MrrPageShell>
</template>

<style scoped>
/* stylelint-disable order/properties-order, declaration-property-value-keyword-no-deprecated, media-feature-range-notation */
@media (max-width: 600px) {
  .runtime-errors-filter__select {
    flex: 1 1 100%;
    width: 100%;
  }
}

.detail-links {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  margin-bottom: var(--mrr-space-3);
}

.module-filter.el-button {
  padding: 0;
  font: inherit;
  color: var(--el-text-color-regular);
  cursor: pointer;
  background: transparent;
  border: 0;
}

.module-filter:hover {
  color: var(--el-color-primary);
  text-decoration: underline;
}

/* 原来只有悬停态，键盘聚焦时没有任何可见变化（DESIGN.md §5.2）。 */
.module-filter:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
  border-radius: max(0px, calc(var(--mrr-radius-sm) - 2px));
}

.runtime-errors__id {
  font-size: var(--mrr-font-size-xs);
}

.detail-code {
  /* 统一走等宽令牌：Windows 上 Consolas 无汉字，令牌里排了中文回退，避免落到宋体。 */
  font-family: var(--mrr-font-mono);
  overflow-wrap: anywhere;
}

.overview-status {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--mrr-space-2);
  color: var(--el-text-color-secondary);
  font-size: var(--mrr-font-size-xs);
}

.auto-refresh-note {
  font-variant-numeric: tabular-nums;
}

.error-detail-content {
  display: grid;
  gap: var(--mrr-space-3);
  min-width: 0;
}

.error-detail-heading {
  margin: 0;
  font-size: var(--mrr-font-size-md);
  font-weight: var(--mrr-font-weight-heading);
  color: var(--mrr-foreground);
}

.error-detail-diagnostics {
  display: grid;
  gap: var(--mrr-space-2);
  min-width: 0;
}

.detail-pre {
  box-sizing: border-box;
  max-height: 420px;
  margin: 0;
  padding: var(--mrr-space-3);
  overflow: auto;
  border-radius: var(--mrr-radius-md);
  background: var(--mrr-muted);
  border: 1px solid var(--mrr-border);
  color: var(--mrr-foreground);
  font-family: var(--mrr-font-mono);
  font-size: var(--mrr-font-size-xs);
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
}

.summary-pre {
  max-height: 180px;
}

/* 频次热的错误组用数据编码色提示；纯色声明，Chrome 86 安全。 */
.recent-hot {
  color: var(--el-color-danger);
  font-weight: 600;
}

/* stylelint-enable order/properties-order, declaration-property-value-keyword-no-deprecated, media-feature-range-notation */
</style>
