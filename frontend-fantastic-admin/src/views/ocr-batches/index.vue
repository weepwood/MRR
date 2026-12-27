<script setup lang="ts">
import type { OcrBatch, OcrBatchPreview, OcrBatchRequest, OcrRevert } from '@/api/modules/ocr-batches'
import type { MrrTableAction } from '@/components/MrrTableActions/types'
import { useDocumentVisibility, useIntervalFn } from '@vueuse/core'
import { ElMessage } from 'element-plus'
import { computed, nextTick, onActivated, onBeforeUnmount, onDeactivated, onMounted, reactive, ref, watch } from 'vue'
import { actOnOcrBatch, createOcrBatch, listOcrBatches, listOcrBatchJobs, previewOcrBatch, previewOcrRollback, rollbackOcrBatchPage } from '@/api/modules/ocr-batches'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrDataTablePanel from '@/components/MrrDataTablePanel/index.vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import MrrTableActions from '@/components/MrrTableActions/index.vue'
import { useTableActionLayout } from '@/composables/useTableActionLayout'
import ClassificationReview from '@/features/archive/ocr/ClassificationReview.vue'
import { useUserStore } from '@/store/modules/user'
import { actionDialog } from '@/ui/components/ActionDialog'
import { getRequestErrorMessage } from '@/utils/request-error-message'
import { hasPermission as auth } from '@/utils/session'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { tableSequenceColumn } from '@/utils/table-sequence'
import BatchPaging from './BatchPaging.vue'

defineOptions({ name: 'OcrBatchesPage' })

/*
 * 批次状态的展示文案与色调。只影响显示：轮询、按钮可见性仍按原始状态码判断。
 * 未登记的状态码原样显示为中性色，不猜测含义；原始码保留在 title 中便于对照日志。
 */
const batchStatusMeta: Record<string, { label: string, tone: 'success' | 'info' | 'warning' | 'danger' | 'neutral' }> = {
  RUNNING: { label: '运行中', tone: 'info' },
  PAUSED: { label: '已暂停', tone: 'warning' },
  CANCEL_REQUESTED: { label: '取消中', tone: 'warning' },
  CANCELLED: { label: '已取消', tone: 'neutral' },
  SUCCESS: { label: '已完成', tone: 'success' },
  PARTIAL_SUCCESS: { label: '部分成功', tone: 'warning' },
  COMPLETED: { label: '已完成', tone: 'success' },
  FAILED: { label: '失败', tone: 'danger' },
}
function statusMeta(status: string) {
  return batchStatusMeta[status] ?? { label: status || '-', tone: 'neutral' as const }
}
const reasonLabels = new Map([
  ['READY', '运行条件已满足'],
  ['OUTSIDE_WINDOW', '等待夜间运行时段'],
  ['MEASUREMENT_UNAVAILABLE', '等待系统资源采样'],
  ['MEMORY_PRESSURE', '可用内存不足'],
  ['CPU_PRESSURE', '处理器持续高负载'],
  ['P95_UNAVAILABLE', '等待影像响应时间或基线数据'],
  ['IMAGE_LATENCY', '影像响应时间超出基线要求'],
  ['USER_PAUSED', '手动暂停'],
  ['AUTH_REVOKED', '权限已撤销，请核对授权'],
  ['AUTH_OR_QUEUE_BLOCKED', '请核对授权和任务队列后续跑'],
  ['REGISTRATION_FAILED', '任务登记失败，请排查数据后续跑'],
  ['QUEUE_FULL', '等待队列空位'],
  ['WAITING_AUTO_APPLY', '等待自动归类'],
  ['AUTO_APPLY_DISABLED', '自动归类已停用'],
])
const form = reactive<OcrBatchRequest>({ afterId: 0, upperId: 0, maxPages: 10000, idempotencyKey: '', autoApply: false })
const rangeError = computed(() => {
  if (![form.afterId, form.upperId, form.maxPages].every(Number.isInteger)) { return '请填写完整的整数范围和页数上限' }
  if (form.upperId !== 0 && form.upperId < form.afterId) { return '终点影像 ID 不能小于起点，填 0 表示当前最大值' }
  return ''
})
const batches = ref<OcrBatch[]>([])
const preview = ref<OcrBatchPreview | null>(null)
const previewScope = ref('')
const busy = ref(false)
const loadError = ref('')
const denied = ref(false)
// 接口只返回本页数组。每个成功前进的游标对应一整页，不推算总页数。
const batchSize = 20
const jobSize = 50
const batchCursors = ref<string[]>([])
const batchEnd = ref(false)
const paging = ref(false)
const jobCursors = ref<string[]>([])
const jobEnd = ref(false)
const jobPanel = ref<InstanceType<typeof MrrSectionCard>>()
const batchPanel = ref<InstanceType<typeof MrrDataTablePanel>>()
const childBatch = ref('')
const childJobs = ref<string[]>([])
const selectedJob = ref('')
const visibility = useDocumentVisibility()
const scope = computed(() => `${form.afterId}:${form.upperId}:${form.maxPages}:${form.autoApply}`)
const autoAvailable = ref(false)
const validPreview = computed(() => preview.value && previewScope.value === scope.value && (!form.autoApply || autoAvailable.value))
const rollbackId = ref('')
const rollbackOpen = ref(false)
const rollbackAfter = ref(0)
const rollbackRows = ref<OcrRevert[]>([])
const rollbackMessage = ref('')
const loading = ref(false)
const user = useUserStore()
const active = ref(true)
const available = computed(() => active.value && auth('ocr:batch-run') && auth('record:read') && auth('ocr:run'))
const canRollback = computed(() => available.value && auth('classification:review') && auth('classification:override'))
let generation = 0
let context = 0

async function loadPage(cursors: string[] = [], refresh = false) {
  if (!available.value || visibility.value === 'hidden') { return }
  const requestContext = context
  const version = ++generation
  loading.value = true
  paging.value = !refresh
  try {
    const result = await listOcrBatches(cursors.at(-1) ?? '')
    if (version !== generation) { return }
    if (!Array.isArray(result.data)) { throw new Error('批次响应无效') }
    denied.value = false
    loadError.value = ''
    if (cursors.length > batchCursors.value.length && !result.data.length) {
      batchEnd.value = true
      return
    }
    // 轮询只刷新本页。同一条末记录已经探到底时，保持末页提示。
    batchEnd.value = result.data.length < batchSize
      || (refresh && batchEnd.value && result.data.at(-1)?.id === batches.value.at(-1)?.id)
    batchCursors.value = cursors
    batches.value = result.data
    if (childBatch.value && !result.data.some(row => row.id === childBatch.value)) { clearJobs() }
  }
  catch (error) {
    if (requestContext !== context) { return }
    // 翻页只淘汰旧数据，当前会话的权限拒绝仍须清空所有批次详情。
    if (isSessionAccessDenied(error)) { resetContext(true) }
    else if (version === generation) { loadError.value = '批次读取失败，请稍后刷新' }
  }
  finally {
    if (version === generation) {
      loading.value = false
      paging.value = false
    }
  }
}
function reload() { return loadPage(batchCursors.value, true) }
function nextPage() {
  const cursor = batches.value.at(-1)?.id
  if (cursor && !paging.value) { return loadPage([...batchCursors.value, cursor]) }
}
function previousPage() {
  if (batchCursors.value.length && !paging.value) { return loadPage(batchCursors.value.slice(0, -1)) }
}
const polling = useIntervalFn(() => {
  if (!loading.value) { void reload() }
}, 3000, { immediate: false })
function resetContext(accessDenied = false) {
  denied.value = accessDenied
  busy.value = false
  rollbackAfter.value = 0
  previewScope.value = ''
  form.afterId = 0
  form.upperId = 0
  form.maxPages = 10000
  generation++
  context++
  polling.pause()
  loading.value = false
  batches.value = []
  batchCursors.value = []
  batchEnd.value = false
  paging.value = false
  loadError.value = ''
  preview.value = null
  form.idempotencyKey = ''
  form.autoApply = false
  autoAvailable.value = false
  clearJobs()
  rollbackOpen.value = false
  rollbackRows.value = []
  rollbackMessage.value = ''
  rollbackId.value = ''
  if (accessDenied) { loadError.value = '会话或权限已失效，请核对权限后刷新' }
}
watch([available, canRollback, () => user.sessionEpoch, () => auth('classification:read'), () => auth('classification:auto-apply'), () => auth('classification:review')], () => {
  resetContext()
  if (available.value) { void reload() }
}, { flush: 'sync' })
onActivated(() => { active.value = true })
onDeactivated(() => { active.value = false })
onBeforeUnmount(() => { active.value = false; generation++; context++ })
watch([visibility, batches], () => {
  if (visibility.value === 'visible' && batches.value.some(b => ['RUNNING', 'CANCEL_REQUESTED'].includes(b.status))) {
    polling.resume()
  }
  else { polling.pause() }
})
watch(visibility, (value) => {
  if (value === 'visible' && !loading.value) { void reload() }
})
watch(scope, () => {
  preview.value = null
  autoAvailable.value = false
  form.idempotencyKey = ''
}, { flush: 'sync' })
/*
 * 统一操作包装。失败提示走仓库统一的中文映射（getRequestErrorMessage）：
 * 服务端带中文 message 时原样透出（夜班排障需要线索），网络/超时/状态码
 * 也有各自的中文文案——不把 axios 的 "Network Error" 这类英文原文丢给操作员。
 */
async function attempt(work: (current: () => boolean) => Promise<void>) {
  if (busy.value || denied.value || !available.value) { return }
  const version = context
  const current = () => available.value && version === context
  busy.value = true
  try { await work(current) }
  catch (error) {
    if (!current()) { return }
    if (isSessionAccessDenied(error)) { resetContext(true) }
    else { ElMessage.error(getRequestErrorMessage(error)) }
  }
  finally { if (current()) { busy.value = false } }
}
async function inspect() {
  if (rangeError.value) { return }
  await attempt(async (current) => {
    preview.value = null
    autoAvailable.value = false
    const requestedScope = scope.value
    form.idempotencyKey ||= `batch-${Date.now()}-${Math.random().toString(36).slice(2)}`
    const result = await previewOcrBatch({ ...form })
    if (!current() || scope.value !== requestedScope || !form.idempotencyKey) { return }
    const data = result.data
    // 创建时上界 0 会重新取最大 ID，不能用异常响应替代用户确认的范围。
    if (!data || !Number.isInteger(data.upperId) || data.upperId < form.afterId || data.upperId > 2147483647
      || (form.upperId !== 0 && data.upperId !== form.upperId)
      || !Number.isInteger(data.eligibleInLimit) || data.eligibleInLimit < 0
      || data.eligibleInLimit > Math.min(form.maxPages, data.upperId - form.afterId)
      || typeof data.truncated !== 'boolean' || (data.truncated && data.eligibleInLimit !== form.maxPages)) {
      throw new Error('批次预览范围或页数异常，请重新预览')
    }
    autoAvailable.value = data.autoAvailable === true
      && typeof data.policyChecksum === 'string' && /^[a-f0-9]{64}$/i.test(data.policyChecksum)
      && Array.isArray(data.autoTypes) && data.autoTypes.length > 0
      && data.autoTypes.every(type => Number.isInteger(type) && type >= 1 && type <= 15)
    preview.value = data
    previewScope.value = requestedScope
  })
}
async function create() {
  if (!validPreview.value || !preview.value || !preview.value.eligibleInLimit) { return }
  await attempt(async (current) => {
    await createOcrBatch({ ...form, upperId: preview.value!.upperId, policyChecksum: form.autoApply ? preview.value!.policyChecksum : undefined })
    if (!current()) { return }
    preview.value = null
    autoAvailable.value = false
    form.idempotencyKey = ''
    await loadPage()
  })
}
async function action(id: string, value: 'pause' | 'resume' | 'cancel') {
  const status = batches.value.find(row => row.id === id)?.status
  if (!status || !['RUNNING', 'PAUSED'].includes(status)) { return }
  if ((value === 'pause' && status !== 'RUNNING') || (value === 'resume' && status !== 'PAUSED')) { return }
  await attempt(async (current) => {
    if (value === 'cancel') {
      try {
        await actionDialog.confirm(
          `取消后批次「${id}」停止处理，状态不可恢复为执行中；已完成的页保持不变。`,
          '取消识别批次',
          { type: 'warning', confirmButtonText: '取消批次', cancelButtonText: '保持运行' },
        )
      }
      catch { return }
    }
    if (!current() || !batches.value.some(row => row.id === id && row.status === status)) { return }
    await actOnOcrBatch(id, value)
    if (current()) { await reload() }
  })
}
function clearJobs() {
  childBatch.value = ''
  childJobs.value = []
  selectedJob.value = ''
  jobCursors.value = []
  jobEnd.value = false
}
async function children(id: string, move?: 'next' | 'previous') {
  if (!auth('classification:read') || paging.value || (move && id !== childBatch.value)) { return }
  const trigger = document.activeElement
  await attempt(async (current) => {
    let cursors: string[] = []
    if (move === 'next') {
      const cursor = childJobs.value.at(-1)
      if (!cursor || jobEnd.value) { return }
      cursors = [...jobCursors.value, cursor]
    }
    if (move === 'previous') {
      if (!jobCursors.value.length) { return }
      cursors = jobCursors.value.slice(0, -1)
    }
    const { data } = await listOcrBatchJobs(id, cursors.at(-1) ?? '')
    if (!current() || !batches.value.some(row => row.id === id)) { return }
    if (!Array.isArray(data)) { throw new Error('病案任务响应无效') }
    if (move === 'next' && !data.length) {
      jobEnd.value = true
      return
    }
    childBatch.value = id
    jobCursors.value = cursors
    jobEnd.value = data.length < jobSize
    childJobs.value = data
    selectedJob.value = data[0] ?? ''
    await nextTick()
    if (!move && current() && document.activeElement === trigger) {
      const panel: HTMLElement | undefined = jobPanel.value?.$el
      panel?.focus({ preventScroll: true })
      panel?.scrollIntoView({ block: 'start' })
    }
  })
}
async function returnToBatches() {
  const panel: HTMLElement | undefined = batchPanel.value?.$el
  const row = panel?.querySelector('.ocr-batches__current-actions')
  const trigger = row?.querySelector<HTMLButtonElement>('button[aria-label="查看明细与审核"]')
    ?? row?.querySelector<HTMLButtonElement>('.mrr-table-actions__button--more')
  clearJobs()
  await nextTick()
  if (trigger?.isConnected) { trigger.focus() }
}
const { maxInlineActions, actionColumnWidth } = useTableActionLayout(4, 2)
function batchActions(row: OcrBatch): MrrTableAction[] {
  return [
    { key: 'children', label: '查看明细与审核', visible: auth('classification:read'), icon: 'i-lucide:eye', placement: 'inline' },
    { key: 'pause', label: '暂停', icon: 'i-lucide:pause', visible: row.status === 'RUNNING' },
    { key: 'resume', label: '续跑', icon: 'i-lucide:play', visible: row.status === 'PAUSED' },
    { key: 'cancel', label: '取消', icon: 'i-lucide:circle-stop', tone: 'danger', visible: ['RUNNING', 'PAUSED'].includes(row.status) },
    { key: 'rollback', label: '回退预览', icon: 'i-lucide:rotate-ccw', tone: 'danger', visible: row.autoApply && canRollback.value, placement: 'overflow' },
  ]
}
function selectBatchAction(key: string, row: OcrBatch) {
  if (busy.value || !batchActions(row).some(item => item.key === key && item.visible !== false)) { return }
  if (key === 'children') { void children(row.id) }
  else if (key === 'rollback') { void inspectRollback(row.id) }
  else if (key === 'pause' || key === 'resume' || key === 'cancel') { void action(row.id, key) }
}
onMounted(() => void reload())
function validPreviewRows(rows: OcrRevert[] | undefined, after: number) {
  if (!Array.isArray(rows) || rows.length > 50 || !rows.every((row, index) =>
    row && Number.isSafeInteger(row.auditId) && row.auditId > (index ? rows[index - 1].auditId : after)
    && Number.isSafeInteger(row.scanId) && row.scanId > 0
    && Number.isSafeInteger(row.newType) && row.newType > 0
    && Number.isSafeInteger(row.typeVersion) && row.typeVersion >= 0
    && typeof row.eligible === 'boolean',
  )) {
    throw new Error('回退预览数据异常，请重新预览')
  }
  return rows
}
async function inspectRollback(id: string) {
  if (!canRollback.value) { return }
  await attempt(async (current) => {
    const rows = validPreviewRows((await previewOcrRollback(id)).data, 0)
    if (!current()) { return }
    rollbackId.value = id
    rollbackAfter.value = 0
    rollbackRows.value = rows
    rollbackMessage.value = ''
    rollbackOpen.value = true
  })
}
async function rollbackPage() {
  if (!canRollback.value || !rollbackOpen.value || !rollbackRows.value.some(row => row.eligible)) { return }
  await attempt(async (current) => {
    const id = rollbackId.value
    const expectedRows = rollbackRows.value.map(({ auditId, scanId, newType, typeVersion, eligible }) => ({ auditId, scanId, newType, typeVersion, eligible }))
    // 一旦发出写请求，旧预览即失效；读取下一页失败时禁止沿用旧行。
    rollbackRows.value = []
    rollbackMessage.value = '回退按条处理，可能部分完成。请核对结果并重新预览，不要直接重试。'
    const result = (await rollbackOcrBatchPage(id, rollbackAfter.value, expectedRows)).data
    if (!current() || !result || result.nextAfterAuditId !== expectedRows.at(-1)?.auditId
      || !Number.isSafeInteger(result.reverted) || result.reverted < 0
      || result.reverted > expectedRows.filter(row => row.eligible).length
      || result.skipped !== expectedRows.length - result.reverted) { return }
    rollbackMessage.value = `已回退 ${result.reverted} 页，跳过 ${result.skipped} 页`
    if (!rollbackOpen.value) { return }
    const rows = validPreviewRows((await previewOcrRollback(id, result.nextAfterAuditId)).data, result.nextAfterAuditId)
    if (!current() || !rollbackOpen.value) { return }
    rollbackAfter.value = result.nextAfterAuditId
    rollbackRows.value = rows
    await reload()
  })
}
async function skipRollbackPage() {
  if (!canRollback.value || !rollbackOpen.value || !rollbackRows.value.length) { return }
  await attempt(async (current) => {
    const cursor = rollbackRows.value.at(-1)!.auditId
    const rows = validPreviewRows((await previewOcrRollback(rollbackId.value, cursor)).data, cursor)
    if (!current() || !rollbackOpen.value) { return }
    rollbackAfter.value = cursor
    rollbackRows.value = rows
  })
}
</script>

<template>
  <MrrPageShell v-loading="busy" compact class="ocr-batches" width="fluid">
    <MrrPageHeader
      title="历史影像识别"
      description="仅识别有效、已核验病案关联且未分类的影像。主要运行时段为北京时间 22:00–06:00。"
    >
      <template #actions>
        <el-button :disabled="paging" @click="loadPage()">
          <FaIcon name="i-lucide:refresh-cw" />
          刷新首批
        </el-button>
      </template>
    </MrrPageHeader>

    <MrrSectionCard
      v-if="available && !denied"
      title="批次范围"
      body-padding="normal"
    >
      <el-form class="ocr-batches__form mrr-edit-form mrr-edit-form--bounded" label-position="top" @submit.prevent="inspect">
        <el-form-item label="起点影像 ID">
          <el-input-number v-model="form.afterId" :min="0" :max="2147483647" aria-describedby="ocr-start-hint" />
          <span id="ocr-start-hint" class="mrr-edit-form__hint">不包含起点 ID</span>
        </el-form-item>
        <el-form-item label="终点影像 ID">
          <el-input-number v-model="form.upperId" :min="0" :max="2147483647" aria-describedby="ocr-end-hint" />
          <span id="ocr-end-hint" class="mrr-edit-form__hint">0 为当前最大值</span>
        </el-form-item>
        <el-form-item label="本批次页数上限">
          <el-input-number v-model="form.maxPages" :min="1" :max="10000" aria-describedby="ocr-pages-hint" />
          <span id="ocr-pages-hint" class="mrr-edit-form__hint">每批最多 10,000 页</span>
        </el-form-item>
        <el-button type="primary" native-type="submit" :disabled="!!rangeError || busy">
          <FaIcon name="i-lucide:scan-search" />预览范围
        </el-button>
      </el-form>
      <p v-if="rangeError" class="range-error" role="alert">
        {{ rangeError }}
      </p>

      <div v-if="auth('classification:auto-apply') && auth('classification:review')" class="ocr-batches__auto-apply">
        <el-checkbox v-model="form.autoApply" :disabled="!autoAvailable && !form.autoApply">
          授权本批次仅对已验收类别自动归类，其余页面进入人工审核
        </el-checkbox>
        <span v-if="!autoAvailable" class="ocr-batches__hint">{{ preview ? '未取得完整的独立验收依据，自动归类不可用。' : '请先预览范围，确认模型、规则和类别的验收状态。' }}</span>
      </div>

      <div v-if="validPreview && preview" class="batch-preview">
        <div class="batch-preview__summary" role="status">
          <strong>扫描上界 {{ preview.upperId }}</strong>
          <span>本批最多处理 {{ preview.eligibleInLimit }} 页</span>
          <MrrStatusTag :label="reasonLabels.get(preview.readiness) ?? preview.readiness" :title="preview.readiness" :tone="preview.readiness === 'READY' ? 'success' : 'neutral'" />
        </div>
        <p v-if="preview.truncated">
          范围内还有更多候选，请在后续批次继续处理。
        </p>
        <p v-if="preview.readiness !== 'READY'">
          创建后将等待运行时段、系统资源和影像响应时间满足要求。
        </p>
        <p v-if="form.autoApply">
          将自动归类的类型编号：{{ preview.autoTypes.join('、') }}。授权人由当前登录账号记录，已分类页面不会被自动覆盖。
        </p>
        <div class="batch-preview__actions">
          <el-button type="primary" :disabled="!preview.eligibleInLimit" @click="create">
            创建此范围的识别批次
          </el-button>
        </div>
      </div>
    </MrrSectionCard>

    <MrrDataTablePanel ref="batchPanel" title="识别批次" :loading="paging && !!batches.length" :result-key="batchCursors.length">
      <template #actions>
        <BatchPaging
          v-if="batches.length"
          label="批次"
          :page="batchCursors.length + 1"
          :count="batches.length"
          :size="batchSize"
          :end="batchEnd"
          :busy="busy || paging"
          @previous="previousPage"
          @next="nextPage"
        />
      </template>
      <template v-if="loadError && batches.length" #toolbar>
        <el-alert :title="`${loadError}，当前显示上次读取结果`" type="error" :closable="false" />
      </template>

      <AppLoading v-if="loading && !batches.length" type="table" :rows="5" />
      <AppError v-else-if="loadError && !batches.length" :message="loadError" @retry="reload" />
      <AppEmpty v-else-if="!batches.length" size="compact" description="暂无批次记录，可在上方创建" />
      <el-table v-else :data="batches" stripe row-key="id">
        <el-table-column v-bind="tableSequenceColumn(batchCursors.length * batchSize, batches.length)" />
        <el-table-column prop="id" label="批次" min-width="200" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="ocr-batches__mono">{{ row.id }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="status" label="状态" width="124" class-name="mrr-table-status-column">
          <template #default="{ row }">
            <MrrStatusTag :label="statusMeta(row.status).label" :tone="statusMeta(row.status).tone" :title="row.status" />
          </template>
        </el-table-column>
        <el-table-column label="进度" min-width="170">
          <template #default="{ row }">
            <span class="ocr-batches__num">{{ row.processedCount }} / {{ row.dispatchedCount }}</span>
            <span class="ocr-batches__unit">已登记页</span>
          </template>
        </el-table-column>
        <!-- 计数列右对齐：数字按个位对齐，扫读一列时不必逐个比较位数。 -->
        <el-table-column prop="successCount" label="已识别" width="88" align="right" />
        <el-table-column prop="failedCount" label="失败" width="80" align="right">
          <template #default="{ row }">
            <span :class="{ 'ocr-batches__failed': row.failedCount > 0 }">{{ row.failedCount }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="autoAppliedCount" label="自动归类" width="96" align="right" />
        <el-table-column prop="reviewRequiredCount" label="待审核建议" width="112" align="right" />
        <el-table-column prop="cursorId" label="续跑起点" width="120" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="ocr-batches__mono">{{ row.cursorId }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="reasonCode" label="等待原因" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">
            <span v-if="row.reasonCode" :title="row.reasonCode">{{ reasonLabels.get(row.reasonCode) ?? row.reasonCode }}</span>
            <span v-else class="ocr-batches__unit">—</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" :width="actionColumnWidth" fixed="right" align="center">
          <template #default="{ row }">
            <MrrTableActions :class="{ 'ocr-batches__current-actions': row.id === childBatch }" :actions="batchActions(row as OcrBatch)" :max-inline="maxInlineActions" @select="selectBatchAction($event, row as OcrBatch)" />
          </template>
        </el-table-column>
      </el-table>
    </MrrDataTablePanel>

    <MrrSectionCard
      v-if="childBatch && auth('classification:read')"
      ref="jobPanel"
      class="ocr-batches__jobs mrr-focus-surface"
      role="region"
      aria-label="批次任务与人工审核"
      tabindex="-1"
      title="批次任务与人工审核"
      body-padding="compact"
    >
      <template #actions>
        <el-button :disabled="busy || paging" @click="returnToBatches">
          返回批次列表
        </el-button>
      </template>
      <p class="ocr-batches__source">
        批次 <span class="ocr-batches__mono">{{ childBatch }}</span>
      </p>
      <AppEmpty v-if="!childJobs.length" size="compact" description="此批次暂无病案任务" />
      <div v-else class="ocr-batches__job-toolbar">
        <el-select v-model="selectedJob" class="ocr-batches__job-select" aria-label="病案任务" placeholder="选择病案任务">
          <el-option v-for="id in childJobs" :key="id" :value="id" :label="id" />
        </el-select>
        <BatchPaging
          label="病案任务"
          :page="jobCursors.length + 1"
          :count="childJobs.length"
          :size="jobSize"
          :end="jobEnd"
          :busy="busy || paging"
          @previous="children(childBatch, 'previous')"
          @next="children(childBatch, 'next')"
        />
      </div>
      <ClassificationReview v-if="selectedJob" :job-id="selectedJob" />
    </MrrSectionCard>

    <MrrDialog v-model="rollbackOpen" align-center title="自动归类回退预览" :destroy-on-close="false" width="min(900px, 95vw)">
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        title="先关闭自动归类总开关并暂停或取消批次。回退只处理本页预览项；范围或状态已变化时请重新预览，执行中已被人工修改的影像会跳过。"
      />
      <p v-if="rollbackMessage" class="ocr-batches__rollback-result" aria-live="polite">
        {{ rollbackMessage }}
      </p>
      <el-table class="ocr-batches__rollback-table" :data="rollbackRows">
        <el-table-column v-bind="tableSequenceColumn(0, rollbackRows.length)" />
        <el-table-column prop="scanId" label="影像 ID" /><el-table-column prop="newType" label="自动类型" /><el-table-column label="可回退">
          <template #default="{ row }">
            {{ row.eligible ? '可以恢复为未分类' : '已有后续变化，跳过' }}
          </template>
        </el-table-column>
      </el-table>
      <!-- 操作按钮放进对话框底栏：原来紧跟在表格下方，长表格时要滚到底才看得到。 -->
      <template #footer>
        <el-button :disabled="busy || !rollbackRows.length" @click="skipRollbackPage">
          跳过本页
        </el-button>
        <el-button type="danger" :disabled="busy || !rollbackRows.some(row => row.eligible)" @click="rollbackPage">
          回退本页可撤销项（最多 50 页）
        </el-button>
      </template>
    </MrrDialog>
  </MrrPageShell>
</template>

<style scoped>
.ocr-batches {
  min-width: 0;
}

.ocr-batches__form.mrr-edit-form {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 260px)) max-content;
  gap: var(--mrr-space-4);
  align-items: start;
}

.ocr-batches__form > .el-button {
  margin-top: calc(var(--mrr-font-size-sm) * var(--mrr-line-height-label) + var(--mrr-space-2));
}

@media (max-width: 960px) {
  .ocr-batches__form.mrr-edit-form {
    grid-template-columns: minmax(0, 1fr);
  }

  .ocr-batches__form > .el-button {
    margin-top: 0;
  }
}

.range-error {
  margin: var(--mrr-space-2) 0 0;
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-tone-danger);
}

.ocr-batches__auto-apply {
  display: grid;
  gap: var(--mrr-space-2);
  padding-top: var(--mrr-space-3);
  margin-top: var(--mrr-space-4);
  border-top: 1px solid var(--mrr-border);
}

.ocr-batches__auto-apply :deep(.el-checkbox) {
  height: auto;
  white-space: normal;
}

.ocr-batches__auto-apply :deep(.el-checkbox__label) {
  line-height: 1.6;
}

.ocr-batches__hint {
  font-size: var(--mrr-font-size-xs);
  line-height: 1.6;
  color: var(--mrr-muted-foreground);
}

.batch-preview {
  display: grid;
  gap: var(--mrr-space-2);
  padding: var(--mrr-space-3) var(--mrr-space-4);
  margin-top: var(--mrr-space-4);
  background: var(--mrr-muted);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-lg);
}

.batch-preview__summary {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3);
  align-items: center;
  font-variant-numeric: tabular-nums;
}

.batch-preview p {
  margin: 0;
  font-size: var(--mrr-font-size-sm);
  line-height: 1.6;
}

/* 创建按钮靠右、与说明文字之间留一条分隔线：说明是「读」，按钮是「做」。 */
.batch-preview__actions {
  display: flex;
  justify-content: flex-end;
  padding-top: var(--mrr-space-3);
  margin-top: var(--mrr-space-1);
  border-top: 1px solid var(--mrr-border);
}

.ocr-batches__mono {
  font-family: var(--mrr-font-mono);
  font-size: var(--mrr-font-size-xs);
}

.ocr-batches__num {
  font-variant-numeric: tabular-nums;
}

.ocr-batches__unit {
  margin-left: var(--mrr-space-1);
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.ocr-batches__failed {
  font-weight: 600;
  color: var(--mrr-tone-danger);
}

.ocr-batches__jobs {
  scroll-margin-top: var(--mrr-space-4);
}

.ocr-batches__source {
  margin: 0 0 var(--mrr-space-2);
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-muted-foreground);
  overflow-wrap: anywhere;
}

.ocr-batches__job-toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  margin-bottom: var(--mrr-space-3);
}

.ocr-batches__job-select {
  flex: 0 1 320px;
  min-width: 200px;
}

.ocr-batches__rollback-result {
  margin: var(--mrr-space-3) 0 0;
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-foreground);
}

.ocr-batches__rollback-table {
  margin-top: var(--mrr-space-3);
}
</style>
