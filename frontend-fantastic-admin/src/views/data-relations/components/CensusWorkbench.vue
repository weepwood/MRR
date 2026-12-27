<script setup lang="ts">
import type { CensusAction, CensusJob, CensusKind, CensusObservation, CensusReviewTarget, CensusSummary } from '@/api/modules/census'
import { advanceCensusJob, createCensusJob, getCensusIssues, getCensusMatrix, getCensusSummary, listCensusJobs, transitionCensusJob } from '@/api/modules/census'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import MrrCursorPagination from '@/components/MrrCursorPagination/index.vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrFilterBar from '@/components/MrrFilterBar/index.vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import { formatDateTime } from '@/utils/display-format'
import { createRequestNonce } from '@/utils/external-archive-signature'
import { getRequestErrorMessage } from '@/utils/request-error-message'
import { hasPermission } from '@/utils/session'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { candidateFilters, censusLabel, censusTone, linkFilters, shelfFilters } from './census-labels'
import { mergeCensusProgress, pendingCensusJobs } from './census-progress'
import CensusReviewDialog from './CensusReviewDialog.vue'
import CensusShelfGroups from './CensusShelfGroups.vue'

const props = defineProps<{ active: boolean }>()
const emit = defineEmits<{ locate: [shelf: string] }>()
const reviewTarget = ref<CensusReviewTarget>()
const scanMode = ref<'ISSUES' | 'GROUPS'>('ISSUES')
const canLocate = computed(() => hasPermission('record:read') && hasPermission('system:read'))
const allowed = computed(() => hasPermission('system:manage') && hasPermission('record:manage'))
const kind = ref<CensusKind>('SHELF')
const jobs = ref<CensusJob[]>([])
const selected = ref<CensusJob>()
const summary = ref<CensusSummary>()
const rows = ref<CensusObservation[]>([])
const listBusy = ref(false)
const detailBusy = ref(false)
const detailTarget = ref<HTMLElement>()
const commandBusy = ref(false)
const listError = ref(false)
const detailError = ref(false)
const commandError = ref('')
const denied = ref(false)
const jobPage = ref(1)
const jobCursors = ref<(string | undefined)[]>([undefined])
const jobNext = ref<string | null>(null)
const rowPage = ref(1)
const rowCursors = ref<(string | undefined)[]>([undefined])
const rowNext = ref<string | null>(null)
const filter = ref('ALL')
const link = ref('')
const candidate = ref('')
const createOpen = ref(false)
const from = ref('')
const to = ref('')
const automatic = ref(false)
const cancelOpen = ref(false)
let pendingCreate: { fingerprint: string, key: string } | undefined
let generation = 0
let listVersion = 0
let detailVersion = 0
let listAbort: AbortController | undefined
let detailAbort: AbortController | undefined

const matrixColumns = [
  ['allocation_state', '编号登记'],
  ['master_state', '病案主档'],
  ['statistics_state', '统计'],
  ['patient_state', '患者'],
  ['box_state', '装箱'],
  ['scan_state', '影像'],
] as const
const pending = computed(() => pendingCensusJobs(jobs.value))
const pausedCount = computed(() => pending.value.filter(job => job.status === 'PAUSED').length)
const current = computed(() => summary.value?.job)
const progress = computed(() => current.value?.total ? Math.min(100, current.value.processed / current.value.total * 100) : 0)
const activeJob = computed(() => selected.value?.status === 'READY' || selected.value?.status === 'PAUSED')
const numberText = (n?: number) => n == null ? '—' : n.toLocaleString('zh-CN')
function openReview(entity: string | number) {
  if (!props.active || !allowed.value || denied.value || !selected.value || commandBusy.value || detailBusy.value) { return }
  reviewTarget.value = { kind: kind.value, job: selected.value.id, entity: String(entity) }
}
function clearDetail() {
  reviewTarget.value = undefined
  detailVersion++
  detailAbort?.abort()
  selected.value = undefined
  summary.value = undefined
  rows.value = []
  detailBusy.value = false
  detailError.value = false
  rowPage.value = 1
  rowCursors.value = [undefined]
  rowNext.value = null
}
function reset() {
  generation++
  listVersion++
  listAbort?.abort()
  clearDetail()
  jobs.value = []
  listBusy.value = false
  listError.value = false
  commandBusy.value = false
  commandError.value = ''
  jobPage.value = 1
  jobCursors.value = [undefined]
  jobNext.value = null
  createOpen.value = false
  cancelOpen.value = false
  filter.value = 'ALL'
  link.value = ''
  candidate.value = ''
  scanMode.value = 'ISSUES'
}
function deny() {
  reset()
  pendingCreate = undefined
  from.value = ''
  to.value = ''
  automatic.value = false
  denied.value = true
}
async function loadJobs(page = 1, preferred?: string) {
  if (!allowed.value || denied.value || !props.active) { return }
  const version = ++listVersion
  listAbort?.abort()
  const controller = new AbortController()
  listAbort = controller
  listBusy.value = true
  listError.value = false
  try {
    const result = (await listCensusJobs(kind.value, jobCursors.value[page - 1], controller.signal)).data
    if (version !== listVersion || !allowed.value || !props.active) { return }
    if (!result) { throw new Error('缺少任务结果') }
    jobs.value = result.rows
    jobPage.value = page
    jobNext.value = result.nextCursor
    jobCursors.value = [...jobCursors.value.slice(0, page), ...(result.nextCursor ? [result.nextCursor] : [])]
    const next = result.rows.find(job => job.id === (preferred ?? selected.value?.id)) ?? result.rows[0]
    if (next) { await selectJob(next) }
    else { clearDetail() }
  }
  catch (error) {
    if (version !== listVersion) { return }
    if (isSessionAccessDenied(error)) { deny() }
    else { jobs.value = []; clearDetail(); listError.value = true }
  }
  finally { if (version === listVersion) { listBusy.value = false } }
}
async function selectJob(job: CensusJob) {
  clearDetail()
  selected.value = job
  await loadDetail(1)
}
async function showPending() {
  const next = pending.value[0]
  if (!next || commandBusy.value || listBusy.value || detailBusy.value) { return }
  await selectJob(next)
  if (selected.value?.id === next.id) {
    detailTarget.value?.focus()
  }
}
async function loadDetail(page = 1) {
  const job = selected.value
  if (!job || !allowed.value || denied.value || !props.active) { return }
  const version = ++detailVersion
  detailAbort?.abort()
  const controller = new AbortController()
  detailAbort = controller
  detailBusy.value = true
  detailError.value = false
  rows.value = []
  try {
    const after = rowCursors.value[page - 1]
    const [headResult, detailResult] = await Promise.allSettled([
      getCensusSummary(kind.value, job.id, controller.signal),
      kind.value === 'SHELF' ? getCensusMatrix(job.id, filter.value, after, controller.signal) : getCensusIssues(job.id, link.value || undefined, candidate.value || undefined, after, controller.signal),
    ])
    if (version !== detailVersion || !allowed.value || !props.active) { return }
    // A faster transport error must not hide an access denial from the other request.
    for (const result of [headResult, detailResult]) {
      if (result.status === 'rejected' && isSessionAccessDenied(result.reason)) { deny(); return }
    }
    if (headResult.status !== 'fulfilled' || detailResult.status !== 'fulfilled') { throw new Error('普查读取失败') }
    const head = headResult.value
    const details = detailResult.value
    if (!Array.isArray(head.data?.categories) || !Array.isArray(details.data?.rows)) { throw new Error('缺少普查结果') }
    const updated = mergeCensusProgress(job, head.data.job)
    summary.value = head.data
    selected.value = updated
    jobs.value = jobs.value.map(row => row.id === updated.id ? updated : row)
    rows.value = details.data.rows
    rowPage.value = page
    rowNext.value = details.data.nextCursor
    rowCursors.value = [...rowCursors.value.slice(0, page), ...(rowNext.value ? [rowNext.value] : [])]
  }
  catch (error) {
    if (version !== detailVersion) { return }
    if (isSessionAccessDenied(error)) { deny() }
    else { summary.value = undefined; detailError.value = true }
  }
  finally { if (version === detailVersion) { detailBusy.value = false } }
}
function resetFilters() {
  rowCursors.value = [undefined]
  rowNext.value = null
  rowPage.value = 1
  void loadDetail(1)
}
watch([filter, link, candidate], () => { if (selected.value && props.active) { resetFilters() } })
watch(kind, () => { reset(); void loadJobs() })
watch([allowed, () => useUserStore().token, () => useUserStore().sessionEpoch], () => {
  reset()
  pendingCreate = undefined
  from.value = ''
  to.value = ''
  automatic.value = false
  denied.value = false
  if (allowed.value && props.active) { void loadJobs() }
}, { flush: 'sync' })
watch(() => props.active, (active) => {
  if (active) { void loadJobs() }
  else { reset() }
}, { immediate: true })
onBeforeUnmount(reset)

function refresh() {
  denied.value = false
  jobCursors.value = [undefined]
  void loadJobs()
}
function openCreate() {
  commandError.value = ''
  createOpen.value = true
}
function validateRange() {
  if (kind.value !== 'SHELF') { return true }
  if (!/^\d{1,19}$/.test(from.value) || !/^\d{1,19}$/.test(to.value)) { return false }
  const start = BigInt(from.value)
  const end = BigInt(to.value)
  return start > BigInt(0) && end >= start && end <= BigInt('9223372036854775807') && end - start < BigInt(100000)
}
async function create() {
  if (commandBusy.value || !allowed.value || denied.value) { return }
  if (!validateRange()) { commandError.value = '请输入有效的正整数区间（最多 100,000 个编号）'; return }
  const payload = { automatic: automatic.value, ...(kind.value === 'SHELF' ? { from: BigInt(from.value).toString(), to: BigInt(to.value).toString() } : {}) }
  const fingerprint = JSON.stringify([kind.value, payload])
  if (pendingCreate?.fingerprint !== fingerprint) { pendingCreate = { fingerprint, key: createRequestNonce() } }
  const version = generation
  commandBusy.value = true
  commandError.value = ''
  try {
    const result = (await createCensusJob(kind.value, { ...payload, creationKey: pendingCreate.key })).data
    if (version !== generation) { return }
    if (!result) { throw new Error('缺少创建结果') }
    pendingCreate = undefined
    automatic.value = false
    createOpen.value = false
    jobCursors.value = [undefined]
    await loadJobs(1, result.id)
  }
  catch (error) {
    if (version !== generation) { return }
    if (isSessionAccessDenied(error)) { deny() }
    else { commandError.value = getRequestErrorMessage(error) }
  }
  finally { if (version === generation) { commandBusy.value = false } }
}
async function command(action: CensusAction | 'ADVANCE') {
  const job = selected.value
  if (!job || !current.value || commandBusy.value || listBusy.value || detailBusy.value || !allowed.value || denied.value) { return }
  const version = generation
  commandBusy.value = true
  commandError.value = ''
  cancelOpen.value = false
  try {
    if (action === 'ADVANCE') { await advanceCensusJob(kind.value, job.id, current.value.revision) }
    else { await transitionCensusJob(kind.value, job.id, action, current.value.revision) }
  }
  catch (error) {
    if (version !== generation) { return }
    if (isSessionAccessDenied(error)) { deny(); return }
    commandError.value = getRequestErrorMessage(error)
  }
  finally {
    if (version === generation) {
      await loadJobs(jobPage.value, job.id)
      commandBusy.value = false
    }
  }
}
</script>

<template>
  <div class="census-stack">
    <MrrSectionCard title="历史数据普查" description="按批保存观测结果，不修改原始病案。未发现匹配不等于确认缺失。">
      <template #actions>
        <el-button :disabled="commandBusy || listBusy" @click="refresh">
          刷新
        </el-button>
        <el-button type="primary" :disabled="commandBusy || denied || !allowed" @click="openCreate">
          创建普查
        </el-button>
      </template>
      <MrrFilterBar embedded>
        <el-segmented v-model="kind" class="mrr-filter-field--option" :disabled="commandBusy" aria-label="普查类型" :options="[{ label: '上架号普查', value: 'SHELF' }, { label: '影像普查', value: 'SCAN' }]" />
      </MrrFilterBar>
      <el-alert title="执行功能由服务端开关控制；自动执行需明确选择。影像普查不提供未经验证的总数或百分比。" type="info" :closable="false" />
      <section v-if="!denied && !listError && jobs.length" class="census-pending" aria-label="本页待处理任务">
        <strong>本页待处理 {{ pending.length }} 项</strong>
        <span>已暂停 {{ pausedCount }} 项</span>
        <span>待手动推进或重试 {{ pending.length - pausedCount }} 项</span>
        <el-button v-if="pending.length" link type="primary" :disabled="listBusy || commandBusy || detailBusy" @click="showPending">
          查看待处理任务
        </el-button>
      </section>
      <AppError v-if="denied || listError" :message="denied ? '普查访问权限不足' : '任务列表读取失败'" @retry="refresh" />
      <el-table v-else v-loading="listBusy" :data="jobs" highlight-current-row :current-row-key="selected?.id" row-key="id" empty-text="暂无普查任务" @row-click="!commandBusy && !listBusy && selectJob($event as CensusJob)">
        <el-table-column prop="id" label="任务" width="105" />
        <el-table-column label="检查范围" min-width="180">
          <template #default="{ row }">
            {{ kind === 'SHELF' ? `${row.start_sjh} – ${row.end_sjh}` : `主键上界 ${row.upper_id}` }}
          </template>
        </el-table-column>
        <el-table-column label="状态" width="130">
          <template #default="{ row }">
            <MrrStatusTag :label="censusLabel(row.status)" :tone="censusTone(row.status)" />
          </template>
        </el-table-column>
        <el-table-column label="已检查" min-width="120">
          <template #default="{ row }">
            {{ numberText(row.processed) }}<template v-if="kind === 'SHELF'">
              / {{ numberText(row.total) }}
            </template>
          </template>
        </el-table-column>
        <el-table-column label="模式" width="100">
          <template #default="{ row }">
            {{ row.auto_run ? '自动' : '手动' }}
          </template>
        </el-table-column>
        <el-table-column label="更新时间" min-width="170">
          <template #default="{ row }">
            {{ formatDateTime(row.updated_at) }}
          </template>
        </el-table-column>
        <el-table-column label="操作" width="90">
          <template #default="{ row }">
            <el-button link type="primary" :disabled="commandBusy || listBusy" @click.stop="selectJob(row as CensusJob)">
              查看
            </el-button>
          </template>
        </el-table-column>
      </el-table>
      <MrrCursorPagination :page="jobPage" :max-reachable-page="jobCursors.length" :loading="listBusy || commandBusy" :can-previous="jobPage > 1" :can-next="!!jobNext" @jump="loadJobs($event)">
        <template #summary>
          本页 {{ jobs.length }} 个任务
        </template>
      </MrrCursorPagination>
    </MrrSectionCard>
    <MrrSectionCard v-if="selected && !denied" :title="`任务 #${selected.id}`" description="以下为已持久化的历史观测，各批次可能来自不同时间。任务完成不代表当前全量一致。">
      <template #actions>
        <el-button :disabled="detailBusy || commandBusy || !current || current.status !== 'READY'" @click="command('ADVANCE')">
          执行下一批
        </el-button>
        <el-button v-if="selected.status === 'READY'" :disabled="detailBusy || commandBusy || !current" @click="command('PAUSE')">
          暂停
        </el-button>
        <el-button v-if="selected.status === 'PAUSED'" :disabled="detailBusy || commandBusy || !current" @click="command('RESUME')">
          恢复
        </el-button>
        <el-button v-if="activeJob" :disabled="detailBusy || commandBusy || !current" @click="cancelOpen = true">
          取消任务
        </el-button>
      </template>
      <div ref="detailTarget" class="mrr-focus-surface" tabindex="-1" aria-live="polite">
        <template v-if="current && !detailBusy">
          {{ censusLabel(current.status) }} · 已检查 {{ numberText(current.processed) }} {{ kind === 'SHELF' ? '个编号' : '条影像记录' }}
        </template>
      </div>
      <el-alert v-if="commandError && !createOpen" :title="commandError" type="error" :closable="false" />
      <AppError v-if="detailError" message="任务结果读取失败，不能判断是否存在异常" @retry="loadDetail(rowPage)" />
      <div v-else v-loading="detailBusy" class="census-detail">
        <div v-if="current" class="census-summary">
          <MrrMetricCard icon="i-lucide:list-checks" label="已检查" :value="numberText(current.processed)" :note="kind === 'SHELF' ? '编号数量' : '影像记录数量'" />
          <MrrMetricCard v-if="kind === 'SHELF'" icon="i-lucide:list-ordered" label="计划编号" :value="numberText(current.total)" note="固定编号区间" />
          <template v-else>
            <MrrMetricCard icon="i-lucide:triangle-alert" label="异常观测行" :value="numberText(current.anomalyCount)" tone="warning" />
            <MrrMetricCard icon="i-lucide:link" label="规则匹配行" :value="numberText(current.verifiedCount)" note="历史规则观测，非完整身份确认" />
            <MrrMetricCard icon="i-lucide:file-x" label="失效标志行" :value="numberText(current.inactiveCount)" note="uploadflag=0，不代表文件损坏" />
          </template>
        </div>
        <el-progress v-if="kind === 'SHELF' && current" :percentage="Math.round(progress * 100) / 100" />
        <el-alert v-if="selected.last_failure" :title="`${censusLabel(selected.last_failure)} · 连续失败 ${selected.consecutive_failures} 次`" type="warning" :closable="false" />
        <el-alert v-if="summary?.categoryCoverageComplete === false" title="历史异常分类统计覆盖不完整，未统计的类别不能视为零。" type="warning" :closable="false" />
        <el-table v-if="summary?.categories.length" :data="summary.categories" size="small" max-height="260">
          <el-table-column :label="kind === 'SHELF' ? '数据维度' : '关联状态'" min-width="140">
            <template #default="{ row }">
              {{ censusLabel(row.dimension ?? row.link_state) }}
            </template>
          </el-table-column>
          <el-table-column :label="kind === 'SHELF' ? '观测状态' : '候选状态'" min-width="160">
            <template #default="{ row }">
              {{ censusLabel(row.state ?? row.candidate_state) }}
            </template>
          </el-table-column>
          <el-table-column prop="observed_count" label="数量" width="110" />
        </el-table>
        <el-segmented v-if="kind === 'SCAN'" v-model="scanMode" :disabled="commandBusy || detailBusy" aria-label="影像异常视图" :options="[{ label: '逐条异常', value: 'ISSUES' }, { label: '按上架号归集', value: 'GROUPS' }]" />
        <CensusShelfGroups v-if="kind === 'SCAN' && scanMode === 'GROUPS' && current && !detailBusy" :key="`${selected.id}-${current.revision}`" :job-id="selected.id" :can-locate="canLocate && !commandBusy" @denied="deny" @locate="emit('locate', $event)" @review="openReview" />
        <template v-if="kind === 'SHELF' || scanMode === 'ISSUES'">
          <MrrFilterBar embedded labelled layout="grid">
            <div v-if="kind === 'SHELF'" class="mrr-filter-field">
              <label for="census-matrix">矩阵状态</label>
              <el-select id="census-matrix" v-model="filter" class="mrr-single-select" aria-label="矩阵状态筛选" :disabled="commandBusy">
                <el-option v-for="(label, key) in shelfFilters" :key="key" :label="label" :value="key" />
              </el-select>
            </div>
            <template v-else>
              <div class="mrr-filter-field">
                <label for="census-link">影像关联状态</label>
                <el-select id="census-link" v-model="link" class="mrr-single-select" aria-label="影像关联状态" placeholder="全部关联状态" :disabled="commandBusy">
                  <el-option label="全部关联状态" value="" />
                  <el-option v-for="value in linkFilters" :key="value" :label="censusLabel(value)" :value="value" />
                </el-select>
              </div>
              <div class="mrr-filter-field">
                <label for="census-candidate">影像候选状态</label>
                <el-select id="census-candidate" v-model="candidate" class="mrr-single-select" aria-label="影像候选状态" placeholder="全部候选状态" :disabled="commandBusy">
                  <el-option label="全部候选状态" value="" />
                  <el-option v-for="value in candidateFilters" :key="value" :label="censusLabel(value)" :value="value" />
                </el-select>
              </div>
            </template>
          </MrrFilterBar>
          <el-table v-if="kind === 'SHELF'" :data="rows" row-key="shelf_number" empty-text="当前筛选暂无已观测记录">
            <el-table-column prop="shelf_number" label="上架号" min-width="130" />
            <el-table-column v-for="[key, label] in matrixColumns" :key="key" :label="label" min-width="150">
              <template #default="{ row }">
                <MrrStatusTag :label="censusLabel(row[key])" :tone="censusTone(row[key])" />
                <div v-if="key === 'box_state' && row.box_exception_observed" class="census-warning">
                  观察到装箱异常
                </div>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="145">
              <template #default="{ row }">
                <el-button link type="primary" :disabled="commandBusy || !canLocate" @click="emit('locate', row.shelf_number)">
                  定位病案
                </el-button>
                <el-button link type="primary" :disabled="commandBusy || detailBusy" @click="openReview(row.shelf_number)">
                  复核
                </el-button>
              </template>
            </el-table-column>
            <el-table-column label="观测时间" min-width="170">
              <template #default="{ row }">
                {{ formatDateTime(row.observed_at) }}
              </template>
            </el-table-column>
          </el-table>
          <el-table v-else :data="rows" row-key="scan_id" empty-text="当前筛选暂无已观测异常">
            <el-table-column prop="scan_id" label="影像 ID" width="130" />
            <el-table-column label="关联状态" min-width="160">
              <template #default="{ row }">
                <MrrStatusTag :label="censusLabel(row.link_state)" :tone="censusTone(row.link_state)" />
              </template>
            </el-table-column>
            <el-table-column label="编号候选" min-width="160">
              <template #default="{ row }">
                {{ censusLabel(row.candidate_state) }}
              </template>
            </el-table-column>
            <el-table-column label="操作" width="90">
              <template #default="{ row }">
                <el-button link type="primary" :disabled="commandBusy || detailBusy" @click="openReview(row.scan_id)">
                  复核
                </el-button>
              </template>
            </el-table-column>
            <el-table-column label="观测时间" min-width="170">
              <template #default="{ row }">
                {{ formatDateTime(row.observed_at) }}
              </template>
            </el-table-column>
          </el-table>
          <MrrCursorPagination :page="rowPage" :max-reachable-page="rowCursors.length" :loading="detailBusy || commandBusy" :can-previous="rowPage > 1" :can-next="!!rowNext" @jump="loadDetail($event)">
            <template #summary>
              本页 {{ rows.length }} 条观测
            </template>
          </MrrCursorPagination>
        </template>
      </div>
    </MrrSectionCard>
    <AppEmpty v-else-if="!listBusy && !listError && !denied" description="选择或创建普查任务后查看观测结果" />
    <CensusReviewDialog v-if="reviewTarget && active && allowed && !denied" :target="reviewTarget" @close="reviewTarget = undefined" @denied="deny" />
    <MrrDialog v-model="createOpen" title="创建普查任务" :closable="!commandBusy" :close-on-click-overlay="false" :close-on-press-escape="!commandBusy">
      <div class="census-detail">
        <p>{{ kind === 'SHELF' ? '指定已知编号范围，不推断未分配区间。' : '按创建时影像主键上界分批检查，不修改影像。' }}</p>
        <template v-if="kind === 'SHELF'">
          <label for="census-from">起始上架号</label>
          <el-input id="census-from" v-model="from" aria-label="起始上架号" :disabled="commandBusy" />
          <label for="census-to">结束上架号</label>
          <el-input id="census-to" v-model="to" aria-label="结束上架号" :disabled="commandBusy" />
        </template>
        <el-checkbox v-model="automatic" :disabled="commandBusy">
          允许后台自动推进（需服务端开启）
        </el-checkbox>
        <el-alert v-if="commandError" :title="commandError" type="error" :closable="false" />
      </div>
      <template #footer>
        <el-button :disabled="commandBusy" @click="createOpen = false">
          返回
        </el-button>
        <el-button type="primary" :loading="commandBusy" @click="create">
          创建
        </el-button>
      </template>
    </MrrDialog>
    <MrrDialog v-model="cancelOpen" title="取消普查任务" description="取消后不可继续推进，已保存的观测结果会保留。" show-cancel-button @confirm="command('CANCEL')" />
  </div>
</template>

<style scoped>
.census-stack,
.census-detail {
  display: grid;
  gap: var(--mrr-space-4);
  min-width: 0;
}

.census-pending {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3);
  align-items: center;
  padding: var(--mrr-space-3);
  font-size: var(--mrr-font-size-sm);
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-md);
}

.census-summary {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: var(--mrr-space-3);
}

.census-warning {
  font-size: 12px;
  color: var(--el-color-warning);
}
</style>
