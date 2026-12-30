<script setup lang="ts">
import type { DatabaseCheck } from '@/api/modules/database-check'
import { computed, onActivated, onBeforeUnmount, onDeactivated, onMounted, ref, watch } from 'vue'
import { cancelDatabaseCheck, exportDatabaseCheck, getDatabaseCheck, startDatabaseCheck } from '@/api/modules/database-check'
import MrrInfoTip from '@/components/MrrInfoTip/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import { useUserStore } from '@/store/modules/user'
import { formatDateTime } from '@/utils/display-format'
import { downloadBlob } from '@/utils/file-download'
import { hasPermission } from '@/utils/session'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { formatNumber } from '../relation-format'

const user = useUserStore()
const report = ref<DatabaseCheck>()
const error = ref('')
const expanded = ref(false)
const busy = ref(false)
const exporting = ref(false)
const allowed = computed(() => hasPermission('system:read') && hasPermission('system:manage'))
const status = computed(() => report.value?.status || 'IDLE')
const pending = computed(() => ['PREFLIGHT', 'RUNNING', 'CANCELLING'].includes(status.value))
const complete = computed(() => status.value === 'SUCCESS' && !!report.value?.id)
const attention = computed(() => report.value?.guards.filter(g => g.result !== '通过') || [])
function priority(row: DatabaseCheck['findings'][number]) {
  return row.count > 0 && (['关联目标不符', '引用失效', '关联编号冲突'].includes(row.item)
    || ['同一上架号不同证件', '同一主档多条登记'].includes(row.detail))
}
const findings = computed(() => [...(report.value?.findings || [])].sort((a, b) => Number(priority(b)) - Number(priority(a))))
const hasPriority = computed(() => findings.value.some(priority))
const labels = { IDLE: '未检查', PREFLIGHT: '正在预检', RUNNING: '正在核对五张表', CANCELLING: '正在取消', CANCELLED: '已取消', FAILED: '检查未完成', SUCCESS: '检查完成' }
const tone = computed(() => {
  if (error.value || status.value === 'FAILED') { return 'danger' }
  if (pending.value) { return 'info' }
  return complete.value ? 'success' : 'neutral'
})
let generation = 0
let active = true
let timer: ReturnType<typeof setTimeout> | undefined

function reset() {
  ++generation
  clearTimeout(timer)
  report.value = undefined
  error.value = ''
  expanded.value = false
  busy.value = false
  exporting.value = false
}

function current(version: number) {
  return active && allowed.value && generation === version && user.sharedSessionIsCurrent()
}

function failed(reason: unknown) {
  reset()
  error.value = isSessionAccessDenied(reason) ? '检查权限已变化' : '未取得最新结果，请刷新'
}

// The database validates the independent source counts. Check the received report for truncation.
function completeReport(rows: DatabaseCheck['findings']) {
  const sources = ['主档', '住院', '扫描', '装箱', '统计']
  const totals = new Map<string, number>()
  const parts = new Map<string, number>()
  const cross = new Set<string>()
  const seen = new Set<string>()
  for (const row of rows) {
    const key = JSON.stringify([row.source, row.scope, row.item, row.detail])
    if (!Number.isSafeInteger(row.count) || row.count < 0 || seen.has(key)) { return false }
    seen.add(key)
    if (row.item === '交叉检查') {
      cross.add(row.detail)
      continue
    }
    if (!sources.includes(row.source)) { return false }
    if (row.item === '总行数') {
      if (totals.has(row.source) || row.scope !== '全部' || row.detail !== '合计') { return false }
      totals.set(row.source, row.count)
    }
    else {
      parts.set(row.source, (parts.get(row.source) ?? 0) + row.count)
    }
  }
  return cross.size === 5 && sources.every(source => totals.get(source) === (parts.get(source) ?? 0))
}

async function check(action: 'read' | 'start' | 'cancel') {
  if (!current(generation) || busy.value || exporting.value) { return }
  if (action === 'start' && pending.value) { return }
  const id = report.value?.id
  if (action === 'cancel' && (!pending.value || !id)) { return }
  clearTimeout(timer)
  const version = ++generation
  busy.value = true
  if (action === 'start') {
    report.value = undefined
    expanded.value = false
  }
  try {
    const response = await (action === 'start'
      ? startDatabaseCheck()
      : action === 'cancel' ? cancelDatabaseCheck(id!) : getDatabaseCheck())
    if (!current(version)) { return }
    const data = response.data
    if (!data || !Object.keys(labels).includes(data.status) || !Array.isArray(data.guards) || !Array.isArray(data.findings)
      || (data.status !== 'IDLE' && !data.id) || (data.status === 'SUCCESS' && (!data.guards.length || !completeReport(data.findings)))) {
      throw new Error('检查响应不完整')
    }
    if (pending.value && id && data.id !== id) {
      reset()
      error.value = '检查批次已变化，请刷新'
      return
    }
    error.value = ''
    report.value = data
    if (pending.value) { timer = setTimeout(() => void check('read'), 2000) }
  }
  catch (reason) {
    if (current(version)) { failed(reason) }
  }
  finally {
    if (current(version)) { busy.value = false }
  }
}

async function download() {
  const id = report.value?.id
  const version = generation
  if (!current(version) || !id || !complete.value || busy.value || exporting.value) { return }
  exporting.value = true
  try {
    const blob = await exportDatabaseCheck(id)
    if (!current(version) || report.value?.id !== id) { return }
    const completed = new Date(report.value.completedAt || '')
    const day = Number.isNaN(completed.getTime()) ? '' : completed.toLocaleDateString('sv-SE')
    downloadBlob(blob, `MRR-数据库检查-脱敏汇总${day ? `-${day}` : ''}.csv`, 1000)
  }
  catch (reason) {
    if (current(version)) { failed(reason) }
  }
  finally {
    if (current(version)) { exporting.value = false }
  }
}

watch([() => user.token, () => user.sessionEpoch, allowed], reset, { flush: 'sync' })
onMounted(() => void check('read'))
onDeactivated(() => {
  active = false
  reset()
})
onActivated(() => {
  if (active) { return }
  active = true
  void check('read')
})
onBeforeUnmount(() => {
  active = false
  reset()
})
</script>

<template>
  <section v-if="allowed" class="db-check" aria-label="数据库检查">
    <div class="db-check__bar">
      <div class="db-check__info">
        <FaIcon name="i-lucide:database" aria-hidden="true" />
        <span>数据库检查</span>
        <MrrInfoTip label="查看数据库检查说明" content="只读核对主档、住院、扫描、统计和装箱。建议低峰执行。仅保留最近一次结果，服务重启后清空。导出隐藏小样本和相关总数。" />
        <span role="status">
          <MrrStatusTag :label="error || labels[status]" :tone="tone" :live="pending" />
        </span>
        <span v-if="report?.message || report?.completedAt" class="db-check__note">
          {{ report.message || formatDateTime(report.completedAt) }}
        </span>
        <el-button v-if="report?.guards.length && !pending" link type="primary" :aria-expanded="expanded" @click="expanded = !expanded">
          {{ expanded ? '收起' : '查看结果' }}{{ !expanded && attention.length ? ` · ${attention.length} 项预检待核` : '' }}
        </el-button>
      </div>
      <div class="db-check__actions">
        <el-button v-if="error" :disabled="busy" @click="check('read')">
          刷新状态
        </el-button>
        <el-button :loading="exporting" :disabled="!complete || busy" @click="download">
          <FaIcon name="i-lucide:download" aria-hidden="true" />
          导出脱敏汇总
        </el-button>
        <el-button v-if="pending" :disabled="busy || status === 'CANCELLING'" @click="check('cancel')">
          取消检查
        </el-button>
        <el-button v-else type="primary" :disabled="!!error || exporting" :loading="busy" @click="check('start')">
          <FaIcon name="i-lucide:scan-line" aria-hidden="true" />
          一键检查
        </el-button>
      </div>
    </div>
    <div v-if="expanded && report" class="db-check__result">
      <ul v-if="attention.length">
        <li v-for="guard in attention" :key="guard.item">
          {{ guard.item }} · {{ guard.result }}
        </li>
      </ul>
      <template v-if="complete">
        <p v-if="hasPriority" class="db-check__note">
          优先核查标红项。请按院内流程暂停争议记录的调阅和导出。由授权人员在同一副本用 05 定位、03 对照来源，同架证件冲突查 04 全组登记。来源显示待核时仍保留原冲突。
        </p>
        <div class="db-check__table" tabindex="0" role="region" aria-label="数据库检查分项结果">
          <table>
            <thead>
              <tr>
                <th>来源和范围</th>
                <th>检查项</th>
                <th>判断依据</th>
                <th>数量</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in findings" :key="[row.source, row.scope, row.item, row.detail].join('/')" :class="{ priority: priority(row) }">
                <td>{{ row.source }} · {{ row.scope }}</td>
                <td>{{ row.item }}</td>
                <td>{{ row.detail }}</td>
                <td>{{ formatNumber(row.count) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <span class="db-check__note">交叉检查与分项可能重叠，不能相加。编号吻合仍需核实住院归属。</span>
      </template>
    </div>
  </section>
</template>

<style scoped>
.db-check {
  min-width: 0;
  padding: 12px 16px;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-light);
  border-radius: 10px;
}

.db-check__bar,
.db-check__info,
.db-check__actions {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  min-width: 0;
}

.db-check__bar {
  justify-content: space-between;
}

.db-check__info > svg {
  color: var(--el-color-primary);
}

.db-check__note {
  font-size: 13px;
  color: var(--el-text-color-secondary);
}

.db-check__actions :deep(.el-button) {
  padding-inline: 14px;
  margin-inline-start: 0;
}

.db-check__actions :deep(.el-button svg) {
  margin-inline-end: 6px;
}

.db-check__result {
  display: grid;
  gap: 12px;
  min-width: 0;
  padding-top: 14px;
}

.db-check__result ul {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 20px;
  padding: 0;
  margin: 0;
  font-size: 13px;
  color: var(--el-text-color-regular);
  list-style: none;
}

.db-check__table {
  max-height: 360px;
  overflow: auto;
  background: var(--el-bg-color);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
}

.db-check table {
  width: 100%;
  font-size: 14px;
  text-align: left;
  border-spacing: 0;
}

.db-check th,
.db-check td {
  padding: 9px 14px;
  border-bottom: 1px solid var(--el-border-color-lighter);
}

.db-check th {
  position: sticky;
  top: 0;
  background: var(--el-fill-color-light);
}

.db-check th:last-child,
.db-check td:last-child {
  font-variant-numeric: tabular-nums;
  text-align: right;
}

.db-check .priority td:nth-child(2),
.db-check .priority td:last-child {
  color: var(--el-color-danger);
}

@media (max-width: 900px) {
  .db-check table,
  .db-check tbody {
    display: block;
  }

  .db-check thead {
    position: absolute;
    clip-path: inset(50%);
  }

  .db-check tr {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    gap: 4px 10px;
    padding: 10px 12px;
    border-bottom: 1px solid var(--el-border-color-lighter);
  }

  .db-check td {
    padding: 0;
    border: none;
  }

  .db-check td:first-child,
  .db-check td:nth-child(3) {
    font-size: 12px;
    color: var(--el-text-color-secondary);
  }

  .db-check td:last-child {
    grid-row: 1 / 4;
    grid-column: 2;
    align-self: center;
  }
}
</style>
