<script setup lang="ts">
import type { MigrationArchiveCandidate, MigrationArchiveIssue, MigrationArchiveRecord, MigrationArchiveSummary } from '@/api/modules/oss'
import { RefreshCw } from 'lucide-vue-next'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { getMigrationArchiveHistory, getMigrationArchiveIssues, getMigrationArchiveSummary, getNextMigrationArchives } from '@/api/modules/oss'
import MrrDataTablePanel from '@/components/MrrDataTablePanel/index.vue'
import MrrDrawer from '@/components/MrrDrawer/index.vue'
import MrrFilterActionButton from '@/components/MrrFilterActionButton/index.vue'
import MrrFilterBar from '@/components/MrrFilterBar/index.vue'
import { migrationStatusMeta, migrationStatusTag } from '@/constants/migration-status'
import { vPageSizeLabel } from '@/ui/provider/control-labels'

const props = defineProps<{ refreshKey: number, active: boolean }>()
const rows = ref<MigrationArchiveRecord[]>([])
const summary = ref<MigrationArchiveSummary>()
const candidates = ref<MigrationArchiveCandidate[]>([])
const candidateError = ref(false)
const trend = computed(() => (Array.isArray(summary.value?.daily) ? summary.value.daily : []).map(row => ({ day: row.day, count: row.completed })))
const maxTrend = computed(() => Math.max(1, ...trend.value.map(row => row.count)))
const issues = ref<MigrationArchiveIssue[]>([])
const issueBusy = ref(false)
const issueError = ref(false)
const issueAfter = ref(0)
const issueMore = ref(false)
let issueController: AbortController | undefined

const page = ref(1)
const size = ref(20)
const total = ref(0)
const status = ref('')
const code = ref('')
const applied = ref<{ status?: string, code?: string }>({})
const busy = ref(false)
const error = ref(false)
const detail = ref<MigrationArchiveRecord>()
const detailVisible = ref(false)
let controller: AbortController | undefined
let generation = 0

const issueLabels: Record<string, string> = {
  SOURCE_EMPTY: '源文件为空',
  SOURCE_LENGTH_MISMATCH: '源文件长度不一致',
  SOURCE_FORMAT_MISMATCH: '源文件格式标识不匹配',
  SOURCE_SIZE_LIMIT: '超过单文件大小限制',
  OSS_CONDITIONAL_WRITE_REJECTED: 'OSS 拒绝条件写入',
  OSS_STORED_INTEGRITY: '写入后回读完整性异常',
  LOCAL_TEMP_UNSAFE: '临时目录权限不安全',
  OBJECT_CONFLICT: '同名对象内容不一致',
  SOURCE_FILE_UNAVAILABLE: '源文件不存在或不可读取',
  SOURCE_OR_OSS_PERMISSION: '来源或 OSS 权限异常',
  SOURCE_OR_OSS_TIMEOUT: '读取或上传超时',
  SOURCE_OR_OSS_CONNECTION: '连接异常',
  SOURCE_OR_OSS_IO_FAILED: '读取或上传失败',
  LOCAL_DISK_SPACE: '本地临时存储空间不足',
}
function issueLabel(code?: string | null) { return code ? issueLabels[code] ?? code : '—' }
function formatDate(value?: string | null) {
  return value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '—'
}
function num(value?: number) { return typeof value === 'number' && Number.isFinite(value) ? value.toLocaleString('zh-CN') : '—' }
function bytes(value: number | undefined) {
  if (typeof value !== 'number' || !Number.isFinite(value) || value < 0) { return '—' }
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  let index = 0
  while (value >= 1024 && index < units.length - 1) { value /= 1024; index++ }
  return `${value.toFixed(index ? 2 : 0)} ${units[index]}`
}
function elapsed(row: MigrationArchiveRecord) {
  const end = row.endedAt || row.updatedAt
  if (!end) { return '—' }
  const seconds = Math.max(0, Math.floor((Date.parse(end) - Date.parse(row.startedAt)) / 1000))
  if (!Number.isFinite(seconds)) { return '—' }
  return seconds >= 3600 ? `${Math.floor(seconds / 3600)}时 ${Math.floor(seconds % 3600 / 60)}分` : seconds >= 60 ? `${Math.floor(seconds / 60)}分 ${seconds % 60}秒` : `${seconds}秒`
}
async function load(silent = false) {
  if (!props.active || (silent && busy.value)) { return }
  const current = ++generation
  controller?.abort()
  const request = new AbortController()
  controller = request
  if (!silent) { busy.value = true }
  error.value = false
  try {
    const [history, totals, next] = await Promise.all([
      getMigrationArchiveHistory({ ...applied.value, page: page.value, size: size.value }, request.signal),
      getMigrationArchiveSummary(request.signal),
      getNextMigrationArchives(request.signal).catch(() => undefined),
    ])
    if (current !== generation || request.signal.aborted || !props.active) { return }
    if (!Array.isArray(history.data?.list) || !totals.data) { throw new Error('invalid history') }
    rows.value = history.data.list
    total.value = history.data.total ?? 0
    summary.value = totals.data
    candidateError.value = !Array.isArray(next?.data)
    if (Array.isArray(next?.data)) { candidates.value = next.data }
    if (detailVisible.value && detail.value) { detail.value = rows.value.find(row => row.id === detail.value?.id) ?? detail.value }
  }
  catch { if (current === generation && !request.signal.aborted) { error.value = true } }
  finally { if (current === generation) { busy.value = false } }
}
function search() {
  applied.value = { status: status.value || undefined, code: code.value.trim() || undefined }
  page.value = 1
  void load()
}
function reset() { status.value = ''; code.value = ''; search() }
async function loadIssues(more = false) {
  const id = detail.value?.id
  if (id == null || !detailVisible.value) { return }
  issueController?.abort()
  const request = new AbortController()
  issueController = request
  issueBusy.value = true
  issueError.value = false
  try {
    const response = await getMigrationArchiveIssues(id, more ? issueAfter.value : 0, request.signal)
    if (request.signal.aborted || issueController !== request || detail.value?.id !== id) { return }
    if (!Array.isArray(response.data?.list)) { throw new Error('invalid issues') }
    issues.value = more ? [...issues.value, ...response.data.list] : response.data.list
    issueAfter.value = response.data.nextAfterId
    issueMore.value = response.data.hasMore
  }
  catch { if (!request.signal.aborted && issueController === request) { issueError.value = true } }
  finally { if (issueController === request) { issueBusy.value = false } }
}
function show(row: MigrationArchiveRecord) {
  detail.value = { ...row }
  issues.value = []
  issueAfter.value = 0
  issueMore.value = false
  detailVisible.value = true
  void loadIssues()
}
watch(detailVisible, (visible) => { if (!visible) { issueController?.abort(); issueBusy.value = false } })
watch(() => props.refreshKey, () => void load(true))
watch(() => props.active, (active) => {
  if (active) { void load() }
  else { generation++; controller?.abort(); busy.value = false; detailVisible.value = false }
})
onMounted(() => void load())
onBeforeUnmount(() => { generation++; controller?.abort(); issueController?.abort() })
</script>

<template>
  <MrrDataTablePanel title="病案迁移历史" description="每次自动处理独立留痕；只有整本图片迁移齐全才记录完整迁移时间。" :count="total">
    <template #actions>
      <el-button :icon="RefreshCw" :loading="busy" @click="load()">
        刷新病案
      </el-button>
    </template>
    <template #filters>
      <div v-if="summary" class="archive-history-stats">
        <div><span>完整迁移记录</span><strong>{{ num(summary.completed) }}</strong></div>
        <div><span>未完整处理记录</span><strong>{{ num(summary.incomplete) }}</strong></div>
        <div><span>今日完整迁移</span><strong>{{ num(summary.today) }}</strong></div>
        <div><span>成功处理数据量</span><strong>{{ bytes(summary.bytes) }}</strong></div>
      </div>
      <div class="archive-overview-grid">
        <section class="archive-overview-section">
          <div class="archive-overview-title">
            <strong>下一批候选病案</strong><small>实时预览，非固定队列</small>
          </div>
          <div v-for="item in candidates" :key="item.sjh" class="archive-candidate-row">
            <span>{{ item.sjh }}</span><small>{{ num(item.migratedCount) }} / {{ num(item.totalCount) }} 张已迁移</small>
          </div>
          <p v-if="candidateError" class="archive-empty">
            候选读取失败，可能仍显示上次预览。
          </p>
          <p v-else-if="!candidates.length" class="archive-empty">
            暂无可展示候选病案
          </p>
        </section>
        <section class="archive-overview-section">
          <div class="archive-overview-title">
            <strong>最近完整迁移趋势</strong><small>按完成日期统计处理记录</small>
          </div>
          <div v-if="trend.length" class="archive-trend">
            <div v-for="item in trend" :key="item.day" class="archive-trend-column" :title="`${item.day}：${item.count} 本`">
              <small>{{ item.count }}</small>
              <div class="archive-trend-track">
                <div class="archive-trend-bar" :style="{ height: `${item.count / maxTrend * 100}%` }" />
              </div>
              <small>{{ item.day.slice(5) }}</small>
            </div>
          </div>
          <p v-else class="archive-empty">
            完成首本病案后显示趋势
          </p>
        </section>
      </div>
      <el-alert v-if="error" title="历史读取失败，保留上次结果；请刷新重试。" type="warning" :closable="false" />
      <form @submit.prevent="search">
        <MrrFilterBar embedded labelled :focus-ring="false">
          <div class="mrr-filter-field mrr-filter-field--keyword">
            <label for="migration-history-code">上架号或病案号</label>
            <el-input id="migration-history-code" v-model="code" maxlength="64" clearable aria-label="上架号或病案号" />
          </div>
          <div class="mrr-filter-field mrr-filter-field--code">
            <label for="migration-history-status">病案迁移状态</label>
            <el-select id="migration-history-status" v-model="status" class="mrr-single-select" clearable aria-label="病案迁移状态" placeholder="全部状态">
              <el-option v-for="state in ['completed', 'partial', 'failed', 'running', 'paused', 'cancelled', 'interrupted']" :key="state" :label="migrationStatusMeta(state).label" :value="state" />
            </el-select>
          </div>
          <template #actions>
            <MrrFilterActionButton action="search" feedback="request" native-type="submit" :pending="busy" :disabled="busy">
              查询
            </MrrFilterActionButton>
            <MrrFilterActionButton action="reset" feedback="request" native-type="button" @click="reset">
              重置
            </MrrFilterActionButton>
          </template>
        </MrrFilterBar>
      </form>
    </template>
    <el-table v-loading="busy" :data="rows" stripe empty-text="暂无自动迁移记录">
      <el-table-column label="上架号" min-width="130">
        <template #default="{ row }">
          <el-button link type="primary" @click="show(row as MigrationArchiveRecord)">
            {{ row.sjh }}
          </el-button>
        </template>
      </el-table-column>
      <el-table-column prop="bah" label="病案号" min-width="120" />
      <el-table-column label="状态" min-width="120" class-name="mrr-table-status-column">
        <template #default="{ row }">
          <MrrStatusTag v-bind="migrationStatusTag(row.status)" />
        </template>
      </el-table-column>
      <el-table-column label="图片" min-width="110">
        <template #default="{ row }">
          {{ num(row.migratedCount) }} / {{ num(row.totalCount) }}
        </template>
      </el-table-column>
      <el-table-column label="开始时间" min-width="178">
        <template #default="{ row }">
          {{ formatDate(row.startedAt) }}
        </template>
      </el-table-column>
      <el-table-column label="处理结束" min-width="178">
        <template #default="{ row }">
          {{ formatDate(row.endedAt) }}
        </template>
      </el-table-column>
      <el-table-column label="完整迁移时间" min-width="178">
        <template #default="{ row }">
          {{ formatDate(row.completedAt) }}
        </template>
      </el-table-column>
      <el-table-column label="历时" min-width="92">
        <template #default="{ row }">
          {{ elapsed(row as MigrationArchiveRecord) }}
        </template>
      </el-table-column>
      <el-table-column label="处理轮次" min-width="110">
        <template #default="{ row }">
          {{ row.retryRound ? `重试 ${row.retryRound}` : '首次处理' }}
        </template>
      </el-table-column>
      <el-table-column label="任务" width="90">
        <template #default="{ row }">
          #{{ row.jobId }}
        </template>
      </el-table-column>
    </el-table>
    <template #pagination>
      <el-pagination v-model:current-page="page" v-model:page-size="size" v-page-size-label="'病案迁移历史'" :total="total" :page-sizes="[10, 20, 50]" :disabled="busy" layout="total, prev, pager, next, jumper, sizes" @current-change="load()" @size-change="load()" />
    </template>
  </MrrDataTablePanel>
  <MrrDrawer v-model="detailVisible" :footer="false" :destroy-on-close="false" title="病案迁移详情" size="460px">
    <el-descriptions v-if="detail" :column="1" direction="vertical" border class="mrr-detail-descriptions">
      <el-descriptions-item label="上架号">
        {{ detail.sjh }}
      </el-descriptions-item>
      <el-descriptions-item label="病案号">
        {{ detail.bah || '—' }}
      </el-descriptions-item>
      <el-descriptions-item label="所属任务">
        #{{ detail.jobId }}
      </el-descriptions-item>
      <el-descriptions-item label="处理轮次">
        {{ detail.retryRound ? `第 ${detail.retryRound} 轮重试` : '首次处理' }}
      </el-descriptions-item>
      <el-descriptions-item label="状态">
        {{ migrationStatusMeta(detail.status).label }}
      </el-descriptions-item>
      <el-descriptions-item label="图片进度">
        {{ num(detail.migratedCount) }} / {{ num(detail.totalCount) }} 张
      </el-descriptions-item>
      <el-descriptions-item label="开始前已迁移">
        {{ num(detail.initialMigratedCount) }} 张
      </el-descriptions-item>
      <el-descriptions-item label="本次处理 / 未成功尝试">
        {{ num(detail.processedImages) }} / {{ num(detail.failedImages) }} 张
      </el-descriptions-item>
      <el-descriptions-item label="成功处理数据量">
        {{ bytes(detail.migratedBytes) }}（含完整性核对后确认的已有对象，不等于网络流量）
      </el-descriptions-item>
      <el-descriptions-item label="开始时间">
        {{ formatDate(detail.startedAt) }}
      </el-descriptions-item>
      <el-descriptions-item label="处理结束时间">
        {{ formatDate(detail.endedAt) }}
      </el-descriptions-item>
      <el-descriptions-item label="完整迁移时间">
        {{ formatDate(detail.completedAt) }}
      </el-descriptions-item>
      <el-descriptions-item label="历时（含暂停）">
        {{ elapsed(detail) }}
      </el-descriptions-item>
      <el-descriptions-item label="最近更新">
        {{ formatDate(detail.updatedAt) }}
      </el-descriptions-item>
    </el-descriptions>
    <section v-if="detail" v-loading="issueBusy" class="archive-issue-section">
      <div class="archive-overview-title">
        <strong>当前未迁移图片</strong>
        <el-button link @click="loadIssues()">
          刷新
        </el-button>
      </div>
      <p class="archive-empty">
        按原任务图片 ID 快照查询当前状态；后续补传可能使此列表变化，不覆盖原始历史结果。
      </p>
      <el-alert v-if="issueError" title="暂时无法读取未迁移图片" type="warning" :closable="false" />
      <el-table :data="issues" size="small" empty-text="当前快照无未迁移图片">
        <el-table-column prop="scanId" label="Scan ID" width="100" />
        <el-table-column label="当前状态" min-width="110">
          <template #default="{ row }">
            {{ migrationStatusMeta(row.status || 'not_migrated').label }}
          </template>
        </el-table-column>
        <el-table-column label="错误 / 重试" min-width="160">
          <template #default="{ row }">
            <div :title="row.errorCode || undefined">
              {{ issueLabel(row.errorCode) }}
            </div><small>{{ formatDate(row.nextRetryAt) }}</small>
          </template>
        </el-table-column>
      </el-table>
      <el-button v-if="issueMore" :loading="issueBusy" @click="loadIssues(true)">
        加载更多
      </el-button>
    </section>
  </MrrDrawer>
</template>

<style scoped>
.archive-history-stats { display: grid; grid-template-columns: repeat(auto-fit, minmax(130px, 1fr)); gap: var(--mrr-space-3, 12px); margin-bottom: var(--mrr-space-4, 16px); }
.archive-history-stats > div { display: flex; flex-direction: column; gap: var(--mrr-space-1, 4px); padding: var(--mrr-space-3, 12px); border: 1px solid var(--el-border-color-lighter); border-radius: var(--mrr-radius-md); }
.archive-history-stats span { font-size: var(--mrr-font-size-xs, 12px); color: var(--el-text-color-secondary); }
.archive-history-stats strong { font-size: 20px; font-weight: 600; font-variant-numeric: tabular-nums; }
.archive-overview-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 280px), 1fr)); gap: var(--mrr-space-4, 16px); margin-bottom: var(--mrr-space-4, 16px); }
.archive-overview-section { display: grid; gap: var(--mrr-space-2, 8px); align-content: start; padding: var(--mrr-space-3, 12px); border: 1px solid var(--el-border-color-lighter); border-radius: var(--mrr-radius-md); }

.archive-overview-title,
.archive-candidate-row { display: flex; flex-wrap: wrap; gap: var(--mrr-space-2, 8px); align-items: center; justify-content: space-between; }

.archive-overview-title small,
.archive-candidate-row small,
.archive-empty,
.archive-trend small { font-size: var(--mrr-font-size-xs, 12px); color: var(--el-text-color-secondary); }
.archive-candidate-row { padding-block: var(--mrr-space-1, 4px); font-variant-numeric: tabular-nums; border-bottom: 1px solid var(--el-border-color-lighter); }
.archive-candidate-row:last-child { border: 0; }
.archive-empty { margin: 0; line-height: 1.6; }
.archive-trend { display: grid; grid-template-columns: repeat(7, minmax(0, 1fr)); gap: var(--mrr-space-2, 8px); padding-top: var(--mrr-space-2, 8px); }
.archive-trend-column { display: grid; gap: var(--mrr-space-1, 4px); justify-items: center; font-variant-numeric: tabular-nums; }
.archive-trend-track { display: flex; align-items: flex-end; width: 60%; max-width: 26px; height: 84px; overflow: hidden; background: var(--el-fill-color-light); border-radius: var(--mrr-radius-sm); }
.archive-trend-bar { width: 100%; background: var(--el-color-primary); border-radius: var(--mrr-radius-sm); }
.archive-issue-section { display: grid; gap: var(--mrr-space-3, 12px); margin-top: var(--mrr-space-4, 16px); }
</style>
