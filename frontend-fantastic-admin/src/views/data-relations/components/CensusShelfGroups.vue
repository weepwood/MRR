<script setup lang="ts">
import type { CensusObservation, CensusShelfGroup, CensusShelfGroups } from '@/api/modules/census'
import { getCensusShelfGroups, getCensusShelfIssues } from '@/api/modules/census'
import AppError from '@/components/AppError/index.vue'
import MrrCursorPagination from '@/components/MrrCursorPagination/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import { formatDateTime } from '@/utils/display-format'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { censusLabel, censusTone } from './census-labels'

const props = defineProps<{ jobId: string, canLocate: boolean }>()
const emit = defineEmits<{ denied: [], locate: [shelf: string], review: [scan: number] }>()
const result = ref<CensusShelfGroups>()
const selected = ref<CensusShelfGroup>()
const issues = ref<CensusObservation[]>([])
const groupBusy = ref(false)
const issueBusy = ref(false)
const groupError = ref(false)
const issueError = ref(false)
const groupPage = ref(1)
const issuePage = ref(1)
const groupCursors = ref<(string | undefined)[]>([undefined])
const issueCursors = ref<(string | undefined)[]>([undefined])
let groupRequest: AbortController | undefined
let issueRequest: AbortController | undefined
function clearIssues() {
  issueRequest?.abort()
  selected.value = undefined
  issues.value = []
  issuePage.value = 1
  issueCursors.value = [undefined]
  issueBusy.value = false
  issueError.value = false
}
async function loadGroups(page = 1) {
  groupRequest?.abort()
  clearIssues()
  const controller = new AbortController()
  groupRequest = controller
  groupBusy.value = true
  groupError.value = false
  result.value = undefined
  try {
    const data = (await getCensusShelfGroups(props.jobId, groupCursors.value[page - 1], controller.signal)).data
    if (controller.signal.aborted) { return }
    if (!data) { throw new Error('缺少归集结果') }
    result.value = data
    groupPage.value = page
    groupCursors.value = [...groupCursors.value.slice(0, page), ...(data.page.nextCursor ? [data.page.nextCursor] : [])]
  }
  catch (error) {
    if (controller.signal.aborted) { return }
    if (isSessionAccessDenied(error)) { emit('denied') }
    else { groupError.value = true }
  }
  finally { if (!controller.signal.aborted) { groupBusy.value = false } }
}
async function loadIssues(page = 1) {
  const group = selected.value
  if (!group) { return }
  issueRequest?.abort()
  const controller = new AbortController()
  issueRequest = controller
  issueBusy.value = true
  issueError.value = false
  issues.value = []
  try {
    const data = (await getCensusShelfIssues(props.jobId, group.observed_shelf, issueCursors.value[page - 1], controller.signal)).data
    if (controller.signal.aborted) { return }
    if (!data) { throw new Error('缺少异常明细') }
    issues.value = data.rows
    issuePage.value = page
    issueCursors.value = [...issueCursors.value.slice(0, page), ...(data.nextCursor ? [data.nextCursor] : [])]
  }
  catch (error) {
    if (controller.signal.aborted) { return }
    if (isSessionAccessDenied(error)) { emit('denied') }
    else { issueError.value = true }
  }
  finally { if (!controller.signal.aborted) { issueBusy.value = false } }
}
function selectGroup(group: CensusShelfGroup) {
  clearIssues()
  selected.value = group
  void loadIssues()
}
onMounted(() => { void loadGroups() })
onBeforeUnmount(() => { groupRequest?.abort(); issueRequest?.abort() })
</script>

<template>
  <div class="shelf-groups">
    <el-alert title="按异常发生时影像的有效上架号归集，不代表病案已确认或已关联。无法确定编号的异常单独保留。" type="info" :closable="false" />
    <AppError v-if="groupError" message="归集结果读取失败，不能视为没有异常" @retry="loadGroups(groupPage)" />
    <div v-else v-loading="groupBusy" class="shelf-groups">
      <div v-if="result" class="shelf-group-metrics">
        <MrrMetricCard icon="i-lucide:layers" label="已按编号归集" :value="result.attributed.toLocaleString('zh-CN')" note="异常影像条数" />
        <MrrMetricCard icon="i-lucide:circle-help" label="无法安全归集" :value="result.unresolved.toLocaleString('zh-CN')" tone="warning" note="保留独立异常明细" />
        <MrrMetricCard icon="i-lucide:history" label="历史未归集" :value="result.unclassified.toLocaleString('zh-CN')" note="旧任务缺少归集证据" />
      </div>
      <el-alert v-if="result && (!result.jobComplete || result.unclassified > 0)" title="归集范围尚未完整覆盖，不可据此判断全部病案异常。" type="warning" :closable="false" />
      <el-table :data="result?.page.rows ?? []" row-key="observed_shelf" empty-text="当前暂无已归集异常">
        <el-table-column label="观测上架号" min-width="180">
          <template #default="{ row }">
            {{ row.observed_shelf === '0' ? '无法安全归集' : row.observed_shelf }}
          </template>
        </el-table-column>
        <el-table-column prop="observed_count" label="异常影像" min-width="110" />
        <el-table-column prop="unlinked_count" label="未关联" min-width="100" />
        <el-table-column prop="no_candidate_count" label="无主档候选" min-width="130" />
        <el-table-column label="操作" min-width="170">
          <template #default="{ row }">
            <el-button link type="primary" @click="selectGroup(row as CensusShelfGroup)">
              异常明细
            </el-button>
            <el-button v-if="row.observed_shelf !== '0'" link type="primary" :disabled="!canLocate" @click="emit('locate', row.observed_shelf)">
              定位病案
            </el-button>
          </template>
        </el-table-column>
      </el-table>
      <MrrCursorPagination :page="groupPage" :max-reachable-page="groupCursors.length" :loading="groupBusy" :can-previous="groupPage > 1" :can-next="groupCursors.length > groupPage" @jump="loadGroups($event)">
        <template #summary>
          本页 {{ result?.page.rows.length ?? 0 }} 个归集组
        </template>
      </MrrCursorPagination>
    </div>
    <template v-if="selected">
      <h3>{{ selected.observed_shelf === '0' ? '无法安全归集 · 异常明细' : `上架号 ${selected.observed_shelf} · 异常明细` }}</h3>
      <AppError v-if="issueError" message="异常明细读取失败" @retry="loadIssues(issuePage)" />
      <template v-else>
        <el-table v-loading="issueBusy" :data="issues" row-key="scan_id" empty-text="当前暂无异常明细">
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
              <el-button link type="primary" :disabled="issueBusy" @click="emit('review', row.scan_id)">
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
        <MrrCursorPagination :page="issuePage" :max-reachable-page="issueCursors.length" :loading="issueBusy" :can-previous="issuePage > 1" :can-next="issueCursors.length > issuePage" @jump="loadIssues($event)">
          <template #summary>
            本页 {{ issues.length }} 条异常
          </template>
        </MrrCursorPagination>
      </template>
    </template>
  </div>
</template>

<style scoped>
.shelf-groups {
  display: grid;
  gap: var(--mrr-space-3);
  min-width: 0;
}

.shelf-group-metrics {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
  gap: var(--mrr-space-3);
}
</style>
