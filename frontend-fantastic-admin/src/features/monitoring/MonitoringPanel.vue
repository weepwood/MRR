<script setup lang="ts">
import type { CurrentResourceSample } from './current-samples'
import type { DatabaseOverview, DataQualityIssue, DataQualitySummary } from '@/api/modules/database-monitoring'
import type { HealthInfo, MemoryInfo, RuntimeInfo, SystemInfo } from '@/api/types'
import type { MetricTone } from '@/components/MrrMetricCard/types'
import { useDocumentVisibility, useIntervalFn } from '@vueuse/core'
import { ElMessage } from 'element-plus'
import { computed, onActivated, onDeactivated, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import {
  getDatabaseOverview,
  getDataQualityIssues,
  getDataQualitySummary,
  runDataQualityChecks,
} from '@/api/modules/database-monitoring'
import {
  getSystemHealth,
  getSystemInfo,
  getSystemMemory,
  getSystemRuntime,
} from '@/api/modules/system'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import { useLayoutWidth } from '@/composables/useLayoutWidth'
import { useUserStore } from '@/store/modules/user'
import { formatDateTime as formatDate, formatDurationSeconds, formatFileSize } from '@/utils/display-format'
import { hasPermission } from '@/utils/session'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { tableSequenceColumn } from '@/utils/table-sequence'
import { nonNegativeMetric, recordCurrentSample } from './current-samples'
import CurrentSystemPanel from './CurrentSystemPanel.vue'

defineOptions({ name: 'MonitoringPage' })
const emit = defineEmits<{ beforeFirstSnapshot: [] }>()

// 观察占满内容列的摘要，仅跨越断点时更新布局，兼容没有容器查询的浏览器。
const summaryRoot = ref<HTMLElement>()
const summaryWidth = useLayoutWidth(summaryRoot)
const paired = computed(() => summaryWidth.value >= 1584)
const layout = computed(() => {
  const width = summaryWidth.value
  if (width >= 800) { return 'wide' }
  return width > 0 && width <= 510 ? 'compact' : 'regular'
})

function emptyDatabase(): DatabaseOverview {
  return {
    database: {},
    connections: {},
    transactions: {},
    contention: {},
    hikari: {},
    tables: [],
  }
}

const loading = ref(false)
const qualityRunning = ref(false)
const autoRefresh = ref(true)
const lastRefresh = ref('')
const failedSections = ref<string[]>([])
// 各分区最后一次成功取数的时间，用于区分「数据旧」与「从未成功」。
const sectionRefreshedAt = reactive<Record<string, string>>({})
const healthStatus = ref<HealthInfo>({})
const runtimeInfo = ref<RuntimeInfo>({})
const memoryInfo = ref<MemoryInfo>({ heap: {}, nonHeap: {} })
const systemInfo = ref<SystemInfo>({ application: {}, jvm: {}, operatingSystem: {} })
const databaseOverview = ref<DatabaseOverview>(emptyDatabase())
const qualitySummary = ref<DataQualitySummary>({ enabled: true, running: false, latestRun: null, checks: [] })
const qualityIssues = ref<DataQualityIssue[]>([])
const sampledRunId = ref<number>()
const currentSamples = ref<CurrentResourceSample[]>([])
const userStore = useUserStore()
const canReadSystem = computed(() => hasPermission('system:read'))
const readDenied = ref(false)
let snapshotVersion = 0
let sampleAccessVersion = 0
function clearQualitySamples() {
  ++sampleAccessVersion
  sampledRunId.value = undefined
  qualityIssues.value = []
  delete sectionRefreshedAt['数据质量明细']
}
function clearSnapshot() {
  ++snapshotVersion
  clearQualitySamples()
  currentSamples.value = []
  healthStatus.value = {}
  runtimeInfo.value = {}
  memoryInfo.value = { heap: {}, nonHeap: {} }
  systemInfo.value = { application: {}, jvm: {}, operatingSystem: {} }
  databaseOverview.value = emptyDatabase()
  qualitySummary.value = { enabled: true, running: false, latestRun: null, checks: [] }
  failedSections.value = []
  lastRefresh.value = ''
  for (const key of Object.keys(sectionRefreshedAt)) { delete sectionRefreshedAt[key] }
}
function denySnapshot() {
  readDenied.value = true
  clearSnapshot()
}
watch([() => userStore.sessionEpoch, canReadSystem], () => {
  readDenied.value = !canReadSystem.value
  clearSnapshot()
}, { flush: 'sync' })
const canRunQualityCheck = computed(() => !readDenied.value && hasPermission('system:manage') && canReadSystem.value)
const canReadQualitySamples = computed(() => hasPermission('record:read') && hasPermission('system:read'))
watch([() => userStore.token, canReadQualitySamples], clearQualitySamples, { flush: 'sync' })

function hasStaleData(...sections: string[]) {
  return sections.some(key => failedSections.value.includes(key) && !!sectionRefreshedAt[key])
}

const resourceStale = computed(() => hasStaleData('运行时间', '系统信息', '数据库概览'))
const platform = computed(() => {
  const os = systemInfo.value.operatingSystem
  return [os?.name, os?.version, os?.arch].filter(Boolean).join(' · ') || '—'
})
const databaseReady = computed(() => !!sectionRefreshedAt['数据库概览'])
const qualityReady = computed(() => !!sectionRefreshedAt['数据质量摘要'])
const issuesReady = computed(() => !!sectionRefreshedAt['数据质量明细'])
const applicationReady = computed(() => ['健康状态', '运行时间', '内存', '系统信息'].some(key => !!sectionRefreshedAt[key]))

const databaseStatus = computed(() => {
  const component = healthStatus.value.components?.database as { status?: string } | undefined
  return String(component?.status || 'UNKNOWN').toUpperCase()
})

// 分母或采样值缺失时不绘制进度条，避免把未采集显示成空闲。
function usage(current?: number, maximum?: number) {
  if (current == null || maximum == null || !Number.isFinite(current) || !Number.isFinite(maximum) || current < 0 || maximum <= 0) {
    return null
  }
  return Math.min(100, Number(((current / maximum) * 100).toFixed(1)))
}

const connectionUsage = computed(() => usage(databaseOverview.value.connections?.total, databaseOverview.value.database?.max_connections))
const hikariUsage = computed(() => databaseOverview.value.hikari?.available === false
  ? null
  : usage(databaseOverview.value.hikari?.active, databaseOverview.value.hikari?.maximum_pool_size))
const gauges = computed(() => [
  { label: '数据库连接使用率', value: connectionUsage.value },
  { label: 'Hikari 连接池使用率', value: hikariUsage.value },
])

function usageTone(value: number | null, base: MetricTone): MetricTone {
  return value == null ? 'slate' : value >= 90 ? 'danger' : value >= 80 ? 'amber' : base
}

const latestRun = computed(() => qualitySummary.value.latestRun)
const criticalIssues = computed(() => latestRun.value?.critical_count)
const warningIssues = computed(() => latestRun.value?.warning_count)
const criticalTone = computed<MetricTone>(() => {
  if (criticalIssues.value == null) { return 'slate' }
  if (criticalIssues.value > 0) { return 'danger' }
  const completed = latestRun.value?.status === 'SUCCESS' && !qualitySummary.value.running
  return completed && !failedSections.value.includes('数据质量摘要') ? 'green' : 'slate'
})

// 手动检查会先替换摘要再读取明细；明细失败时，旧批次仍可查看但不能作为本次跳转目标。
const samplesStale = computed(() => hasStaleData('数据质量摘要', '数据质量明细') || sampledRunId.value !== latestRun.value?.id)
const checking = computed(() => qualityRunning.value || qualitySummary.value.running)
const qualityState = computed(() => {
  if (!qualityReady.value) { return '待获取' }
  if (checking.value) { return 'RUNNING' }
  return latestRun.value?.status || '尚未检查'
})
const emptySamples = computed(() => {
  if (checking.value) { return '正在检查，请稍后查看样本' }
  if (samplesStale.value) { return '最新样本暂不可用' }
  if (!latestRun.value) { return '完成首次检查后可查看异常样本' }
  return latestRun.value.status === 'SUCCESS' ? '没有异常样本' : '本次检查尚无可用样本'
})
const firstCriticalIndex = computed(() => {
  if (!canReadQualitySamples.value || !issuesReady.value || samplesStale.value || checking.value || latestRun.value?.status !== 'SUCCESS') { return -1 }
  return qualityIssues.value.findIndex(issue => issue.severity === 'CRITICAL')
})
const samplesDescription = computed(() => {
  const scope = '最多显示最近 100 条'
  if (!canReadQualitySamples.value || !issuesReady.value) { return scope }
  if (checking.value) { return `${scope} · 正在检查` }
  if (samplesStale.value) { return qualityIssues.value.length ? `${scope} · 以下为上次读取的样本` : scope }
  if (firstCriticalIndex.value >= 0) { return scope }
  if (latestRun.value === null) { return `${scope} · 尚未执行检查` }
  if (latestRun.value?.status !== 'SUCCESS') { return `${scope} · 检查未成功完成` }
  if (criticalIssues.value === 0 && latestRun.value?.status === 'SUCCESS') { return `${scope} · 本次检查严重异常为 0` }
  if (criticalIssues.value == null) { return `${scope} · 严重异常总数未知` }
  return `${scope} · 当前样本未包含严重异常`
})

const qualityNote = computed(() => {
  if (checking.value) { return '检查中' }
  if (latestRun.value?.completed_at) { return `最近检查 ${formatDate(latestRun.value.completed_at)}` }
  if (latestRun.value) { return '尚未完成检查' }
  return qualityReady.value ? '尚未执行检查' : '尚未取得检查结果'
})

const workload = computed(() => [
  { label: '锁等待', current: true, value: databaseOverview.value.contention?.lock_waiters },
  { label: '长事务', current: true, value: databaseOverview.value.contention?.long_transactions },
  { label: '死锁累计', current: false, value: databaseOverview.value.transactions?.deadlocks },
])

interface SummaryCard {
  label: string
  value: string
  note: string
  tone: MetricTone
  icon: string
  anchor?: string
}

const summaryCards = computed<SummaryCard[]>(() => [
  {
    label: '严重数据异常',
    value: qualityReady.value && latestRun.value ? formatNumber(criticalIssues.value) : '—',
    note: qualityNote.value,
    tone: criticalTone.value,
    icon: 'i-lucide:triangle-alert',
    anchor: firstCriticalIndex.value >= 0 ? '#monitor-first-critical' : '#monitor-issues',
  },
  {
    label: '数据库状态',
    value: sectionRefreshedAt['健康状态'] ? databaseStatus.value : '待获取',
    note: databaseOverview.value.database?.name || 'PostgreSQL',
    tone: databaseStatus.value === 'UP' ? 'green' : databaseStatus.value === 'UNKNOWN' ? 'slate' : 'danger',
    icon: 'i-lucide:database',
    anchor: '#monitor-database',
  },
  {
    label: '数据库连接',
    value: databaseReady.value ? `${databaseOverview.value.connections?.total ?? '—'}/${databaseOverview.value.database?.max_connections ?? '-'}` : '—',
    note: databaseReady.value ? `活跃 ${databaseOverview.value.connections?.active ?? '—'} · 等待 ${databaseOverview.value.connections?.waiting ?? '—'}` : '尚未取得数据',
    tone: usageTone(connectionUsage.value, 'blue'),
    icon: 'i-lucide:link',
    anchor: '#monitor-connections',
  },
  {
    label: 'Hikari 连接池',
    value: databaseReady.value ? `${databaseOverview.value.hikari?.active ?? '—'}/${databaseOverview.value.hikari?.maximum_pool_size ?? '-'}` : '—',
    note: databaseReady.value ? `空闲 ${databaseOverview.value.hikari?.idle ?? '—'} · 等待 ${databaseOverview.value.hikari?.pending ?? '—'}` : '尚未取得数据',
    tone: usageTone(hikariUsage.value, 'teal'),
    icon: 'i-lucide:network',
    anchor: '#monitor-connections',
  },
])

function formatNumber(value: unknown) {
  return value == null ? '—' : new Intl.NumberFormat('zh-CN').format(Number(value))
}

/*
 * 百分比指标（如缓存命中率）：值缺失时显示「-」而不是「-%」——
 * 残留的单位符号会让操作员误读为「0% 且格式坏了」。
 */
function formatPercent(value: unknown) {
  return value == null ? '-' : `${value}%`
}

function statusTone(status?: string) {
  if (status === 'SUCCESS' || status === 'UP') {
    return 'success'
  }
  if (status === 'RUNNING') {
    return 'info'
  }
  if (!status || status === 'UNKNOWN' || status === 'NOT_RUN') { return 'neutral' }
  if (status === 'WARNING') {
    return 'warning'
  }
  return 'danger'
}

async function readQualitySamples(runId?: number) {
  if (!runId || !Number.isSafeInteger(runId) || runId < 1) { throw new Error('缺少检查批次') }
  const response = await getDataQualityIssues(100, runId)
  if (!Array.isArray(response.data)) { throw new Error('未取得检查明细') }
  return { data: response.data }
}

let firstSnapshot = true
async function fetchMonitoringSnapshot() {
  const currentSession = userStore.sessionEpoch
  const currentSampleAccess = sampleAccessVersion
  const version = snapshotVersion
  // 系统读取被拒时立即撤下整个快照，不等待其他分区。明细额外要求病案读取权，单独处理。
  function systemRead<T>(request: Promise<T>) {
    return request.catch((error: unknown) => {
      if (version === snapshotVersion && isSessionAccessDenied(error)) { denySnapshot() }
      throw error
    })
  }
  const summaryRequest = systemRead(getDataQualitySummary())
  const sampleRequest = canReadQualitySamples.value
    ? summaryRequest.then(({ data }) => {
        if (!data || currentSession !== userStore.sessionEpoch || currentSampleAccess !== sampleAccessVersion || !canReadQualitySamples.value) {
          throw new Error('无法确认样本范围')
        }
        if (data.latestRun === null) { return { data: [] as DataQualityIssue[] } }
        return readQualitySamples(data.latestRun?.id)
      })
    : Promise.resolve({ data: [] as DataQualityIssue[] })
  const results = await Promise.allSettled([
    systemRead(getSystemHealth()),
    systemRead(getSystemRuntime()),
    systemRead(getSystemMemory()),
    systemRead(getSystemInfo()),
    systemRead(getDatabaseOverview()),
    summaryRequest,
    sampleRequest,
  ])
  if (version !== snapshotVersion || currentSession !== userStore.sessionEpoch || !canReadSystem.value) { return }
  if (readDenied.value) {
    if (!results.slice(0, -1).some(result => result.status === 'fulfilled' && result.value.data != null)) { return }
    readDenied.value = false
  }
  const [healthRes, runtimeRes, memoryRes, infoRes, databaseRes, qualityRes, issuesRes] = results

  if (firstSnapshot) {
    firstSnapshot = false
    emit('beforeFirstSnapshot')
  }
  if (healthRes.status === 'fulfilled' && healthRes.value.data != null) {
    healthStatus.value = healthRes.value.data
  }
  if (runtimeRes.status === 'fulfilled' && runtimeRes.value.data != null) {
    runtimeInfo.value = runtimeRes.value.data
  }
  if (memoryRes.status === 'fulfilled' && memoryRes.value.data != null) {
    memoryInfo.value = memoryRes.value.data
  }
  if (infoRes.status === 'fulfilled' && infoRes.value.data != null) {
    systemInfo.value = infoRes.value.data
  }
  if (databaseRes.status === 'fulfilled' && databaseRes.value.data != null) {
    databaseOverview.value = databaseRes.value.data
  }
  if (qualityRes.status === 'fulfilled' && qualityRes.value.data != null) {
    qualitySummary.value = qualityRes.value.data
  }
  if (currentSampleAccess === sampleAccessVersion && canReadQualitySamples.value && qualityRes.status === 'fulfilled' && issuesRes.status === 'fulfilled' && issuesRes.value.data != null) {
    sampledRunId.value = qualityRes.value.data?.latestRun?.id
    qualityIssues.value = issuesRes.value.data
  }
  else if (currentSampleAccess === sampleAccessVersion && (!canReadQualitySamples.value || (issuesRes.status === 'rejected' && isSessionAccessDenied(issuesRes.reason)))) {
    qualityIssues.value = []
    delete sectionRefreshedAt['数据质量明细']
  }

  const labels = ['健康状态', '运行时间', '内存', '系统信息', '数据库概览', '数据质量摘要', '数据质量明细']
  // 同一轮刷新只取一次当前时间，避免秒边界跨越导致分区时间差 1 秒。
  const now = new Date()
  currentSamples.value = recordCurrentSample(currentSamples.value, {
    at: now.getTime(),
    load: infoRes.status === 'fulfilled' ? nonNegativeMetric(infoRes.value.data?.operatingSystem?.systemLoadAverage) : null,
    heap: memoryRes.status === 'fulfilled' ? nonNegativeMetric(memoryRes.value.data?.usagePercent, true) : null,
    connections: databaseRes.status === 'fulfilled' ? nonNegativeMetric(databaseRes.value.data?.connections?.total) : null,
    databaseBytes: databaseRes.status === 'fulfilled' ? nonNegativeMetric(databaseRes.value.data?.database?.size_bytes) : null,
  })
  labels.forEach((label, index) => {
    const result = results[index]
    if ((index !== 6 || (currentSampleAccess === sampleAccessVersion && canReadQualitySamples.value && qualityRes.status === 'fulfilled')) && result?.status === 'fulfilled' && result.value.data != null) {
      sectionRefreshedAt[label] = now.toLocaleTimeString('zh-CN', { hour12: false })
    }
  })
  failedSections.value = labels.filter((_, index) => {
    const result = results[index]
    return (index !== 6 || canReadQualitySamples.value) && (result?.status !== 'fulfilled' || result.value.data == null || (index === 6 && (currentSampleAccess !== sampleAccessVersion || qualityRes.status !== 'fulfilled')))
  })
  if (!failedSections.value.length) {
    lastRefresh.value = now.toLocaleTimeString('zh-CN', { hour12: false })
  }
}

let refreshInFlight: Promise<void> | undefined
function loadAll(showLoading = true) {
  if (qualityRunning.value || !canReadSystem.value) { return }
  if (showLoading) {
    loading.value = true
  }
  refreshInFlight ??= fetchMonitoringSnapshot().finally(() => {
    refreshInFlight = undefined
    loading.value = false
  })
  return refreshInFlight
}

// 手动检查只恢复实际读取成功的分区，不更新整页的上次完整刷新时间。
function markQualitySectionFresh(section: '数据质量摘要' | '数据质量明细') {
  sectionRefreshedAt[section] = new Date().toLocaleTimeString('zh-CN', { hour12: false })
  failedSections.value = failedSections.value.filter(label => label !== section)
}

async function runQualityCheck() {
  if (checking.value || !canRunQualityCheck.value) { return }
  let section = '数据质量摘要'
  const currentSampleAccess = sampleAccessVersion
  const currentSession = userStore.sessionEpoch
  const stillCurrent = () => currentSampleAccess === sampleAccessVersion && currentSession === userStore.sessionEpoch && userStore.isSessionVerified
  qualityRunning.value = true
  try {
    await refreshInFlight
    if (!stillCurrent() || qualitySummary.value.running || !canRunQualityCheck.value) { return }
    const response = await runDataQualityChecks()
    if (!stillCurrent() || !canRunQualityCheck.value) { return }
    if (!response.data) { throw new Error('未取得数据质量检查结果') }
    qualitySummary.value = response.data
    markQualitySectionFresh('数据质量摘要')
    const run = response.data.latestRun
    if (response.data.running || run?.status === 'RUNNING') {
      ElMessage.info('数据质量检查正在进行中')
      return
    }
    if (run?.status !== 'SUCCESS') {
      ElMessage.warning('数据质量检查未成功完成')
      return
    }
    if (canReadQualitySamples.value) {
      section = '数据质量明细'
      const runId = run.id
      const issues = await readQualitySamples(runId)
      if (!stillCurrent() || !canReadQualitySamples.value || runId !== latestRun.value?.id) { return }
      sampledRunId.value = runId
      qualityIssues.value = issues.data
      markQualitySectionFresh('数据质量明细')
    }
    ElMessage.success('数据质量检查已完成')
  }
  catch (error: unknown) {
    if (!stillCurrent()) { return }
    if (!failedSections.value.includes(section)) { failedSections.value.push(section) }
    if (isSessionAccessDenied(error)) {
      qualityIssues.value = []
      delete sectionRefreshedAt['数据质量明细']
    }
    const message = error instanceof Error ? error.message : '数据质量检查失败'
    ElMessage.error(message)
  }
  finally {
    qualityRunning.value = false
  }
}

function openGrafana() {
  const configuredUrl = String(import.meta.env.VITE_GRAFANA_URL || '').trim()
  const dashboardUid = String(import.meta.env.VITE_GRAFANA_DASHBOARD_UID || 'mrr-application-overview').trim()
  const baseUrl = configuredUrl || `${window.location.protocol}//${window.location.hostname}:3000`
  const normalizedBaseUrl = baseUrl.replace(/\/+$/, '')
  const url = `${normalizedBaseUrl}/d/${encodeURIComponent(dashboardUid)}`
  window.open(url, '_blank', 'noopener,noreferrer')
}

const active = ref(false)
const visibility = useDocumentVisibility()
// 页头说明：刷新状态文案。E2E 通过 .mrr-page-header__description 读取「上次完整刷新」时间。
// 从未完整刷新过时给可读的说明，而不是恒显时间占位符「--」。
const refreshDescription = computed(() => {
  if (readDenied.value) { return '监控读取权限已失效' }
  const mode = autoRefresh.value ? '每 15 秒自动刷新' : '自动刷新已暂停'
  const timing = lastRefresh.value ? `上次完整刷新 ${lastRefresh.value}` : '尚未完成过一次完整刷新'
  return `运行指标${mode} · ${timing}`
})
// 分区级失败摘要：说明每个失败分区「最后一次取得数据的时间」或「本次会话尚未取得过数据」。
const sectionRefreshSummary = computed(() => {
  if (!failedSections.value.length) {
    return ''
  }
  return failedSections.value
    .map(label => sectionRefreshedAt[label]
      ? `${label}上次取得数据 ${sectionRefreshedAt[label]}`
      : `${label}本次会话尚未取得过数据`)
    .join('；')
})
const alertDescription = computed(() => {
  const base = `${failedSections.value.join('、')}未取得新数据，相应区域可能显示上次读取的值。`
  return sectionRefreshSummary.value ? `${base} ${sectionRefreshSummary.value}` : base
})
const shouldPoll = computed(() => active.value && canReadSystem.value && !readDenied.value && autoRefresh.value && visibility.value === 'visible')
const { pause, resume } = useIntervalFn(() => {
  if (shouldPoll.value) {
    void loadAll(false)
  }
}, 15_000, { immediate: false })

watch(shouldPoll, (enabled) => {
  if (enabled) {
    resume()
  }
  else {
    pause()
  }
})

onMounted(() => {
  active.value = true
  void loadAll()
})

onActivated(() => {
  // KeepAlive also activates on first mount, which already starts the initial read.
  if (!active.value) {
    active.value = true
    if (shouldPoll.value) {
      void loadAll(false)
    }
  }
})

onDeactivated(() => {
  active.value = false
})
onUnmounted(pause)
</script>

<template>
  <MrrPageShell compact class="monitoring-page" :class="{ 'monitoring-page--paired': paired }" :data-layout="layout">
    <MrrPageHeader
      title="系统与数据库监控"
      :description="refreshDescription"
    >
      <template #actions>
        <el-button @click="openGrafana">
          Grafana 看板
        </el-button>
        <el-button :disabled="readDenied" @click="autoRefresh = !autoRefresh">
          {{ autoRefresh ? '暂停刷新' : '恢复刷新' }}
        </el-button>
        <el-button type="primary" :loading="loading" :disabled="qualityRunning || !canReadSystem" @click="loadAll()">
          立即刷新
        </el-button>
      </template>
    </MrrPageHeader>

    <el-alert
      v-if="failedSections.length"
      title="本次监控刷新未完整完成"
      :description="alertDescription"
      type="warning"
      :closable="false"
      show-icon
    />
    <section ref="summaryRoot" aria-label="监控摘要与诊断入口" class="monitor-summary mrr-metric-grid mrr-metric-grid--compact mrr-metric-grid--four mrr-metric-grid--mobile-compact">
      <MrrMetricCard
        v-for="item in summaryCards"
        :key="item.label"
        :label="item.label"
        :value="item.value"
        :note="item.note"
        :tone="item.tone"
        :icon="item.icon"
        :anchor="!databaseReady && item.anchor === '#monitor-connections' ? '#monitor-database' : item.anchor"
      />
    </section>

    <CurrentSystemPanel
      :samples="currentSamples"
      :paused="!shouldPoll"
      :stale="resourceStale"
      :processors="systemInfo.operatingSystem?.availableProcessors"
      :connection-limit="databaseOverview.database?.max_connections"
      :uptime="runtimeInfo.uptimeFormatted"
    />

    <section class="monitor-grid" aria-label="数据库和应用详情">
      <MrrSectionCard id="monitor-database" tabindex="-1" class="monitor-card mrr-focus-surface" title="PostgreSQL 运行状态" icon="i-lucide:database">
        <template #actions>
          <span v-if="hasStaleData('健康状态', '数据库概览')" class="monitor-stale">部分数据未更新</span>
          <MrrStatusTag :tone="statusTone(databaseStatus)" :label="databaseStatus" />
        </template>

        <AppLoading v-if="loading && !databaseReady" type="stats" :cols="2" />
        <AppError v-else-if="!databaseReady" size="compact" message="尚未取得数据库概览" @retry="loadAll()" />
        <template v-else>
          <dl class="monitor-readings">
            <div v-for="item in workload" :key="item.label">
              <dt>{{ item.label }}</dt>
              <dd :class="{ 'monitor-attention': item.current && (item.value ?? 0) > 0 }">
                {{ formatNumber(item.value) }}
              </dd>
            </div>
          </dl>
          <div id="monitor-connections" class="progress-grid mrr-focus-surface" role="group" aria-label="连接使用率" tabindex="-1">
            <div v-for="gauge in gauges" :key="gauge.label">
              <div class="progress-label">
                <span>{{ gauge.label }}</span>
                <strong>{{ formatPercent(gauge.value) }}</strong>
              </div>
              <el-progress
                v-if="gauge.value != null"
                :aria-label="gauge.label"
                :percentage="gauge.value"
                :show-text="false"
                :status="gauge.value >= 90 ? 'exception' : gauge.value >= 80 ? 'warning' : undefined"
              />
            </div>
          </div>
          <dl class="monitor-facts">
            <div><dt>事务提交</dt><dd>{{ formatNumber(databaseOverview.transactions?.commits) }}</dd></div>
            <div><dt>事务回滚</dt><dd>{{ formatNumber(databaseOverview.transactions?.rollbacks) }}</dd></div>
            <div><dt>数据库大小</dt><dd>{{ formatFileSize(databaseOverview.database?.size_bytes) }}</dd></div>
            <div><dt>缓存命中率</dt><dd>{{ formatPercent(databaseOverview.transactions?.cache_hit_ratio) }}</dd></div>
            <div><dt>数据库</dt><dd>{{ databaseOverview.database?.name || '—' }}</dd></div>
            <div><dt>运行时长</dt><dd>{{ formatDurationSeconds(databaseOverview.database?.uptime_seconds) }}</dd></div>
            <div class="monitor-version">
              <dt>版本</dt><dd>{{ databaseOverview.database?.version || '—' }}</dd>
            </div>
          </dl>
        </template>
      </MrrSectionCard>

      <MrrSectionCard class="monitor-card" title="应用运行状态" icon="i-lucide:cpu">
        <template #actions>
          <span v-if="hasStaleData('健康状态', '内存', '系统信息')" class="monitor-stale">部分数据未更新</span>
          <MrrStatusTag :tone="statusTone(String(healthStatus.status || 'UNKNOWN'))" :label="healthStatus.status || 'UNKNOWN'" />
        </template>
        <AppLoading v-if="loading && !applicationReady" type="stats" :cols="2" />
        <AppError v-else-if="!applicationReady" size="compact" message="尚未取得应用运行数据" @retry="loadAll()" />
        <template v-else>
          <dl class="monitor-readings">
            <div><dt>已用堆内存</dt><dd>{{ memoryInfo.heap?.used || '—' }}</dd></div>
            <div><dt>已用非堆内存</dt><dd>{{ memoryInfo.nonHeap?.used || '—' }}</dd></div>
          </dl>
          <dl class="monitor-facts monitor-facts--runtime">
            <div><dt>堆内存上限</dt><dd>{{ memoryInfo.heap?.max === '-1' ? '—' : memoryInfo.heap?.max || '—' }}</dd></div>
            <div><dt>已提交堆内存</dt><dd>{{ memoryInfo.heap?.committed || '—' }}</dd></div>
            <div><dt>JVM 可用处理器</dt><dd>{{ systemInfo.jvm?.availableProcessors ?? '—' }}</dd></div>
            <div><dt>应用</dt><dd>{{ systemInfo.application?.name || '—' }}</dd></div>
            <div><dt>Java</dt><dd>{{ systemInfo.jvm?.javaVersion || '—' }}</dd></div>
            <div><dt>操作系统</dt><dd>{{ platform }}</dd></div>
          </dl>
        </template>
      </MrrSectionCard>
    </section>

    <div class="monitor-comparison">
      <MrrSectionCard class="monitor-card" icon="i-lucide:clipboard-check" title="数据质量监控" description="最近一次检查结果 · 按批次汇总">
        <template #actions>
          <div class="quality-actions">
            <MrrStatusTag :tone="statusTone(checking ? 'RUNNING' : latestRun?.status)" :label="qualityState" />
            <el-button v-if="canRunQualityCheck" type="primary" :loading="checking" @click="runQualityCheck">
              立即检查
            </el-button>
          </div>
        </template>

        <p v-if="qualityReady && qualitySummary.enabled === false" class="monitor-samples-note">
          定时检查未启用{{ canRunQualityCheck ? '，可手动执行检查。' : '。' }}
        </p>
        <AppLoading v-if="loading && !qualityReady" type="stats" :cols="4" />
        <AppError v-else-if="!qualityReady" size="compact" message="尚未取得数据质量摘要" @retry="loadAll()" />
        <AppEmpty v-else-if="!latestRun && !qualitySummary.checks?.length" size="compact" icon="i-lucide:clipboard-check" :description="checking ? '正在执行数据质量检查' : '尚未执行数据质量检查'" />
        <template v-else>
          <div class="quality-summary mrr-stat-strip mrr-stat-strip--4">
            <div class="mrr-stat-tile">
              <span class="mrr-stat-tile__label">严重异常</span><strong class="mrr-stat-tile__value" :class="{ 'mrr-stat-tile__value--danger': (criticalIssues ?? 0) > 0 }">{{ latestRun ? formatNumber(criticalIssues) : '—' }}</strong>
            </div>
            <div class="mrr-stat-tile">
              <span class="mrr-stat-tile__label">警告</span><strong class="mrr-stat-tile__value" :class="{ 'mrr-stat-tile__value--warning': (warningIssues ?? 0) > 0 }">{{ latestRun ? formatNumber(warningIssues) : '—' }}</strong>
            </div>
            <div class="mrr-stat-tile">
              <span class="mrr-stat-tile__label">检查项</span><strong class="mrr-stat-tile__value">{{ latestRun?.check_count ?? '—' }}</strong>
            </div>
            <div class="mrr-stat-tile">
              <span class="mrr-stat-tile__label">完成时间</span><strong class="mrr-stat-tile__value mrr-stat-tile__value--text">{{ formatDate(latestRun?.completed_at) }}</strong>
            </div>
          </div>

          <el-table :data="qualitySummary.checks" stripe border empty-text="尚未执行数据质量检查">
            <el-table-column v-bind="tableSequenceColumn()" />
            <el-table-column prop="check_name" label="检查项" :min-width="paired ? 156 : 220" />
            <el-table-column prop="check_code" label="代码" :min-width="paired ? 158 : 210" />
            <el-table-column label="级别" width="128" class-name="mrr-table-status-column">
              <template #default="scope">
                <MrrStatusTag :tone="scope.row.severity === 'CRITICAL' ? 'danger' : 'warning'" :label="scope.row.severity" />
              </template>
            </el-table-column>
            <el-table-column prop="issue_count" align="right" label="异常数" width="110" sortable />
            <el-table-column prop="sampled_count" align="right" label="已保存样本" width="120" />
          </el-table>
        </template>
      </MrrSectionCard>

      <MrrSectionCard id="monitor-issues" tabindex="-1" class="monitor-card mrr-focus-surface" icon="i-lucide:triangle-alert" title="异常样本">
        <!-- 样本范围与新鲜度是实时状态，保留在卡片正文中可见，不收入标题说明图标。 -->
        <p class="monitor-samples-note">
          {{ samplesDescription }}
        </p>
        <el-alert v-if="!canReadQualitySamples" title="查看异常样本需要病案读取权限" type="info" :closable="false" />
        <AppLoading v-else-if="loading && !issuesReady" type="table" :rows="4" />
        <AppError v-else-if="!issuesReady" size="compact" message="尚未取得异常样本" @retry="loadAll()" />
        <AppEmpty v-else-if="!qualityIssues.length" size="compact" :description="emptySamples" />
        <el-table v-else :data="qualityIssues" stripe border max-height="460">
          <el-table-column v-bind="tableSequenceColumn()" />
          <el-table-column prop="severity" label="级别" width="128" class-name="mrr-table-status-column">
            <template #default="scope">
              <MrrStatusTag
                v-if="scope.$index === firstCriticalIndex"
                id="monitor-first-critical" :key="scope.row.id" tabindex="-1"
                role="group" :aria-label="`严重异常样本：${scope.row.check_name}`"
                tone="danger" :label="scope.row.severity"
              />
              <MrrStatusTag v-else :tone="scope.row.severity === 'CRITICAL' ? 'danger' : 'warning'" :label="scope.row.severity" />
            </template>
          </el-table-column>
          <el-table-column prop="check_name" label="检查项" :min-width="paired ? 144 : 180" />
          <el-table-column prop="bah" label="病案号" :width="paired ? 104 : 120" />
          <el-table-column prop="sjh" label="上架号" :width="paired ? 104 : 120" />
          <el-table-column prop="detail" label="说明" :min-width="paired ? 180 : 260" show-overflow-tooltip />
        </el-table>
      </MrrSectionCard>
    </div>

    <!-- 两个按视区加载的历史区块紧邻放置，避免样本跳转途中扩高而改变落点。 -->
    <slot v-if="canReadSystem && !readDenied" name="response" />
    <div class="monitor-comparison monitor-comparison--capacity">
      <slot v-if="canReadSystem && !readDenied" name="availability" />

      <MrrSectionCard class="monitor-card" icon="i-lucide:hard-drive" title="数据库占用最大的表" description="按表与索引合计占用量统计">
        <AppLoading v-if="loading && !databaseReady" type="table" :rows="4" />
        <AppError v-else-if="!databaseReady" size="compact" message="尚未取得表容量数据" @retry="loadAll()" />
        <el-table v-else :data="databaseOverview.tables" stripe border max-height="460" empty-text="暂无表统计">
          <el-table-column v-bind="tableSequenceColumn()" />
          <el-table-column prop="table_name" label="表" min-width="180" />
          <el-table-column label="总大小" align="right" width="120">
            <template #default="scope">
              {{ formatFileSize(scope.row.total_bytes) }}
            </template>
          </el-table-column>
          <el-table-column prop="live_rows" align="right" label="有效行" width="110" />
          <el-table-column prop="dead_rows" align="right" label="死元组" width="110" />
          <el-table-column label="最近自动清理" min-width="180">
            <template #default="scope">
              {{ formatDate(scope.row.last_autovacuum) }}
            </template>
          </el-table-column>
        </el-table>
      </MrrSectionCard>
    </div>
  </MrrPageShell>
</template>

<style scoped>
.quality-actions,
.progress-label {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
  justify-content: space-between;
}

.monitor-samples-note {
  margin: 0 0 var(--mrr-space-3);
  font-size: var(--mrr-font-size-xs);
  line-height: 1.45;
  color: var(--mrr-muted-foreground);
}

.monitor-summary {
  --mrr-summary-min-height: 78px;

  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.monitor-summary :deep(.mrr-metric-card .el-card__body) {
  grid-template-columns: 34px minmax(0, 1fr);
  gap: var(--mrr-space-2);
  padding: var(--mrr-space-2) var(--mrr-space-3);
}

.monitor-summary :deep(.mrr-metric-card__icon) {
  width: 34px;
  height: 34px;
  font-size: 20px;
  border-radius: var(--mrr-radius-md);
}

.monitoring-page--paired {
  .monitor-comparison {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    align-items: start;
  }

  .monitor-comparison--capacity {
    grid-template-columns: minmax(0, 46fr) minmax(0, 54fr);
  }

  .monitor-comparison > :only-child {
    grid-column: 1 / -1;
  }
}

.monitor-comparison,
.monitor-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-page-gap);
}

.monitor-readings,
.monitor-facts,
.progress-grid {
  display: grid;
  gap: var(--mrr-space-3) var(--mrr-space-4);
  margin: 0;
  font-size: var(--mrr-font-size-sm);
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}

.monitor-readings {
  grid-auto-columns: minmax(0, 1fr);
  grid-auto-flow: column;
}

.monitor-card dt {
  color: var(--mrr-muted-foreground);
}

.monitor-card dd {
  margin: 0;
  font-weight: var(--mrr-font-weight-heading);
}

.monitor-readings dd {
  margin-top: var(--mrr-space-1);
  font-size: var(--mrr-font-size-title-compact);
  line-height: 1.3;
}

.monitor-stale {
  font-size: var(--mrr-font-size-xs);
}

.monitor-stale,
.monitor-attention {
  color: var(--mrr-tone-warning-ink);
}

.monitor-facts,
.progress-grid {
  grid-template-columns: repeat(2, minmax(0, 1fr));
  padding-top: var(--mrr-space-4);
  margin-top: var(--mrr-space-4);
  border-top: 1px solid var(--el-border-color-lighter);
}

.monitor-facts > div {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-1) var(--mrr-space-2);
  align-items: baseline;
  justify-content: space-between;
}

.monitor-version {
  grid-column: 1 / -1;
}

.monitor-version dd {
  font-size: var(--mrr-font-size-xs);
}

.monitor-card {
  width: 100%;
  min-width: 0;
  border-radius: var(--mrr-radius-card);
}

#monitor-issues,
#monitor-database,
#monitor-connections {
  scroll-margin-top: calc(var(--g-page-sticky-start, 0px) + var(--mrr-page-gap));
}

/* 为表头和邻近行留出上下文；焦点跟随用户激活，不随轮询移动。 */
#monitor-first-critical {
  scroll-margin-top: calc(var(--g-page-sticky-start, 0px) + 4 * var(--mrr-table-row-height));
}

#monitor-first-critical:focus {
  outline: 2px solid var(--mrr-ring);
  outline-offset: 2px;
}

.progress-label {
  flex-wrap: wrap;
  margin-bottom: var(--mrr-space-2);
  font-size: var(--mrr-font-size-sm);
}

/* 摘要块外观由共享 .mrr-stat-tile 提供，这里只保留与下方表格的距离。 */
.quality-summary {
  margin-bottom: var(--mrr-space-4);
}

.monitoring-page[data-layout="wide"] {
  .monitor-summary {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }

  .monitor-grid {
    grid-template-columns: minmax(0, 3fr) minmax(300px, 2fr);
  }

  .monitor-facts--runtime {
    grid-template-columns: minmax(0, 1fr);
  }
}

.monitoring-page[data-layout="compact"] {
  .monitor-facts,
  .progress-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .monitor-summary :deep(.mrr-metric-card .el-card__body) {
    grid-template-columns: minmax(0, 1fr);
  }

  .monitor-summary :deep(.mrr-metric-card__icon) {
    display: none;
  }
}
</style>
