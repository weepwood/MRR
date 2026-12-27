<script setup lang="ts">
import type { OperationOutcome, OperationQuery, OperationReport } from '@/api/modules/logs'
import dayjs from 'dayjs'
import { computed, nextTick, onBeforeUnmount, onDeactivated, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { getUserOperations } from '@/api/modules/logs'
import AppEmpty from '@/components/AppEmpty/index.vue'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrFilterDateRange from '@/components/MrrFilterBar/FilterDateRange.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import { useUserStore } from '@/store/modules/user'
import { checkSessionPermission } from '@/utils/permission'
import { isSessionAccessDenied } from '@/utils/session-access-denied'

const emit = defineEmits<{ locate: [id: string] }>()
const route = useRoute()
const user = useUserStore()
const allowed = computed(() => user.isSessionVerified && checkSessionPermission(user.profile.roleCode, user.permissions, 'log:read'))
const outcomes = {
  RETURNED: { label: '已响应', tone: 'info' },
  DENIED: { label: '访问被拒', tone: 'warning' },
  FAILED: { label: '异常或未通过', tone: 'danger' },
  OTHER: { label: '其他响应', tone: 'neutral' },
} as const
const open = ref(false)
const username = ref('')
const action = ref('')
const outcome = ref<OperationOutcome | ''>('')
const range = ref<string[] | null>(null)
const report = ref<OperationReport>()
const labels = ref<Record<string, string>>({})
const busy = ref(false)
const failure = ref('')
const denied = ref(false)
const anchor = ref<HTMLElement>()
const pages = ref<OperationQuery[]>([])
const retryPage = ref<{ draft: string, stack: OperationQuery[] }>()
const expanded = ref(false)
const rangeError = computed(() => {
  if (!range.value?.length) { return '' }
  const [start, end] = range.value
  const seconds = start && end ? dayjs(end).diff(dayjs(start), 'second') : Number.NaN
  if (!Number.isFinite(seconds) || seconds < 0) { return '请选择完整的起止时间，结束时间不能早于开始时间。' }
  return seconds >= 7 * 86400 ? '单次最多查询 7 天，起止时间均计入范围。请缩短时段。' : ''
})
const applied = ref('')
const draft = computed(() => JSON.stringify([username.value.trim(), action.value, outcome.value, range.value ?? []]))
const changed = computed(() => !!report.value && draft.value !== applied.value)
let current: AbortController | undefined

function clearFilters() {
  username.value = ''
  action.value = ''
  outcome.value = ''
  range.value = null
}
function clearReport() {
  current?.abort()
  current = undefined
  report.value = undefined
  labels.value = {}
  pages.value = []
  retryPage.value = undefined
  expanded.value = false
  applied.value = ''
  busy.value = false
  denied.value = false
  failure.value = ''
  clearFilters()
}
function close() {
  open.value = false
  clearReport()
}
watch([() => user.token, allowed, () => route.path], close, { flush: 'sync' })
watch(open, (value) => { if (!value) { clearReport() } }, { flush: 'sync' })
onDeactivated(close)
onBeforeUnmount(clearReport)

async function load(stack: OperationQuery[]) {
  if (!open.value || !allowed.value || !stack.length) { return }
  current?.abort()
  const controller = new AbortController()
  current = controller
  const token = user.token
  const snapshot = draft.value
  const valid = () => current === controller && open.value && token === user.token && allowed.value
  retryPage.value = undefined
  busy.value = true
  denied.value = false
  failure.value = ''
  report.value = undefined
  try {
    const { data } = await getUserOperations(stack[stack.length - 1], token, controller.signal)
    if (!valid()) { return }
    if (!data || !Array.isArray(data.rows) || !Array.isArray(data.accounts) || !Array.isArray(data.actions)
      || !data.labels || !data.startTime || !data.endTime || !Number.isSafeInteger(data.total)
      || !Number.isSafeInteger(data.failed) || !Number.isSafeInteger(data.denied)
      || data.total < data.rows.length || data.rows.length > 25
      || data.rows.some(row => !Object.hasOwn(outcomes, row.outcome) || !Object.hasOwn(data.labels, row.action))) {
      throw new Error('Invalid operation report')
    }
    pages.value = stack.map(q => ({ ...q, startTime: data.startTime, endTime: data.endTime }))
    applied.value = snapshot
    report.value = data
    labels.value = data.labels
    await nextTick()
    if (valid()) { anchor.value?.scrollIntoView?.({ block: 'nearest' }) }
  }
  catch (error) {
    if (!valid()) { return }
    denied.value = isSessionAccessDenied(error)
    if (denied.value) {
      clearFilters()
      pages.value = []
      labels.value = {}
    }
    else { retryPage.value = { draft: snapshot, stack } }
    failure.value = denied.value ? '当前账号无权查阅操作审计' : '操作审计读取失败，请检查时间范围或缩短查询时段后重试'
  }
  finally {
    if (valid()) { busy.value = false }
  }
}

function retry() {
  const page = retryPage.value
  if (page && page.draft === draft.value) { void load(page.stack) }
  else { search() }
}
function search() {
  if (rangeError.value) { return }
  expanded.value = false
  void load([{
    username: username.value.trim() || undefined,
    action: action.value || undefined,
    outcome: outcome.value || undefined,
    startTime: range.value?.[0],
    endTime: range.value?.[1],
  }])
}
function show() {
  if (!allowed.value) { return }
  open.value = true
  search()
}
function drill(field: 'username' | 'action', value: string) {
  if (busy.value || changed.value || !report.value) { return }
  range.value = [report.value.startTime, report.value.endTime]
  if (field === 'username') { username.value = value }
  else { action.value = value }
  search()
}
function move(next: boolean) {
  if (!report.value || busy.value || changed.value) { return }
  const stack = pages.value
  const rows = report.value.rows
  const tail = rows[rows.length - 1]
  if (next && report.value.hasMore && tail) {
    void load([...stack, { ...stack[0], beforeTime: tail.time, beforeId: tail.id }])
  }
  else if (!next && stack.length > 1) { void load(stack.slice(0, -1)) }
}
function locate(id: string) {
  if (!/^[0-9a-f]{16}$/.test(id) || !allowed.value || !open.value) { return }
  close()
  emit('locate', id)
}
</script>

<template>
  <el-button v-if="allowed" type="primary" plain @click="show">
    <FaIcon name="i-lucide:history" aria-hidden="true" />
    用户操作审计
  </el-button>
  <MrrDialog v-model="open" title="用户操作审计" width="min(1080px, 96vw)" sizing="detail" :footer="false">
    <div v-if="open && allowed" class="audit-workspace">
      <form class="audit-filters" @submit.prevent="search">
        <div>
          <label for="op-user">精确账号</label>
          <el-input id="op-user" v-model="username" placeholder="全部账号" maxlength="128" clearable />
        </div>
        <div>
          <label for="op-action">操作类型</label>
          <el-select id="op-action" v-model="action" placeholder="全部操作" filterable clearable value-on-clear="">
            <el-option v-for="(label, key) in labels" :key="key" :label="label" :value="key" />
          </el-select>
        </div>
        <div>
          <label for="op-outcome">操作结果</label>
          <el-select id="op-outcome" v-model="outcome" placeholder="全部结果" clearable value-on-clear="">
            <el-option v-for="(item, key) in outcomes" :key="key" :label="item.label" :value="key" />
          </el-select>
        </div>
        <div class="range-field">
          <span>访问时间 · 最多 7 天</span>
          <MrrFilterDateRange v-model="range" label="操作时间" with-time hint="，默认近 24 小时" />
        </div>
        <div class="audit-buttons">
          <el-button type="primary" native-type="submit" :loading="busy">
            查询
          </el-button>
          <el-button @click="clearFilters(); search()">
            重置
          </el-button>
        </div>
      </form>
      <div v-if="rangeError" role="alert" class="range-error">
        {{ rangeError }}
      </div>
      <div ref="anchor" class="audit-hint">
        仅统计已记录且能识别的业务请求，含自动加载。已响应不代表写入、阅读或交付完成。点击请求号可回查日志。
      </div>
      <AppError v-if="failure" size="compact" :message="failure" :retryable="!denied && !rangeError" @retry="retry" />
      <AppLoading v-else-if="busy && !report" type="table" :rows="5" />
      <template v-else-if="report">
        <div class="summary" aria-live="polite">
          <span>操作请求 <b>{{ report.total.toLocaleString() }}</b></span>
          <span>访问被拒 <b>{{ report.denied.toLocaleString() }}</b></span>
          <span>异常或未通过 <b>{{ report.failed.toLocaleString() }}</b></span>
          <span class="window">{{ report.startTime }} 至 {{ report.endTime }}</span>
        </div>
        <div v-if="changed" role="status" class="audit-hint">
          筛选条件已修改，以下仍为上次查询结果。请重新查询。
        </div>
        <div v-if="report.accounts.length" class="breakdown">
          <strong>活跃账号</strong>
          <el-button v-for="item in report.accounts" :key="item.value" link type="primary" :disabled="changed" @click="drill('username', item.value)">
            {{ item.value }} · {{ item.count }}
          </el-button>
        </div>
        <div v-if="report.actions.length" class="breakdown">
          <strong>操作分布</strong>
          <el-button v-for="item in (expanded ? report.actions : report.actions.slice(0, 6))" :key="item.value" link type="primary" :disabled="changed" @click="drill('action', item.value)">
            {{ report.labels[item.value] }} · {{ item.count }}
          </el-button>
          <el-button v-if="report.actions.length > 6" link :aria-expanded="expanded" @click="expanded = !expanded">
            {{ expanded ? '收起' : `全部 ${report.actions.length} 种` }}
          </el-button>
        </div>
        <div class="audit-paging">
          <strong>操作时间线 · 第 {{ pages.length }} 页</strong>
          <el-button :disabled="changed || pages.length <= 1" @click="move(false)">
            上一页
          </el-button>
          <el-button :disabled="changed || !report.hasMore" @click="move(true)">
            下一页
          </el-button>
        </div>
        <AppEmpty v-if="!report.rows.length" description="此范围没有匹配的操作记录" />
        <ol v-else class="operation-list" aria-label="操作时间线">
          <li v-for="row in report.rows" :key="`${row.time}:${row.id}`" class="operation-row">
            <time :datetime="row.time">{{ row.time.replace('T', ' ').slice(0, 19) }}</time>
            <div>
              <el-button v-if="row.username" class="account-name" type="primary" link :disabled="changed" @click="drill('username', row.username)">
                {{ row.username }}
              </el-button>
              <span v-else>身份未确认</span>
              <small>{{ row.clientIp || '来源未知' }}</small>
            </div>
            <div>
              <strong>{{ report.labels[row.action] }}</strong>
              <small v-if="row.note">{{ row.note }}</small>
              <small v-if="row.target">目标摘要 {{ row.target }}</small>
              <small v-if="row.inferred">按历史接口识别</small>
            </div>
            <div>
              <MrrStatusTag :tone="outcomes[row.outcome].tone" :label="outcomes[row.outcome].label" />
              <small>HTTP {{ row.status || '未知' }}</small>
            </div>
            <el-button v-if="row.requestId" class="request-link" type="primary" link @click="locate(row.requestId)">
              {{ row.requestId }}
            </el-button>
            <small v-else>无可回查请求号</small>
          </li>
        </ol>
      </template>
    </div>
  </MrrDialog>
</template>

<style scoped>
.audit-workspace {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-3);
  min-width: 0;
  font-size: var(--mrr-font-size-sm);
}

.audit-filters {
  display: grid;
  grid-template-columns: 1fr 1.2fr 1fr 2.6fr auto;
  gap: var(--mrr-space-2);
  align-items: end;
}

.range-error {
  color: var(--el-color-danger);
}

.audit-filters > div {
  min-width: 0;
}

.audit-filters label,
.range-field > span {
  display: block;
  margin-bottom: var(--mrr-space-1);
}

.range-field :deep(.el-date-editor) {
  width: 100%;
  max-width: 100%;
}

.summary,
.audit-buttons,
.audit-paging,
.breakdown {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2) var(--mrr-space-3);
  align-items: center;
}

.audit-workspace :deep(.el-button + .el-button) {
  margin-inline-start: 0;
}

.summary {
  padding: var(--mrr-space-3) var(--mrr-space-4);
  font-variant-numeric: tabular-nums;
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-md);
}

.summary b {
  margin-inline-start: var(--mrr-space-1);
  font-size: var(--mrr-font-size-lg);
}

.window,
.audit-hint,
.operation-row small,
time {
  color: var(--mrr-muted-foreground);
}

.window {
  margin-inline-start: auto;
}

.audit-paging strong {
  margin-inline-end: auto;
}

.operation-list {
  padding: 0;
  margin: 0;
  list-style: none;
}

.operation-row {
  display: grid;
  grid-template-columns: 148px minmax(96px, 1fr) minmax(180px, 2fr) 124px 144px;
  gap: var(--mrr-space-2) var(--mrr-space-3);
  align-items: center;
  padding: var(--mrr-space-3) var(--mrr-space-1);
  overflow-wrap: anywhere;
  border-top: 1px solid var(--mrr-border);
}

.operation-row small {
  display: block;
  font-size: var(--mrr-font-size-xs);
}

.request-link,
time {
  font-family: var(--mrr-font-mono);
  font-size: var(--mrr-font-size-xs);
}

.audit-workspace :deep(.el-button.is-link) {
  justify-content: flex-start;
  max-width: 100%;
  height: auto;
  text-align: start;
  overflow-wrap: anywhere;
  white-space: normal;
}

@media (max-width: 1100px) {
  .audit-filters {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }

  .range-field {
    grid-column: span 2;
  }
}

@media (max-width: 880px) {
  .operation-row {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .operation-row time {
    grid-column: 1 / -1;
  }

  .window {
    width: 100%;
    margin: 0;
  }
}

@media (max-width: 640px) {
  .audit-filters {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .audit-filters > :first-child,
  .audit-buttons {
    grid-column: 1 / -1;
  }

  .audit-paging strong {
    flex-basis: 100%;
  }

  .range-field :deep(.el-range-input) {
    min-width: 0;
    font-size: var(--mrr-font-size-xs);
  }
}

@media (max-width: 380px) {
  .range-field :deep(.el-date-editor.has-time-range) {
    display: grid;
    grid-template-columns: auto minmax(0, 1fr) auto;
    height: auto;
  }

  .range-field :deep(.has-time-range .el-range-input),
  .range-field :deep(.has-time-range .el-range-separator) {
    grid-column: 2;
    width: 100%;
    line-height: 20px;
  }

  .range-field :deep(.has-time-range .el-range__icon) {
    grid-area: 1 / 1 / 4 / 2;
  }

  .range-field :deep(.has-time-range .el-range__close-icon) {
    grid-area: 1 / 3 / 4 / 4;
  }
}
</style>
