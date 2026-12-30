<script setup lang="ts">
import type { CensusReviewTarget } from '@/api/modules/census'
import type { RepairAction, RepairEvent, RepairOrder } from '@/api/modules/repair-orders'
import { actOnRepairOrder, getRepairEvents, getRepairOrder, listRepairOrders, proposeRepairOrder } from '@/api/modules/repair-orders'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import MrrIllustration from '@/components/MrrIllustration/index.vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import { actionDialog, ActionDialogCancelled } from '@/ui/components/ActionDialog'
import { formatDateTime } from '@/utils/display-format'
import { isPositiveBigintId } from '@/utils/positive-bigint-id'
import { hasPermission } from '@/utils/session'
import { tableSequenceColumn } from '@/utils/table-sequence'
import CensusReviewDialog from './components/CensusReviewDialog.vue'
import { captureDenialHandler } from './session-denial'

const props = defineProps<{ archiveId?: number, issueId?: number, deterministic?: boolean }>()
const session = useUserStore()
const active = ref(true)
const authorized = computed(() => active.value && session.isSessionVerified && hasPermission('system:manage') && hasPermission('record:manage'))
const orders = ref<RepairOrder[]>([])
const events = ref<RepairEvent[]>([])
const selected = ref<RepairOrder | null>(null)
const originOpen = ref(false)
const originTarget = computed<CensusReviewTarget | undefined>(() => {
  const row = selected.value
  if (!row || row.entityType !== 'mr_scan' || row.issueId !== null
    || !isPositiveBigintId(row.censusJobId) || !isPositiveBigintId(row.censusReviewEventId)
    || typeof row.scanId !== 'number' || !Number.isInteger(row.scanId) || row.scanId <= 0 || row.scanId > 2147483647
    || row.entityId !== String(row.scanId)) { return undefined }
  return { kind: 'SCAN', job: row.censusJobId, entity: String(row.scanId) }
})
function hasCensusReference(row: RepairOrder) {
  return row.censusJobId != null || row.censusReviewEventId != null
}
const blocks = ref<Record<string, string>>({})
function transitionHint(row: RepairOrder) {
  switch (blocks.value[row.id]) {
    case 'CENSUS_DISABLED': return '普查修复已关闭'
    case 'APPROVAL_EXPIRED': return '审批已过期'
    default: return ''
  }
}
const hints = ref<Record<string, string>>({})
function compensationHint(row: RepairOrder) {
  if (!isLegacyRepair(row) || hasCensusReference(row)) { return '' }
  switch (hints.value[String(row.id)]) {
    case 'RELINK': return '当前无法恢复空关联，数据库会自动重新关联。'
    case 'SHELF': return '当前无法恢复空关联，记录已有上架号。'
    case 'CONDITIONAL': return '当前具备恢复空关联的条件，补偿时仍需重新核对版本和关联。'
    default: return '暂时无法确认能否恢复空关联，请先核实恢复方案。'
  }
}

const actor = ref(0)
const enabled = ref(false)
const busy = ref(false)
const failed = ref(false)
const more = ref(false)
function openOrigin() {
  if (!busy.value && originTarget.value) { originOpen.value = true }
}
function denyAccess() {
  clear()
  failed.value = true
}
const labels: Record<string, string> = {
  PROPOSED: '待审批',
  APPROVED: '已审批',
  APPLIED: '已执行',
  VERIFIED: '已复验',
  CANCELLED: '已取消',
  COMPENSATED: '已补偿',
  SUPERSEDED: '异常重开（旧工单）',
}
function repairStatusTone(status: string): 'success' | 'info' | 'warning' | 'neutral' {
  // Execution is not verification; only a verified order gets success.
  if (status === 'VERIFIED') { return 'success' }
  if (status === 'APPROVED' || status === 'APPLIED') { return 'info' }
  if (status === 'PROPOSED' || status === 'COMPENSATED' || status === 'SUPERSEDED') { return 'warning' }
  return 'neutral'
}

const actionLabels: Record<RepairAction, string> = {
  approve: '审批通过',
  apply: '确认执行',
  verify: '复验',
  cancel: '取消工单',
  compensate: '条件补偿',
}
let generation = 0
let auditGeneration = 0
const auditBusy = ref(false)
// Only transaction events that actually observe a relationship carry evidence.
const relationEvents = computed(() => events.value.filter(event => ['APPLIED', 'VERIFIED', 'COMPENSATED'].includes(event.action)))
const latestRelationEvent = computed(() => relationEvents.value.at(-1))
function archiveLabel(id: number | null | undefined) {
  return id === null ? '未关联' : id === undefined ? '未取得' : `主档 #${id}`
}
function evidenceLabel(event: RepairEvent) {
  if (event.action === 'APPLIED') { return '执行时关联变化' }
  if (event.action === 'COMPENSATED') { return '补偿时关联变化' }
  if (event.action === 'VERIFIED') { return '复验时关联观察' }
  return '流程状态变更'
}

const auditFailed = ref(false)
const auditMore = ref(false)
let auditAppend = false
interface WriteReceipt {
  order: RepairOrder
  requestId?: string
  actorId: number
}
const receipt = ref<WriteReceipt>()
const auditMismatch = computed(() => !auditBusy.value && !auditFailed.value && !auditMore.value
  && events.value.length > 0 && events.value.at(-1)?.action !== selected.value?.status)

// 一张工单只有一条审批链。重开产生新单，原单止于 SUPERSEDED。
function consistentHistory(row: RepairOrder, history: RepairEvent[]) {
  let previous = ''
  let approved = false
  for (const event of history) {
    const approver = event.actorId === row.approvedBy
    switch (event.action) {
      case 'PROPOSED':
        if (previous || event.actorId !== row.proposedBy) { return false }
        break
      case 'APPROVED':
        if (previous !== 'PROPOSED' || !approver || event.actorId === row.proposedBy) { return false }
        approved = true
        break
      case 'APPLIED':
        if (previous !== 'APPROVED' || !approver) { return false }
        break
      case 'VERIFIED':
        if (previous !== 'APPLIED' || (row.entityType === 'mr_patient' && approver)) { return false }
        break
      case 'COMPENSATED':
        if (!['APPLIED', 'VERIFIED'].includes(previous) || !approver) { return false }
        break
      case 'CANCELLED':
        if (!['PROPOSED', 'APPROVED'].includes(previous) || (!approver && event.actorId !== row.proposedBy)) { return false }
        break
      case 'SUPERSEDED':
        if (previous !== 'VERIFIED') { return false }
        break
      default: return false
    }
    previous = event.action
  }
  return history.length > 0 && previous === row.status && approved === (row.approvedBy != null)
}

const evidenceConflict = computed(() => {
  const row = selected.value
  if (!row || auditBusy.value || auditFailed.value || auditMore.value) { return false }
  const write = receipt.value
  return !consistentHistory(row, events.value) || (!!write && !events.value.some(event =>
    event.action === write.order.status && event.actorId === write.actorId))
})
const auditBlocked = computed(() => auditBusy.value || auditFailed.value || auditMore.value || evidenceConflict.value)

function validOrder(row: RepairOrder | undefined): row is RepairOrder {
  if (!row || !Number.isSafeInteger(row.id) || row.id <= 0 || !Number.isSafeInteger(row.targetArchiveId) || row.targetArchiveId <= 0
    || (props.archiveId !== undefined && row.targetArchiveId !== props.archiveId)
    || typeof row.status !== 'string' || !Object.hasOwn(labels, row.status)
    || !Number.isSafeInteger(row.proposedBy) || row.proposedBy <= 0) { return false }
  if (row.approvedBy == null) { return row.status === 'PROPOSED' || row.status === 'CANCELLED' }
  return row.status !== 'PROPOSED' && Number.isSafeInteger(row.approvedBy) && row.approvedBy > 0 && row.approvedBy !== row.proposedBy
}

function sameOrder(left: RepairOrder, right: RepairOrder) {
  return left.id === right.id && left.targetArchiveId === right.targetArchiveId && left.issueId === right.issueId
    && left.scanId === right.scanId && left.entityType === right.entityType && left.entityId === right.entityId
    && left.proposedBy === right.proposedBy && left.censusJobId === right.censusJobId
    && left.censusReviewEventId === right.censusReviewEventId && left.reopenedFrom === right.reopenedFrom
}

function validEvent(event: RepairEvent, row: RepairOrder) {
  if (event.orderId !== row.id || !Number.isSafeInteger(event.actorId) || event.actorId <= 0
    || typeof event.action !== 'string' || !Object.hasOwn(labels, event.action)
    || typeof event.createdAt !== 'string' || !Number.isFinite(Date.parse(event.createdAt))) {
    return false
  }
  const before = ['VERIFIED', 'COMPENSATED'].includes(event.action) ? row.targetArchiveId : null
  const after = ['APPLIED', 'VERIFIED'].includes(event.action) ? row.targetArchiveId : null
  return event.beforeArchiveId === before && event.afterArchiveId === after
}

function clearAudit() {
  receipt.value = undefined
  originOpen.value = false
  auditGeneration++
  selected.value = null
  events.value = []
  auditBusy.value = false
  auditFailed.value = false
  auditMore.value = false
  auditAppend = false
}
const recurrence = computed(() => orders.value.find(row => isLegacyRepair(row) && row.status === 'VERIFIED' && row.issueId != null && row.issueId !== props.issueId))
const canPropose = computed(() => authorized.value && enabled.value && props.deterministic && props.issueId
  && !(recurrence.value && selected.value?.id === recurrence.value.id && auditBlocked.value) && !orders.value.some(row =>
  !['CANCELLED', 'COMPENSATED', 'SUPERSEDED'].includes(row.status) && row.id !== recurrence.value?.id))

function isLegacyRepair(row: RepairOrder) {
  return row.entityType === 'mr_archive_box_record' || row.entityType === 'mr_scan' || (row.entityType == null && row.scanId != null)
}
function entityLabel(row: RepairOrder) {
  const kind = row.entityType === 'mr_patient' ? '患者住院记录' : row.entityType === 'mr_archive_box_record' ? '装箱' : isLegacyRepair(row) ? '影像' : '未知记录类型'
  return `${kind} #${row.entityId ?? row.scanId ?? '—'}`
}
function originLabel(row: RepairOrder) {
  if (row.entityType === 'mr_patient') { return '患者材料复核' }
  if (!isLegacyRepair(row)) { return '未知来源' }
  if (!hasCensusReference(row)) { return '质量检查' }
  return isPositiveBigintId(row.censusJobId) ? `普查 #${row.censusJobId}` : '普查来源待核实'
}
function orderStatusLabel(row: RepairOrder) {
  return row.entityType === 'mr_patient' && row.status === 'APPROVED' ? '技术复核通过' : labels[row.status] || row.status
}

function actions(row: RepairOrder): RepairAction[] {
  if (!authorized.value || !enabled.value || !actor.value || !isLegacyRepair(row)) {
    return []
  }
  if (selected.value?.id === row.id && auditBlocked.value) {
    // 旧版工单可能缺少早期事件。仅允许责任人关闭未执行的旧单。
    const legacyGap = evidenceConflict.value && (events.value.length === 0
      || (events.value.length === 1 && events.value[0].action === 'PROPOSED' && events.value[0].actorId === row.proposedBy))
    return legacyGap && ['PROPOSED', 'APPROVED'].includes(row.status)
      && (row.proposedBy === actor.value || row.approvedBy === actor.value)
      ? ['cancel']
      : []
  }
  if (blocks.value[row.id] && ['PROPOSED', 'APPROVED'].includes(row.status)) {
    return row.proposedBy === actor.value || row.approvedBy === actor.value ? ['cancel'] : []
  }
  if (row.status === 'PROPOSED') {
    return row.proposedBy === actor.value ? ['cancel'] : ['approve']
  }
  if (row.status === 'APPROVED') {
    if (row.approvedBy === actor.value) {
      return ['apply', 'cancel']
    }
    return row.proposedBy === actor.value ? ['cancel'] : []
  }
  if (row.status === 'APPLIED') {
    return row.approvedBy === actor.value ? ['verify', 'compensate'] : ['verify']
  }
  return row.status === 'VERIFIED' && row.approvedBy === actor.value ? ['compensate'] : []
}

function clear() {
  generation++
  orders.value = []
  hints.value = {}
  blocks.value = {}
  clearAudit()
  actor.value = 0
  enabled.value = false
  busy.value = false
  failed.value = false
  more.value = false
}

async function load(append = false, focus?: number, write?: WriteReceipt) {
  if (!authorized.value || busy.value) {
    return
  }
  const handleDenial = captureDenialHandler(denyAccess)
  const current = ++generation
  busy.value = true
  failed.value = false
  const before = append ? orders.value.at(-1)?.id : undefined
  if (!append) {
    orders.value = []
    more.value = false
    enabled.value = false
    clearAudit()
    receipt.value = write
  }
  try {
    const { data } = await listRepairOrders({ archiveId: props.archiveId, issueId: props.issueId, before })
    if (current !== generation) {
      return
    }
    if (!data || !Array.isArray(data.orders) || data.orders.length > 50
      || !Number.isSafeInteger(data.actorId) || data.actorId <= 0 || typeof data.enabled !== 'boolean') {
      throw new Error('Invalid repair response')
    }
    if ((append && actor.value !== data.actorId) || (write && write.actorId !== data.actorId)) {
      clear()
      failed.value = true
      return
    }
    let cursor = before
    for (const row of data.orders) {
      if (!validOrder(row) || (cursor !== undefined && row.id >= cursor)) {
        throw new Error('Invalid repair cursor')
      }
      cursor = row.id
    }
    blocks.value = { ...(append ? blocks.value : {}), ...data.transitionBlocks }
    hints.value = { ...(append ? hints.value : {}), ...data.compensationHints }
    actor.value = data.actorId
    enabled.value = data.enabled
    orders.value = [...orders.value, ...data.orders]
    more.value = data.orders.length === 50
    if (focus !== undefined) {
      // The updated order may be outside the first page. Keep its detail separate from the cursor.
      const row = orders.value.find(item => item.id === focus) ?? (await getRepairOrder(focus)).data
      if (current !== generation) { return }
      if (!validOrder(row) || row.id !== focus || (write && !sameOrder(write.order, row))) {
        throw new Error('Invalid repair detail')
      }
      void readEvents(row)
    }
  }
  catch (error) {
    if (!handleDenial(error) && current === generation) {
      failed.value = true
      enabled.value = false
    }
  }
  finally {
    if (current === generation) {
      busy.value = false
    }
  }
}

async function readEvents(row: RepairOrder, append = false) {
  if (!authorized.value) { return }
  if (append && (auditBusy.value || selected.value?.id !== row.id || !auditMore.value)) { return }
  if (receipt.value?.order.id !== row.id) { receipt.value = undefined }
  const handleDenial = captureDenialHandler(denyAccess)
  const current = ++auditGeneration
  const after = append ? events.value.at(-1)?.id ?? 0 : 0
  if (!append) {
    originOpen.value = false
    events.value = []
    auditMore.value = false
  }
  selected.value = row
  auditBusy.value = true
  auditFailed.value = false
  auditAppend = append
  try {
    const { data } = await getRepairEvents(row.id, after)
    if (current !== auditGeneration || selected.value?.id !== row.id) { return }
    if (!Array.isArray(data) || data.length > 100) { throw new Error('Invalid audit page') }
    let cursor = after
    for (const event of data) {
      if (!Number.isSafeInteger(event.id) || event.id <= cursor || !validEvent(event, row)) { throw new Error('Invalid audit cursor') }
      cursor = event.id
    }
    events.value = [...events.value, ...data]
    auditMore.value = data.length === 100
  }
  catch (error) {
    if (!handleDenial(error) && current === auditGeneration) { auditFailed.value = true }
  }
  finally {
    if (current === auditGeneration) { auditBusy.value = false }
  }
}

async function select(row: RepairOrder) {
  if (busy.value || (selected.value?.id === row.id && !auditFailed.value)) { return }
  await readEvents(row)
}
function retryAudit() {
  if (selected.value && !busy.value && !auditBusy.value) { void readEvents(selected.value, auditAppend) }
}
function moreAudit() {
  if (selected.value && !busy.value) { void readEvents(selected.value, true) }
}

const expectedStatus = {
  propose: 'PROPOSED',
  approve: 'APPROVED',
  apply: 'APPLIED',
  verify: 'VERIFIED',
  cancel: 'CANCELLED',
  compensate: 'COMPENSATED',
} as const

async function change(action: RepairAction | 'propose', row?: RepairOrder) {
  const allowed = () => {
    if (!authorized.value || !enabled.value) { return false }
    if (action === 'propose') { return canPropose.value }
    const listed = orders.value.find(item => item.id === row?.id)
    return listed && listed.status === row?.status && actions(listed).includes(action)
  }
  if (busy.value || !allowed()) {
    return
  }
  const handleDenial = captureDenialHandler(denyAccess)
  const current = ++generation
  const issue = props.issueId
  busy.value = true
  failed.value = false
  try {
    const label = action === 'propose' ? (recurrence.value ? '重新提交修复工单' : '提交修复工单') : actionLabels[action]
    const hint = row && ['approve', 'apply', 'compensate'].includes(action) ? compensationHint(row) : ''
    const message = action === 'propose'
      ? (recurrence.value ? `为异常 #${issue} 重新提交工单，必须是复验后新成功检查发现的同一记录缺失关联；保留旧工单与审计，新工单独立审批，不修改病案。` : `为异常 #${issue} 提交唯一关联候选，提交本身不会修改病案。`)
      : `工单 #${row?.id}：${row ? entityLabel(row) : '—'}，目标主档 #${row?.targetArchiveId}。后端将重新检查身份、状态和关联事实。${hint}`
    try {
      await actionDialog.confirm(message, label, { type: action === 'apply' || action === 'compensate' ? 'warning' : 'info', confirmButtonText: label, cancelButtonText: '返回' })
    }
    catch (error) {
      if (error instanceof ActionDialogCancelled) { return }
      throw error
    }
    if (current !== generation || !allowed()) { return }
    clearAudit()
    const result = action === 'propose' ? await proposeRepairOrder(issue!) : await actOnRepairOrder(row!.id, action)
    if (current !== generation) {
      return
    }
    const updated = result.data
    if (!validOrder(updated) || updated.status !== expectedStatus[action]
      || (action === 'propose'
        ? updated.issueId !== issue || updated.proposedBy !== actor.value || updated.approvedBy != null
        : !row || !sameOrder(updated, row) || updated.approvedBy !== (action === 'approve' ? actor.value : row.approvedBy))) {
      throw new Error('Unexpected repair transition')
    }
    busy.value = false
    const trace = result.meta?.requestId
    await load(false, updated.id, {
      order: updated,
      actorId: actor.value,
      requestId: typeof trace === 'string' && /^[0-9a-f]{16}$/.test(trace) ? trace : undefined,
    })
  }
  catch (error) {
    if (!handleDenial(error) && current === generation) {
      failed.value = true
      enabled.value = false
    }
  }
  finally {
    if (current === generation) {
      busy.value = false
    }
  }
}

watch([authorized, () => session.token, () => session.sessionEpoch, () => props.archiveId, () => props.issueId], () => {
  clear()
  if (authorized.value) { void load() }
}, { immediate: true, flush: 'sync' })
onActivated(() => { active.value = true })
onDeactivated(() => { active.value = false })
onBeforeUnmount(clear)
</script>

<template>
  <MrrSectionCard v-if="authorized" title="关联修复工单" description="审批、执行与审计分离；仅处理唯一确定的关联。">
    <template #actions>
      <el-button :loading="busy" @click="load()">
        刷新工单
      </el-button>
      <el-button v-if="canPropose" type="primary" :disabled="busy" @click="change('propose')">
        {{ recurrence ? '重新提交工单' : '提交工单' }}
      </el-button>
    </template>
    <p v-if="failed && receipt && !selected" role="alert" class="repair-audit-note">
      工单 #{{ receipt.order.id }} 已收到写入回执，刷新未完成，请先核对结果，勿重复提交。请求号 {{ receipt.requestId || '未取得' }}
    </p>
    <AppError v-if="failed" message="工单读取或操作失败，请刷新核对实际状态" @retry="load()" />
    <el-alert v-if="!enabled" title="修复写入不可用，现有工单仅供查看" type="info" :closable="false" />
    <el-table v-if="orders.length" :data="orders" row-key="id" highlight-current-row @row-click="select">
      <el-table-column v-bind="tableSequenceColumn()" />
      <el-table-column prop="id" label="工单" width="90" />
      <el-table-column label="证据来源" min-width="120">
        <template #default="{ row }">
          {{ originLabel(row as RepairOrder) }}
        </template>
      </el-table-column>
      <el-table-column label="关联记录" min-width="140">
        <template #default="{ row }">
          {{ entityLabel(row as RepairOrder) }}
        </template>
      </el-table-column>
      <el-table-column label="前序工单" width="105">
        <template #default="{ row }">
          {{ row.reopenedFrom ? `#${row.reopenedFrom}` : '—' }}
        </template>
      </el-table-column>
      <el-table-column prop="targetArchiveId" label="目标主档" min-width="120" />
      <el-table-column label="补偿预检" min-width="210">
        <template #default="{ row }">
          {{ ['PROPOSED', 'APPROVED', 'APPLIED', 'VERIFIED'].includes(row.status) ? compensationHint(row as RepairOrder) || '—' : '—' }}
        </template>
      </el-table-column>
      <el-table-column label="状态" min-width="125" class-name="mrr-table-status-column">
        <template #default="{ row }">
          <MrrStatusTag :tone="repairStatusTone(row.status)" :label="orderStatusLabel(row as RepairOrder)" />
          <div v-if="transitionHint(row as RepairOrder)" class="repair-audit-note">
            {{ transitionHint(row as RepairOrder) }}
          </div>
        </template>
      </el-table-column>
      <el-table-column label="操作" min-width="220">
        <template #default="{ row }">
          <el-button text type="primary" :disabled="busy" @click.stop="select(row as RepairOrder)">
            审计
          </el-button>
          <el-button v-for="action in actions(row as RepairOrder)" :key="action" text :type="action === 'apply' || action === 'compensate' ? 'warning' : 'primary'" :disabled="busy" @click.stop="change(action, row as RepairOrder)">
            {{ actionLabels[action] }}
          </el-button>
        </template>
      </el-table-column>
    </el-table>
    <AppEmpty v-else-if="!busy && !failed" size="compact" description="暂无修复工单">
      <template #illustration>
        <MrrIllustration variant="repair" compact />
      </template>
    </AppEmpty>
    <el-button v-if="more" :disabled="busy" @click="load(true)">
      加载更多工单
    </el-button>
    <section v-if="selected" class="repair-audit" aria-label="工单事务审计" :aria-busy="auditBusy">
      <div class="repair-audit-heading">
        <h3>工单 #{{ selected.id }} · 事务审计</h3>
        <MrrStatusTag :tone="repairStatusTone(selected.status)" :label="orderStatusLabel(selected)" />
      </div>
      <p v-if="receipt" class="repair-audit-note">
        本次写入回执 · {{ orderStatusLabel(receipt.order) }} · 请求号 {{ receipt.requestId || '未取得' }}
      </p>
      <p class="repair-audit-note">
        工单事件未单独保存请求号和人工操作原因。按事件编号核对访问日志，日志缺失或到期时可能无法追溯请求。
      </p>
      <p v-if="auditMismatch" role="alert">
        工单状态与最后事件不一致，请刷新并核实操作结果。
      </p>
      <p v-else-if="evidenceConflict" role="alert">
        审计证据不完整或冲突，请刷新核对事件顺序、责任人及写入回执。缺少历史记录的未执行工单仅限责任人取消。
      </p>
      <p v-if="selected.status === 'APPLIED'" role="status">
        待复验。关联已写入，请{{ selected.entityType === 'mr_patient' ? '通过患者专用流程' : '使用复验操作' }}核对当前记录与审批依据。
      </p>
      <p>{{ entityLabel(selected) }} · 目标主档 #{{ selected.targetArchiveId }}</p>
      <section v-if="hasCensusReference(selected)" class="repair-evidence" aria-label="普查工单来源">
        <div class="repair-audit-heading">
          <strong>历史普查来源</strong>
          <el-button v-if="originTarget" link type="primary" :disabled="busy" @click="openOrigin">
            查看历史观测
          </el-button>
        </div>
        <div v-if="originTarget" class="repair-evidence-grid">
          <div><span>普查任务</span><strong>#{{ originTarget.job }}</strong></div>
          <div><span>影像记录</span><strong>#{{ originTarget.entity }}</strong></div>
          <div><span>绑定复核事件</span><strong>#{{ selected.censusReviewEventId }}</strong></div>
        </div>
        <p v-else class="repair-audit-note">
          来源引用不完整或不一致，无法安全定位历史观测。
        </p>
        <p class="repair-audit-note">
          工单绑定的是申请时的历史复核事件；最新复核及当前复验是独立观察，不代表原审批仍然有效。
        </p>
      </section>
      <p v-if="!isLegacyRepair(selected)" class="repair-audit-note">
        此类型须使用专用流程；当前仅展示工单与审计，技术复核不等于正式关联授权。
      </p>
      <p v-if="selected.reopenedFrom">
        前序工单 #{{ selected.reopenedFrom }} · 新工单独立审批
      </p>
      <p>提交人 #{{ selected.proposedBy }} · 审批人 {{ selected.approvedBy ? `#${selected.approvedBy}` : '未审批' }}</p>
      <section v-if="latestRelationEvent && !auditBlocked" class="repair-evidence" aria-label="最近已加载关联证据">
        <div class="repair-audit-heading">
          <strong>{{ evidenceLabel(latestRelationEvent) }}</strong>
          <span class="repair-audit-note">{{ formatDateTime(latestRelationEvent.createdAt) }}</span>
        </div>
        <div class="repair-evidence-grid">
          <div><span>事务前 / 观察前</span><strong>{{ archiveLabel(latestRelationEvent.beforeArchiveId) }}</strong></div>
          <div><span>事务后 / 观察后</span><strong>{{ archiveLabel(latestRelationEvent.afterArchiveId) }}</strong></div>
          <div><span>工单目标</span><strong>{{ archiveLabel(selected.targetArchiveId) }}</strong></div>
        </div>
        <p class="repair-audit-note">
          仅最近已加载的关联证据，不代表当前数据库状态{{ auditMore || auditFailed || auditBusy ? '；审计尚未完整读取' : '' }}。
        </p>
      </section>
      <p v-else-if="events.length" class="repair-audit-note">
        已加载流程事件未包含关联观察，不能判断记录当前关联。
      </p>
      <el-timeline v-if="events.length">
        <el-timeline-item v-for="event in events" :key="event.id" :timestamp="formatDateTime(event.createdAt)">
          {{ selected.entityType === 'mr_patient' && event.action === 'APPROVED' ? '技术复核通过' : labels[event.action] || event.action }} · 操作者 #{{ event.actorId }} · 事件 #{{ event.id }}
          <div v-if="['APPLIED', 'VERIFIED', 'COMPENSATED'].includes(event.action)" class="repair-audit-note">
            {{ archiveLabel(event.beforeArchiveId) }} → {{ archiveLabel(event.afterArchiveId) }}
          </div>
          <div v-else class="repair-audit-note">
            流程事件，不表示实际关联变化
          </div>
        </el-timeline-item>
      </el-timeline>
      <p v-if="auditBusy" role="status" class="repair-audit-note">
        正在读取审计记录…
      </p>
      <div v-else-if="auditFailed" role="status" class="repair-audit-heading">
        <span>审计记录读取失败{{ events.length ? '，已加载记录保留' : '' }}。</span>
        <el-button size="small" :disabled="busy" @click="retryAudit">
          重试审计
        </el-button>
      </div>
      <AppEmpty v-else-if="!events.length" size="compact" description="暂无审计记录" />
      <div v-if="events.length" class="repair-audit-heading">
        <span class="repair-audit-note">已加载 {{ events.length }} 条审计记录</span>
        <el-button v-if="auditMore && !auditFailed" size="small" :disabled="busy" :loading="auditBusy" @click="moreAudit">
          加载更多审计
        </el-button>
      </div>
    </section>
    <CensusReviewDialog
      v-if="originOpen && originTarget && selected"
      :target="originTarget"
      :bound-event-id="selected.censusReviewEventId ?? undefined"
      :read-only="true"
      @close="originOpen = false"
      @denied="denyAccess"
    />
  </MrrSectionCard>
</template>

<style scoped>
.repair-audit {
  display: grid;
  gap: var(--mrr-space-3);
  padding-top: var(--mrr-space-4);
  border-top: 1px solid var(--mrr-border);
}

.repair-audit-heading {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: space-between;
}

.repair-evidence {
  display: grid;
  gap: var(--mrr-space-3);
  padding: var(--mrr-space-3);
  background: var(--surface-muted);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
}

.repair-evidence-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 120px), 1fr));
  gap: var(--mrr-space-3);
}

.repair-evidence-grid > div {
  display: grid;
  gap: var(--mrr-space-1);
  min-width: 0;
  overflow-wrap: anywhere;
}

.repair-evidence-grid span {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.repair-audit-note {
  font-size: var(--mrr-font-size-xs);
  color: var(--el-text-color-secondary);
}

.repair-audit h3,
.repair-audit p {
  margin: 0;
}
</style>
