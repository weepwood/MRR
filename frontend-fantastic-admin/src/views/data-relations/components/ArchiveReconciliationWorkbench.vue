<script setup lang="ts">
import type { FusionPreview, ReconciliationKind, ReconciliationRow, StatisticsSupport } from '@/api/modules/archive-reconciliation'
import { getFusionPreview, getReconciliationRows, getStatisticsSupport } from '@/api/modules/archive-reconciliation'
import AppEmpty from '@/components/AppEmpty/index.vue'
import MrrCursorPagination from '@/components/MrrCursorPagination/index.vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import { getRequestErrorMessage } from '@/utils/request-error-message'
import { hasPermission } from '@/utils/session'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { censusLabel, censusTone } from './census-labels'

const props = defineProps<{ active: boolean }>()
const allowed = computed(() => hasPermission('system:manage') && hasPermission('record:manage'))
const kind = ref<ReconciliationKind>('MASTER')
const rows = ref<ReconciliationRow[]>([])
const upper = ref<string>()
const page = ref(1)
const cursors = ref<(string | undefined)[]>([undefined])
const busy = ref(false)
const denied = ref(false)
const errorText = ref('')
const selected = ref<ReconciliationRow>()
const detailOpen = computed({ get: () => !!selected.value, set: (value: boolean) => { if (!value) { closeDetail() } } })
const support = ref<StatisticsSupport>()
const fusion = ref<FusionPreview>()
const detailMode = ref<'difference' | 'fusion'>('difference')
const fusionLimited = computed(() => {
  const summary = fusion.value?.summary
  return !!summary && (summary.plan_state === 'LIMIT_REACHED' || summary.allocation_state === 'LIMIT_REACHED' || (summary.statistics_count_lower_bound ?? 0) >= 51 || (summary.box_count_lower_bound ?? 0) >= 51)
})
const supportBusy = ref(false)
const supportError = ref('')
let generation = 0
let detailGeneration = 0
let controller: AbortController | undefined
let detailController: AbortController | undefined
const fieldNames = [
  ['patient_id_state', '患者 ID'],
  ['patient_name_state', '患者姓名'],
  ['inpatient_department_state', '住院科室'],
  ['device_id_state', '设备编号'],
  ['operator_no_state', '操作员'],
  ['archive_type_state', '归档类型'],
  ['archive_date_state', '归档日期'],
  ['discharge_date_state', '出院日期'],
  ['page_count_state', '登记页数'],
] as const
const labels: Record<string, string> = {
  COMPLETE: '编号完整',
  SHELF_ONLY: '仅上架号',
  UNIQUE_MATCH: '唯一编号匹配',
  NO_MATCH: '未发现主档',
  INVALID_CODE: '无效编号',
  SHELF_ONLY_CANDIDATE: '仅上架号候选',
  LINK_CANDIDATE: '关联候选',
  MASTER_CANDIDATE_REVIEW: '建档候选待核实',
  ALREADY_LINKED: '已关联',
  REVIEW_REQUIRED: '需要核实',
  MATCH: '一致',
  MASTER_EMPTY: '主档为空',
  SOURCE_EMPTY: '来源为空',
  BOTH_EMPTY: '均为空',
  DIFFERENT: '存在差异',
  INVALID_SOURCE: '来源无效',
  NO_MASTER_METADATA: '主档无可比较属性',
  NO_LINKED_STATISTICS: '未发现已关联统计',
  NO_IDENTITY_CONSISTENT_SOURCE: '未发现编号一致来源',
  SINGLE_SOURCE_SUPPORT_OBSERVED: '观察到单一统计来源支持',
  NO_SINGLE_SOURCE_SUPPORT_OBSERVED: '未发现单一统计来源支持',
  SINGLE_SOURCE_CANDIDATE: '唯一整行来源候选',
  MULTIPLE_LINKED_SOURCES: '多条已关联来源待核实',
  MULTIPLE_OBSERVED_SOURCES: '多条观测来源待核实',
  INVALID_STATISTICS: '统计来源格式无效',
  PATIENT_LINK_CANDIDATE: '住院记录关联候选',
  PATIENT_MULTIPLE_SOURCES: '多条住院来源待核实',
  PATIENT_LIMIT_REACHED: '住院来源检查超限',
  PATIENT_EVIDENCE_CONFLICT: '上架号登记证据冲突',
  EXISTING_MASTER_REVIEW: '已有主档，融合待核实',
  CREATE_EVIDENCE_REQUIRED: '建档候选，需要补充证据',
  IDENTITY_REVIEW_REQUIRED: '身份需要核实',
  EVIDENCE_CONFLICT: '证据存在冲突',
  KEEP_MATCH: '建议保持一致字段',
  FILL_REVIEW: '补齐候选待核实',
  CONFLICT_REVIEW: '字段冲突待核实',
  INVALID_SOURCE_REVIEW: '无效来源待核实',
  NO_SOURCE_VALUE: '未发现可用来源值',
  BLOCKED: '预演受阻',
}
function label(value?: string | null) { return value ? labels[value] ?? censusLabel(value) : '—' }
function tone(value?: string | null) {
  if (['EVIDENCE_CONFLICT', 'BLOCKED', 'CONFLICT_REVIEW', 'INVALID_SOURCE_REVIEW', 'PATIENT_EVIDENCE_CONFLICT'].includes(value ?? '')) { return 'danger' }
  if (['EXISTING_MASTER_REVIEW', 'CREATE_EVIDENCE_REQUIRED', 'IDENTITY_REVIEW_REQUIRED', 'FILL_REVIEW', 'SINGLE_SOURCE_CANDIDATE', 'MULTIPLE_LINKED_SOURCES', 'MULTIPLE_OBSERVED_SOURCES', 'INVALID_STATISTICS', 'PATIENT_LINK_CANDIDATE', 'PATIENT_MULTIPLE_SOURCES', 'PATIENT_LIMIT_REACHED'].includes(value ?? '')) { return 'warning' }
  return ['DIFFERENT', 'INVALID_SOURCE', 'INVALID_CODE', 'NO_SINGLE_SOURCE_SUPPORT_OBSERVED', 'REVIEW_REQUIRED', 'MASTER_CANDIDATE_REVIEW', 'SHELF_ONLY_CANDIDATE', 'NO_MATCH'].includes(value ?? '') ? 'warning' : censusTone(value)
}
function closeDetail() {
  detailGeneration++
  detailController?.abort()
  selected.value = undefined
  support.value = undefined
  fusion.value = undefined
  detailMode.value = 'difference'
  supportBusy.value = false
  supportError.value = ''
}
function reset() {
  generation++
  controller?.abort()
  closeDetail()
  rows.value = []
  upper.value = undefined
  page.value = 1
  cursors.value = [undefined]
  busy.value = false
  errorText.value = ''
}
function deny() {
  reset()
  denied.value = true
}
async function load(target = 1) {
  if (!props.active || !allowed.value || denied.value || busy.value || target < 1 || target > cursors.value.length) { return }
  closeDetail()
  const version = ++generation
  controller?.abort()
  controller = new AbortController()
  busy.value = true
  errorText.value = ''
  rows.value = []
  try {
    const { data } = await getReconciliationRows(kind.value, cursors.value[target - 1], upper.value, controller.signal)
    if (version !== generation || !allowed.value || !props.active) { return }
    if (!data || !Array.isArray(data.rows)) { throw new Error('对账结果不可用') }
    rows.value = data.rows
    upper.value = data.upperId ?? undefined
    page.value = target
    // Rebuild the forward cursor after each live page; rows may have changed.
    cursors.value = cursors.value.slice(0, target)
    if (data.nextCursor != null) { cursors.value.push(data.nextCursor) }
  }
  catch (error) {
    if (version !== generation) { return }
    if (isSessionAccessDenied(error)) { deny() }
    else { errorText.value = getRequestErrorMessage(error) }
  }
  finally { if (version === generation) { busy.value = false } }
}
function refresh() { reset(); void load() }
async function inspect(row: ReconciliationRow, mode: 'difference' | 'fusion' = 'difference') {
  if (!props.active || !allowed.value || denied.value || busy.value || kind.value === 'PATIENT') { return }
  closeDetail()
  selected.value = row
  detailMode.value = mode
  const sourceKind = kind.value
  if (sourceKind !== 'MASTER' && mode !== 'fusion') { return }
  const version = detailGeneration
  detailController = new AbortController()
  supportBusy.value = true
  try {
    if (sourceKind === 'MASTER') {
      const { data } = await getStatisticsSupport(row.id, detailController.signal)
      if (version !== detailGeneration || !allowed.value || !props.active) { return }
      if (!data || data.master_id !== row.id) { throw new Error('来源证据结果不可用') }
      support.value = data
    }
    else if (sourceKind === 'STATISTICS' || sourceKind === 'BOX') {
      const { data } = await getFusionPreview(sourceKind, row.id, detailController.signal)
      if (version !== detailGeneration || !allowed.value || !props.active) { return }
      if (!data || data.summary?.source_id !== row.id || !Array.isArray(data.fields) || data.fields.length !== fieldNames.length
        || fieldNames.some(([key]) => data.fields.filter(field => `${field.field_name}_state` === key).length !== 1)) {
        throw new Error('融合预演结果不可用')
      }
      fusion.value = data
    }
  }
  catch (error) {
    if (version !== detailGeneration) { return }
    if (isSessionAccessDenied(error)) { deny() }
    else { supportError.value = getRequestErrorMessage(error) }
  }
  finally { if (version === detailGeneration) { supportBusy.value = false } }
}
watch(kind, refresh, { flush: 'sync' })
watch([allowed, () => useUserStore().token], () => { reset(); denied.value = false; void load() }, { flush: 'sync' })
watch(() => props.active, (active) => {
  if (active) { refresh() }
  else { reset() }
}, { immediate: true })
onBeforeUnmount(reset)
</script>

<template>
  <MrrSectionCard title="主数据对账" description="按当前记录检查主档身份和来源差异；不会修改数据或建立关联。">
    <template #actions>
      <el-button :disabled="busy || denied" @click="refresh">
        重新检查
      </el-button>
    </template>
    <div class="reconciliation-body">
      <el-segmented v-model="kind" aria-label="对账来源" :disabled="denied" :options="[{ label: '病案主档', value: 'MASTER' }, { label: '统计来源', value: 'STATISTICS' }, { label: '装箱来源', value: 'BOX' }, { label: '患者住院来源', value: 'PATIENT' }]" />
      <el-alert v-if="denied" title="主数据对账访问权限不足" type="error" :closable="false" />
      <template v-else>
        <p class="reconciliation-note">
          固定本次查询的主键上界，逐页读取当前数据；不是历史快照或全量统计。编号候选不代表身份确认或修复授权。
        </p>
        <p v-if="kind === 'PATIENT'" class="reconciliation-note">
          同一病案目标最多一条患者住院记录；高位病案号缺少上架号时不能单凭病案号关联。候选仅为编号与有限来源证据检查，不确认患者身份。
        </p>
        <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" />
        <el-table v-loading="busy" :data="rows" :aria-busy="busy" row-key="id">
          <template #empty>
            <AppEmpty v-if="!busy && !errorText" description="本范围未发现记录" />
          </template>
          <el-table-column prop="id" :label="kind === 'MASTER' ? '主档 ID' : '来源 ID'" min-width="110" />
          <el-table-column label="身份信息" min-width="120">
            <template #default="{ row }">
              {{ label(row.identity_state) }}
            </template>
          </el-table-column>
          <el-table-column label="候选判断" min-width="150">
            <template #default="{ row }">
              <MrrStatusTag :label="label(row.resolution_state)" :tone="tone(row.resolution_state)" />
            </template>
          </el-table-column>
          <el-table-column v-if="kind !== 'MASTER'" label="当前主档" min-width="110">
            <template #default="{ row }">
              {{ row.current_archive_id ?? '—' }}
            </template>
          </el-table-column>
          <el-table-column v-if="kind !== 'MASTER'" label="候选主档" min-width="110">
            <template #default="{ row }">
              {{ row.candidate_archive_id ?? '—' }}
            </template>
          </el-table-column>
          <el-table-column v-if="kind !== 'MASTER'" label="关联状态" min-width="120">
            <template #default="{ row }">
              {{ label(row.link_state) }}
            </template>
          </el-table-column>
          <el-table-column v-if="kind !== 'MASTER'" label="处理方向" min-width="145">
            <template #default="{ row }">
              {{ label(row.proposal_state) }}
            </template>
          </el-table-column>
          <el-table-column label="候选数下界" prop="candidate_count_lower_bound" width="110" />
          <el-table-column v-if="kind === 'PATIENT'" label="住院来源数下界" min-width="125">
            <template #default="{ row }">
              {{ row.peer_count_lower_bound ?? '—' }}
            </template>
          </el-table-column>
          <el-table-column v-else label="操作" :width="kind === 'STATISTICS' ? 180 : 110">
            <template #default="{ row }">
              <el-button v-if="kind !== 'BOX'" link type="primary" :disabled="busy" @click="inspect(row as ReconciliationRow)">
                {{ kind === 'MASTER' ? '来源证据' : '字段差异' }}
              </el-button>
              <el-button v-if="kind !== 'MASTER'" link type="primary" :disabled="busy" @click="inspect(row as ReconciliationRow, 'fusion')">
                融合预演
              </el-button>
            </template>
          </el-table-column>
        </el-table>
        <MrrCursorPagination :page="page" :max-reachable-page="cursors.length" :loading="busy" :can-previous="page > 1" :can-next="cursors.length > page" @jump="load">
          <template #summary>
            本页 {{ rows.length }} 条 · 主键上界 {{ upper ?? '—' }}
          </template>
        </MrrCursorPagination>
      </template>
    </div>
  </MrrSectionCard>
  <MrrDialog v-if="selected && active && allowed && !denied" v-model="detailOpen" :title="kind === 'MASTER' ? '统计来源证据' : detailMode === 'fusion' ? '主数据融合预演' : '统计字段差异'" :width="detailMode === 'fusion' ? '760px' : '620px'">
    <div class="reconciliation-body">
      <strong>{{ kind === 'MASTER' ? '主档' : '来源' }} ID {{ selected.id }}</strong>
      <template v-if="kind === 'MASTER'">
        <p class="reconciliation-note">
          当前已关联统计的有界检查；没有单一来源支持不等于主档错误，也不能证明历史拼接。
        </p>
        <el-alert v-if="supportError" :title="supportError" type="error" :closable="false" />
        <div v-loading="supportBusy" :aria-busy="supportBusy" class="reconciliation-support">
          <template v-if="support">
            <MrrStatusTag :label="label(support.support_state)" :tone="tone(support.support_state)" />
            <span>已关联统计数下界：{{ support.linked_count_lower_bound }}</span>
            <span>身份一致来源数下界：{{ support.consistent_source_count_lower_bound }}</span>
            <span>支持来源数下界：{{ support.supporting_source_count_lower_bound }}</span>
            <template v-if="support.selection_state">
              <MrrStatusTag :label="label(support.selection_state)" :tone="tone(support.selection_state)" />
              <span>候选统计记录 ID：{{ support.candidate_statistics_id ?? '—' }}</span>
              <p class="reconciliation-note">
                候选不代表已确认的权威来源，仅核查当前统计、装箱及编号登记证据，不授权写入或关联。
              </p>
            </template>
          </template>
        </div>
      </template>
      <template v-else-if="detailMode === 'fusion'">
        <p class="reconciliation-note">
          仅核查当前统计、装箱和编号登记证据，不含影像及 HIS。所有建议均需核实，不代表建档、关联或字段写入授权。
        </p>
        <el-alert v-if="supportError" :title="supportError" type="error" :closable="false" />
        <div v-loading="supportBusy" :aria-busy="supportBusy" class="reconciliation-body">
          <template v-if="fusion">
            <MrrStatusTag :label="label(fusion.summary.plan_state)" :tone="tone(fusion.summary.plan_state)" />
            <el-descriptions :column="2" border size="small">
              <el-descriptions-item label="候选主档">
                {{ fusion.summary.candidate_archive_id ?? '—' }}
              </el-descriptions-item>
              <el-descriptions-item label="编号登记">
                {{ label(fusion.summary.allocation_state) }}
              </el-descriptions-item>
              <el-descriptions-item label="身份信息">
                {{ label(fusion.summary.identity_state) }}
              </el-descriptions-item>
              <el-descriptions-item label="候选判断">
                {{ label(fusion.summary.resolution_state) }}
              </el-descriptions-item>
              <el-descriptions-item label="统计来源数下界">
                {{ fusion.summary.statistics_count_lower_bound ?? '—' }}
              </el-descriptions-item>
              <el-descriptions-item label="装箱来源数下界">
                {{ fusion.summary.box_count_lower_bound ?? '—' }}
              </el-descriptions-item>
              <el-descriptions-item label="冲突证据数下界">
                {{ fusion.summary.conflicting_count_lower_bound ?? '—' }}
              </el-descriptions-item>
              <el-descriptions-item label="仅上架号证据数下界">
                {{ fusion.summary.shelf_only_count_lower_bound ?? '—' }}
              </el-descriptions-item>
            </el-descriptions>
            <el-alert v-if="fusionLimited" title="达到检查上限，结果不代表完整证据" type="warning" :closable="false" />
            <el-table :data="fusion.fields" size="small" row-key="field_name">
              <el-table-column label="字段">
                <template #default="{ row }">
                  {{ fieldNames.find(([key]) => key === `${row.field_name}_state`)?.[1] ?? row.field_name }}
                </template>
              </el-table-column>
              <el-table-column label="处理建议" min-width="140">
                <template #default="{ row }">
                  <MrrStatusTag :label="label(row.field_action)" :tone="tone(row.field_action)" />
                </template>
              </el-table-column>
              <el-table-column label="不同有效值数下界" min-width="140">
                <template #default="{ row }">
                  {{ row.distinct_value_count_lower_bound ?? '—' }}
                </template>
              </el-table-column>
            </el-table>
          </template>
        </div>
      </template>
      <template v-else>
        <p v-if="!selected.candidate_archive_id">
          没有唯一编号候选，暂不比较字段。
        </p>
        <template v-else>
          <p class="reconciliation-note">
            对比独立解析出的候选主档 {{ selected.candidate_archive_id }}，而非直接信任现有外键。仅展示差异状态，不展示字段实际值。
          </p>
          <el-table :data="[...fieldNames]" size="small">
            <el-table-column label="字段">
              <template #default="{ row }">
                {{ row[1] }}
              </template>
            </el-table-column>
            <el-table-column label="差异状态">
              <template #default="{ row }">
                <MrrStatusTag :label="label(selected?.[row[0] as typeof fieldNames[number][0]])" :tone="tone(selected?.[row[0] as typeof fieldNames[number][0]])" />
              </template>
            </el-table-column>
          </el-table>
        </template>
      </template>
    </div>
    <template #footer>
      <el-button @click="closeDetail">
        关闭
      </el-button>
    </template>
  </MrrDialog>
</template>

<style scoped>
.reconciliation-body,
.reconciliation-support {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-3);
  min-width: 0;
}

.reconciliation-support {
  justify-items: start;
  min-height: 60px;
}

@media (max-width: 480px) {
  .reconciliation-body > :deep(.el-segmented .el-segmented__item) {
    padding: var(--mrr-space-1);
    font-size: var(--mrr-font-size-sm);
  }

  .reconciliation-body > :deep(.el-segmented .el-segmented__item-label) {
    line-height: 1.4;
    text-wrap: balance;
    white-space: normal;
  }
}

.reconciliation-note {
  margin: 0;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}
</style>
