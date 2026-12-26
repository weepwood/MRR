<script setup lang="ts">
import type { AccessLogPartitionStatus } from '@/api/modules/operations'
import { computed, onActivated, onBeforeUnmount, onDeactivated, onMounted, ref } from 'vue'
import { getAccessLogPartitionStatus } from '@/api/modules/operations'
import MrrSectionCard from '@/components/MrrSectionCard/index.vue'
import { formatDateTime } from '@/utils/display-format'
import { isSessionAccessDenied } from '@/utils/session-access-denied'

defineProps<{ mode?: 'direct' | 'gateway', modeStale: boolean }>()

const partition = ref<AccessLogPartitionStatus>()
const loading = ref(false)
const failed = ref(false)
const fetchedAt = ref('')
const phaseLabels = { COPYING: '复制中', READY: '等待切换', CUTOVER: '已切换', ABORTED: '已放弃' }

const retentionKnown = computed(() => {
  const days = partition.value?.retentionDays
  return typeof partition.value?.retentionEnabled === 'boolean' && typeof days === 'number' && Number.isSafeInteger(days) && days > 0
})

function validId(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0
}

// The initial copy target stays fixed. New writes may advance the source even after READY.
const progressUnknown = computed(() => {
  const snapshot = partition.value
  if (!snapshot || (snapshot.phase !== 'COPYING' && snapshot.phase !== 'READY')) { return false }
  const { copyLag, copyCursorId, copyTargetId, sourceMaxId } = snapshot
  if (!validId(copyLag)) { return true }
  if (copyCursorId === undefined && sourceMaxId === undefined && copyTargetId === undefined) { return false }
  if (!validId(copyCursorId) || !validId(sourceMaxId) || copyLag !== Math.max(0, sourceMaxId - copyCursorId)) { return true }
  if (copyTargetId == null) { return snapshot.phase === 'READY' }
  return !validId(copyTargetId) || (snapshot.phase === 'READY') !== (copyCursorId >= copyTargetId)
})

function checkedCapacity(snapshot: AccessLogPartitionStatus) {
  const { totalBytes: total, ordinaryBytes: ordinary, partitionBytes: parts, indexBytes: indexes } = snapshot
  if ([total, ordinary, parts, indexes].some(value => value != null && (!Number.isSafeInteger(value) || value < 0))
    || (total != null && ((indexes != null && indexes > total) || (ordinary != null && ordinary > total)
      || (parts != null && parts > total) || (ordinary != null && parts != null && ordinary + parts !== total)))) {
    return { ...snapshot, totalBytes: null, ordinaryBytes: null, partitionBytes: null, indexBytes: null }
  }
  return snapshot
}

function count(value?: number | null) {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0
    ? new Intl.NumberFormat('zh-CN').format(value)
    : '未知'
}

function capacity(bytes?: number | null) {
  if (typeof bytes !== 'number' || !Number.isSafeInteger(bytes) || bytes < 0) { return '未知' }
  const units = ['B', 'KiB', 'MiB', 'GiB', 'TiB', 'PiB']
  let value = bytes
  let unit = 0
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024
    unit++
  }
  return `${new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 2 }).format(value)} ${units[unit]}`
}

function state(value: boolean | null | undefined, yes: string, no: string) {
  return value === true ? yes : value === false ? no : '未知'
}

let active = true
let generation = 0
function clearSnapshot() {
  active = false
  generation++
  loading.value = false
  partition.value = undefined
  fetchedAt.value = ''
  failed.value = false
}

async function refresh() {
  if (!active || loading.value) { return }
  const version = ++generation
  loading.value = true
  try {
    const snapshot = await getAccessLogPartitionStatus()
    if (version !== generation) { return }
    if (!snapshot?.phase || !Object.keys(phaseLabels).includes(snapshot.phase)) { throw new Error('分区状态缺失') }
    partition.value = checkedCapacity(snapshot)
    fetchedAt.value = new Date().toISOString()
    failed.value = false
  }
  catch (error) {
    if (version !== generation) { return }
    if (isSessionAccessDenied(error)) {
      partition.value = undefined
      fetchedAt.value = ''
    }
    failed.value = true
  }
  finally {
    if (version === generation) { loading.value = false }
  }
}

onMounted(refresh)
onDeactivated(clearSnapshot)
onBeforeUnmount(clearSnapshot)
onActivated(() => {
  if (active) { return }
  active = true
  void refresh()
})
</script>

<template>
  <MrrSectionCard
    class="delivery-status-card"
    title="影像下发与访问日志分区"
    description="只读查看迁移进度和日志表占用。总量已含索引，不含 WAL 和备份。"
  >
    <template #actions>
      <el-button text type="primary" :loading="loading" @click="refresh">
        刷新分区状态
      </el-button>
    </template>
    <el-descriptions :column="1" size="small">
      <el-descriptions-item :label="modeStale ? '上次下发模式' : '配置下发模式'">
        <el-tag :type="mode === 'gateway' ? 'success' : 'info'">
          {{ mode === 'gateway' ? '受控网关' : mode === 'direct' ? '直连' : '未知' }}
        </el-tag>
      </el-descriptions-item>
    </el-descriptions>
    <el-alert v-if="failed" :title="partition ? '刷新失败，以下为上次分区状态' : '未取得分区状态'" type="warning" :closable="false" show-icon />
    <AppLoading v-if="loading && !partition" type="text" :rows="3" />
    <dl v-if="partition" class="partition-facts">
      <div>
        <dt>迁移阶段</dt>
        <dd>{{ progressUnknown ? '复制进度待核对' : partition.phase ? phaseLabels[partition.phase] || '未知' : '未知' }}</dd>
      </div>
      <div>
        <dt>自动复制</dt>
        <dd>{{ state(partition.copyEnabled, '已开启', '已关闭') }}</dd>
      </div>
      <div>
        <dt>分区数量</dt>
        <dd>{{ count(partition.partitionCount) }}</dd>
      </div>
      <div>
        <dt>已复制行数</dt>
        <dd>{{ count(partition.rowsCopied) }}</dd>
      </div>
      <div>
        <dt>剩余 ID 跨度（非行数）</dt>
        <dd>{{ count(!progressUnknown && (partition.phase === 'READY' || partition.phase === 'COPYING') ? partition.copyLag : null) }}</dd>
      </div>
      <div>
        <dt>默认分区</dt>
        <dd><MrrStatusTag :tone="partition.defaultPartitionHasRows === true ? 'warning' : 'info'" :label="state(partition.defaultPartitionHasRows, '有数据', '无数据')" /></dd>
      </div>
      <div>
        <dt>日志总占用</dt>
        <dd>{{ capacity(partition.totalBytes) }}</dd>
      </div>
      <div>
        <dt>{{ partition.phase === 'CUTOVER' ? '回退旧表占用' : '普通表占用' }}</dt>
        <dd>{{ capacity(partition.ordinaryBytes) }}</dd>
      </div>
      <div>
        <dt>分区占用（含默认分区）</dt>
        <dd>{{ capacity(partition.partitionBytes) }}</dd>
      </div>
      <div>
        <dt>其中索引占用</dt>
        <dd>{{ capacity(partition.indexBytes) }}</dd>
      </div>
      <div>
        <dt>切换后旧表</dt>
        <dd>{{ state(partition.legacyTablePresent, '仍保留', '不存在') }}</dd>
      </div>
      <div>
        <dt>自动清理</dt>
        <dd>{{ retentionKnown ? state(partition.retentionEnabled, '已开启', '已关闭') : '未知' }}</dd>
      </div>
      <div>
        <dt>配置保留期</dt>
        <dd>{{ retentionKnown ? `${partition.retentionDays} 天` : '未知' }}</dd>
      </div>
      <div>
        <dt>状态获取时间</dt>
        <dd>{{ fetchedAt ? formatDateTime(fetchedAt) : '未知' }}</dd>
      </div>
      <div>
        <dt>迁移状态更新时间</dt>
        <dd>{{ partition.updatedAt ? formatDateTime(partition.updatedAt) : '未知' }}</dd>
      </div>
    </dl>
    <p v-if="partition" class="mrr-muted-text">
      <strong v-if="progressUnknown">请核对数据库检查点和对账结果，勿重置游标。</strong>
      <strong v-if="!retentionKnown">留存策略未确认。</strong>
      关闭自动清理后仍可能手动清理。清理或移除分区前，请核对工单请求号、事件编号、审计保全和备份恢复结果。导出仅覆盖当次过期快照，无法补齐缺失的请求号和人工原因。
    </p>
  </MrrSectionCard>
</template>

<style scoped>
.partition-facts {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 280px), 1fr));
  gap: 0 var(--mrr-space-5);
  margin: var(--mrr-space-2) 0 0;
  font-size: var(--mrr-font-size-sm);
}

.partition-facts > div {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: space-between;
  padding-block: var(--mrr-space-3);
  border-top: 1px solid var(--mrr-border);
}

.partition-facts dt {
  color: var(--el-text-color-secondary);
}

.partition-facts dd {
  margin: 0;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
</style>
