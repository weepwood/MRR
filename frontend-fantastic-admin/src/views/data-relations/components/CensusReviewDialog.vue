<script setup lang="ts">
import type { CensusRecheck, CensusReviewAction, CensusReviewContext, CensusReviewEvent, CensusReviewTarget } from '@/api/modules/census'
import { decideCensusReview, getCensusReview, recheckCensusObservation } from '@/api/modules/census'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import { formatDateTime } from '@/utils/display-format'
import { getRequestErrorMessage } from '@/utils/request-error-message'
import { hasPermission } from '@/utils/session'
import { isSessionAccessDenied } from '@/utils/session-access-denied'

import { censusLabel } from './census-labels'

const props = defineProps<{ target: CensusReviewTarget, readOnly?: boolean, boundEventId?: string }>()
const emit = defineEmits<{ close: [], denied: [] }>()
const open = computed({ get: () => true, set: (value: boolean) => { if (!value) { emit('close') } } })
const allowed = computed(() => hasPermission('system:manage') && hasPermission('record:manage'))
const context = ref<CensusReviewContext>()
const events = ref<CensusReviewEvent[]>([])
const loading = ref(false)
const saving = ref(false)
const errorText = ref('')
const rechecking = ref(false)
const recheckError = ref('')
const recheckResult = ref<CensusRecheck>()
const recheckLabels: Record<string, string> = {
  RECORD_UNAVAILABLE: '当前记录未找到',
  CHECK_INCOMPLETE: '复验不完整',
  SHELF_CHANGED: '观测上架号已变化',
  CURRENT_INACTIVE: '当前影像标记失效',
  CURRENT_ACTIVITY_UNKNOWN: '当前影像有效性未知',
  CURRENT_AMBIGUOUS: '当前主档存在多个候选',
  IDENTITY_EVIDENCE_INSUFFICIENT: '历史或当前身份依据不足',
  CURRENT_LINK_MATCH: '当前关联通过规则检查',
  CURRENT_LINK_ANOMALY: '当前关联仍存在异常',
  OBSERVATION_CHANGED: '跨表观测状态有变化',
  OBSERVATION_UNCHANGED: '跨表观测状态未变化',
  HISTORICAL_SHELF_UNAVAILABLE: '历史上架号证据不足',
  CURRENT_SHELF_UNAVAILABLE: '当前上架号证据不足',
  SAME_SHELF_OBSERVED: '观测上架号一致（不保证完整身份）',
  SAME_SHELF_QUERY: '相同上架号范围复验',
  LINK: '关联状态',
  CANDIDATE: '主档候选',
  INACTIVE: '失效标志行',
}
function recheckLabel(value?: string | null) { return value ? recheckLabels[value] ?? censusLabel(value) : '未获得观测' }
const labels = { OPEN: '待核实', CONFIRMED: '已确认历史观测', DEFERRED: '已暂缓' }
const tone = computed(() => context.value?.status === 'CONFIRMED' ? 'info' : context.value?.status === 'DEFERRED' ? 'warning' : 'neutral')
const writable = computed(() => !props.readOnly && allowed.value && context.value?.writable && context.value.reviewable && !loading.value && !saving.value && !rechecking.value)
let generation = 0
let controller: AbortController | undefined

function invalidate() {
  generation++
  controller?.abort()
  context.value = undefined
  events.value = []
  loading.value = false
  saving.value = false
  rechecking.value = false
  recheckResult.value = undefined
  recheckError.value = ''
  errorText.value = ''
}
function failure(error: unknown) {
  if (isSessionAccessDenied(error)) {
    invalidate()
    emit('denied')
    return
  }
  errorText.value = getRequestErrorMessage(error)
}
async function load(append = false, preserveError = false) {
  if (!allowed.value || loading.value || saving.value || rechecking.value) { return }
  const before = append ? context.value?.nextBefore : 0
  if (before == null) { return }
  const current = ++generation
  controller?.abort()
  controller = new AbortController()
  loading.value = true
  if (!preserveError) { errorText.value = '' }
  if (!append) { context.value = undefined; events.value = []; recheckResult.value = undefined; recheckError.value = '' }
  try {
    const { data } = await getCensusReview(props.target, before, controller.signal)
    if (current !== generation || !allowed.value) { return }
    if (!data || !Array.isArray(data.events)) { throw new Error('复核结果不可用') }
    if (append && context.value?.revision !== data.revision) {
      // A new event arrived while browsing old history; reload the first page.
      loading.value = false
      await load(false)
      return
    }
    context.value = data
    events.value = append ? [...events.value, ...data.events] : data.events
  }
  catch (error) {
    if (current !== generation) { return }
    context.value = undefined
    events.value = []
    failure(error)
  }
  finally { if (current === generation) { loading.value = false } }
}
async function recheck() {
  if (!allowed.value || !context.value || loading.value || saving.value || rechecking.value) { return }
  const current = ++generation
  controller?.abort()
  controller = new AbortController()
  rechecking.value = true
  recheckResult.value = undefined
  recheckError.value = ''
  try {
    const { data } = await recheckCensusObservation(props.target, controller.signal)
    if (current !== generation || !allowed.value) { return }
    if (!data || !Array.isArray(data.comparisons)) { throw new Error('复验结果不可用') }
    recheckResult.value = data
  }
  catch (error) {
    if (current !== generation) { return }
    if (isSessionAccessDenied(error)) { failure(error) }
    else { recheckError.value = getRequestErrorMessage(error) }
  }
  finally { if (current === generation) { rechecking.value = false } }
}
async function decide(action: CensusReviewAction) {
  if (!writable.value || !context.value) { return }
  const current = generation
  const revision = context.value.revision
  saving.value = true
  recheckResult.value = undefined
  recheckError.value = ''
  errorText.value = ''
  try {
    const { data } = await decideCensusReview(props.target, revision, action)
    if (current !== generation || !allowed.value) { return }
    if (!data) { throw new Error('复核结果不可用') }
  }
  catch (error) {
    if (current !== generation) { return }
    failure(error)
  }
  finally {
    if (current === generation && allowed.value) {
      // Always read the committed state, even after a conflict or uncertain response.
      saving.value = false
      await load(false, true)
    }
  }
}
watch([allowed, () => useUserStore().token, () => useUserStore().sessionEpoch], () => { invalidate(); emit('close') }, { flush: 'sync' })
watch([() => props.target.kind, () => props.target.job, () => props.target.entity, () => props.boundEventId], () => {
  invalidate()
  void load()
}, { flush: 'sync' })
onMounted(() => { void load() })
onBeforeUnmount(invalidate)
</script>

<template>
  <MrrDialog v-model="open" :title="readOnly ? '工单历史来源' : '历史异常复核'" sizing="detail" width="620px" :closable="!saving" :close-on-click-overlay="false" :close-on-press-escape="!saving">
    <div class="review-content">
      <div class="review-identity">
        <span>任务 #{{ target.job }}</span>
        <strong>{{ target.kind === 'SCAN' ? '影像 ID' : '上架号' }} {{ target.entity }}</strong>
      </div>
      <el-alert v-if="readOnly" :title="`工单绑定复核事件 #${boundEventId ?? '未知'}。这里只读查看对应观测的最新复核及历史列表，不证明已定位到绑定事件或原审批仍有效。`" type="info" :closable="false" />
      <el-alert v-else title="仅确认本次历史观测，不代表当前缺失、已修复或授权修改病案。" type="info" :closable="false" />
      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" />
      <div v-loading="loading" class="review-history" :aria-busy="loading">
        <template v-if="context">
          <div class="review-state">
            <MrrStatusTag :label="labels[context.status]" :tone="tone" />
            <span>版本 {{ context.revision }}</span>
          </div>
          <p v-if="!context.reviewable">
            此观测无待复核信号，不需要人工确认。
          </p>
          <p v-else-if="!context.writable && !readOnly">
            复核写入已关闭或系统只读，仍可查看历史。
          </p>
          <div class="review-state">
            <h3>当前数据复验</h3>
            <el-button :loading="rechecking" :disabled="loading || saving || rechecking" @click="recheck">
              检查当前数据
            </el-button>
          </div>
          <el-alert v-if="recheckError" :title="recheckError" type="error" :closable="false" />
          <div v-if="recheckResult" class="review-history">
            <strong>{{ recheckLabel(recheckResult.outcome) }}</strong>
            <span>{{ recheckLabel(recheckResult.identityComparison) }}</span>
            <div class="review-meta">
              历史：{{ formatDateTime(recheckResult.historicalObservedAt) }} · 当前：{{ formatDateTime(recheckResult.currentObservedAt) }}
            </div>
            <el-table :data="recheckResult.comparisons" size="small">
              <el-table-column label="数据维度" min-width="100">
                <template #default="{ row }">
                  {{ recheckLabel(row.dimension) }}
                </template>
              </el-table-column>
              <el-table-column label="历史观测" min-width="130">
                <template #default="{ row }">
                  {{ recheckLabel(row.historical) }}
                </template>
              </el-table-column>
              <el-table-column label="当前观测" min-width="130">
                <template #default="{ row }">
                  {{ recheckLabel(row.current) }}
                </template>
              </el-table-column>
            </el-table>
            <el-alert title="当前复验沿用历史规则1，只是新的只读观测，不证明完整身份，不会改变复核状态或自动认定异常已解决。" type="info" :closable="false" />
          </div>
          <h3>复核历史</h3>
          <p v-if="!events.length">
            暂无人工决策
          </p>
          <el-timeline v-else>
            <el-timeline-item v-for="event in events" :key="event.revision" :timestamp="formatDateTime(event.occurredAt)">
              <strong>{{ labels[event.status] }}</strong>
              <div class="review-meta">
                版本 {{ event.revision }} · 操作者 ID {{ event.actorId }}
              </div>
            </el-timeline-item>
          </el-timeline>
          <el-button v-if="context.nextBefore != null" :disabled="loading || saving || rechecking" @click="load(true)">
            更早记录
          </el-button>
        </template>
        <el-button v-else-if="!loading" :disabled="saving" @click="load()">
          重新读取
        </el-button>
      </div>
    </div>
    <template #footer>
      <el-button :disabled="saving" @click="emit('close')">
        关闭
      </el-button>
      <template v-if="!readOnly && context?.status === 'OPEN'">
        <el-button :disabled="!writable" @click="decide('DEFER')">
          暂缓处理
        </el-button>
        <el-button type="primary" :disabled="!writable" :loading="saving" @click="decide('CONFIRM')">
          确认历史异常
        </el-button>
      </template>
      <el-button v-else-if="!readOnly && context" type="primary" :disabled="!writable" :loading="saving" @click="decide('REOPEN')">
        重新核实
      </el-button>
    </template>
  </MrrDialog>
</template>

<style scoped>
.review-content,
.review-history {
  display: grid;
  gap: var(--mrr-space-3);
  min-width: 0;
}

.review-identity,
.review-state {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3);
  align-items: center;
}

.review-meta,
.review-state > span {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
</style>
