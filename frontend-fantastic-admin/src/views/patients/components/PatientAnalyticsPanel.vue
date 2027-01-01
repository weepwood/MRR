<script setup lang="ts">
import type {
  PatientAnalyticsSummary,
  PatientMultiRecordGroup,
  PatientRecord,
} from '@/api/modules/patients'
import { computed, nextTick, onMounted, ref, toRef, useId, watch } from 'vue'
import {
  getMissingIdCardPatients,
  getPatientAnalyticsSummary,
  getPatientMultiRecordGroups,
} from '@/api/modules/patients'
import { requirePageResult } from '@/api/page-result'
import AppEmpty from '@/components/AppEmpty/index.vue'
import { focusRetryResult } from '@/components/AppError/focus'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrDataTablePanel from '@/components/MrrDataTablePanel/index.vue'
import TablePagination from '@/components/MrrDataTablePanel/TablePagination.vue'
import MrrFilterBar from '@/components/MrrFilterBar/index.vue'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrSummaryDialog from '@/components/MrrSummaryDialog/index.vue'

import { useCrudList } from '@/composables/useCrudList'
import { useLatestQuery } from '@/composables/useLatestQuery'
import { useUserStore } from '@/store/modules/user'
import useAuth from '@/utils/composables/useAuth'
import { isObservedCount } from '@/utils/display-format'
import { requiresSjhForBah, toMedicalRecordCodeSearchTerm } from '@/utils/medical-record-code'
import { tableSequenceColumn } from '@/utils/table-sequence'
import AdmissionDateCell from './AdmissionDateCell.vue'

const props = withDefaults(defineProps<{
  heading: { title: string, description: string }
  refreshKey?: number
  activeTab?: 'patients' | 'missing' | 'multi'
}>(), {
  refreshKey: 0,
  activeTab: 'patients',
})

const emit = defineEmits<{
  'update:labels': [labels: { missing: string, multi: string }]
}>()

const currentYear = new Date().getFullYear()

const summaryRegion = ref<InstanceType<typeof MrrSummaryDialog>>()
const summaryFailure = ref<InstanceType<typeof AppError>>()
const detailRegion = ref<HTMLElement>()
const detailFailure = ref<InstanceType<typeof AppError>>()
const summaryError = ref('')
const summary = ref<PatientAnalyticsSummary>()

const userStore = useUserStore()
const { auth } = useAuth()
const allowed = () => userStore.isSessionVerified && auth('record:read')
const session = { key: () => String(userStore.sessionEpoch), allowed }
const missingError = ref('')
const multiError = ref('')

const {
  list: missingRecords,
  loading: missingLoading,
  total: missingTotal,
  pageNum: missingPage,
  pageSize: missingSize,
  loadedRowOffset: missingRowOffset,
  loadData: loadMissingRecords,
  handlePageChange: handleMissingPageChange,
  handleSizeChange: handleMissingSizeChange,
} = useCrudList<PatientRecord, Record<string, never>>({
  defaultQuery: {},
  defaultPageSize: 10,
  immediate: false,
  session: { ...session, onReset: () => { missingError.value = '' } },
  fetchApi: async (params, { isCurrent, signal }) => {
    if (isCurrent()) { missingError.value = '' }
    try {
      const { data } = await getMissingIdCardPatients(params, signal)
      return requirePageResult(data, '缺证记录')
    }
    catch (error: unknown) {
      if (isCurrent()) { missingError.value = error instanceof Error ? error.message : '缺少身份证号病案加载失败' }
      return { list: [], total: 0, page: params.page, size: params.size }
    }
  },
})

const {
  list: multiGroups,
  loading: multiLoading,
  total: multiTotal,
  pageNum: multiPage,
  pageSize: multiSize,
  loadedRowOffset: multiRowOffset,
  query: multiQuery,
  loadData: loadMultiGroups,
  handleSearch: searchMultiGroups,
  handlePageChange: handleMultiPageChange,
  handleSizeChange: handleMultiSizeChange,
} = useCrudList<PatientMultiRecordGroup, { includeSuspected: boolean }>({
  defaultQuery: { includeSuspected: true },
  defaultPageSize: 10,
  immediate: false,
  session: { ...session, onReset: () => { multiError.value = '' } },
  fetchApi: async (params, { isCurrent, signal }) => {
    if (isCurrent()) { multiError.value = '' }
    try {
      const { data } = await getPatientMultiRecordGroups(params, signal)
      return requirePageResult(data, '多病案分组')
    }
    catch (error: unknown) {
      if (isCurrent()) { multiError.value = error instanceof Error ? error.message : '多病案分组加载失败' }
      return { list: [], total: 0, page: params.page, size: params.size }
    }
  },
})
const includeSuspected = toRef(multiQuery, 'includeSuspected')
// 等 useCrudList 接受当前请求、真正写入列表后再切换口径，避免短暂露出旧分组。
const loadedIncludeSuspected = ref<boolean>()
watch(multiGroups, (rows) => {
  loadedIncludeSuspected.value = rows.length ? includeSuspected.value : undefined
}, { flush: 'sync' })
const replacingGroups = computed(() => multiLoading.value && (!multiGroups.value.length || loadedIncludeSuspected.value !== includeSuspected.value))
const multiExplanationId = useId()
// 视图切换位于页头右上角，计数标签随统计与列表结果同步给父级页签。
const missingTabLabel = computed(() => {
  const showListTotal = props.activeTab === 'missing' && !missingLoading.value
  const total = showListTotal ? (missingError.value ? '—' : missingTotal.value) : summary.value?.missingIdCardRecords
  return `身份证为空记录（${total ?? '—'}）`
})
const multiTabLabel = computed(() => {
  const counts = summary.value
  const fromSummary = counts
    ? counts.confirmedMultiRecordGroups + (includeSuspected.value ? counts.suspectedMultiRecordGroups : 0)
    : '—'
  const showListTotal = props.activeTab === 'multi' && !multiLoading.value
  const total = showListTotal ? (multiError.value ? '—' : multiTotal.value) : fromSummary
  return `多病案号分组（${total}）`
})
watch([missingTabLabel, multiTabLabel], () => {
  emit('update:labels', { missing: missingTabLabel.value, multi: multiTabLabel.value })
}, { immediate: true })

// The statistics response only carries BAH, not a verified encounter selector.
function canOpenArchiveByBah(bah: unknown) {
  return /^[1-9]\d*$/.test(toMedicalRecordCodeSearchTerm(bah)) && !requiresSjhForBah(bah)
}

const summaryQuery = useLatestQuery(allowed)
const summaryLoading = summaryQuery.loading
watch([session.key, allowed], () => {
  summaryQuery.cancel()
  summary.value = undefined
  summaryError.value = ''
}, { flush: 'sync' })

function loadSummary() {
  return summaryQuery.run(
    ({ signal }) => {
      summaryError.value = ''
      return getPatientAnalyticsSummary(currentYear, signal)
    },
    ({ data }) => {
      if (!data || ![data.totalRecords, data.totalArchives, data.yearArchives, data.missingIdCardRecords, data.confirmedMultiRecordGroups, data.suspectedMultiRecordGroups].every(isObservedCount)) {
        throw new TypeError('未取得有效患者概况')
      }
      summary.value = data
    },
    {
      onError(error) {
        summary.value = undefined
        summaryError.value = error instanceof Error ? error.message : '患者统计加载失败'
      },
    },
  )
}

async function retrySummary() {
  await loadSummary()
  await nextTick()
  if (!allowed() || summaryLoading.value) { return }
  focusRetryResult(summaryRegion.value?.trigger, summaryFailure.value)
}

async function retryDetail() {
  const tab = props.activeTab
  if (tab === 'patients') { return }
  await (tab === 'missing' ? loadMissingRecords() : loadMultiGroups())
  await nextTick()
  if (!allowed() || props.activeTab !== tab || (tab === 'missing' ? missingLoading.value : multiLoading.value)) { return }
  focusRetryResult(detailRegion.value, detailFailure.value)
}

// 概览已包含两组总数，只有可见页签需要分页明细。
function loadVisibleDetails() {
  if (props.activeTab === 'missing') { void loadMissingRecords() }
  if (props.activeTab === 'multi') { void loadMultiGroups() }
}

watch(includeSuspected, () => { void searchMultiGroups() })
watch(() => props.refreshKey, loadSummary)
watch([() => props.activeTab, () => props.refreshKey], loadVisibleDetails)
onMounted(() => {
  void loadSummary()
  loadVisibleDetails()
})
</script>

<template>
  <section class="analytics-panel">
    <MrrPageHeader v-bind="props.heading">
      <template #actions>
        <slot name="switch" />
      </template>
      <template #badge>
        <MrrSummaryDialog
          ref="summaryRegion" title="患者数据概览" description="统计全部患者记录，不受当前列表筛选影响。"
          :busy="summaryLoading" :message="summaryError ? '患者统计不可用，请关闭后重试。' : ''"
        >
          <template v-if="summary">
            <MrrMetricCard icon="i-lucide:users-round" label="患者数据行" :value="summary.totalRecords" />
            <MrrMetricCard icon="i-lucide:folders" label="历史不同病案号" :value="summary.totalArchives" tone="teal" />
            <MrrMetricCard
              icon="i-lucide:calendar-days" tone="green" :label="`${summary.year ?? currentYear} 年不同病案号`"
              :value="summary.yearArchives" note="优先入院日期，缺失时取入院时间中的日期。按病案号计，非住院份数"
            />
            <MrrMetricCard icon="i-lucide:id-card" label="身份证号为空" :value="summary.missingIdCardRecords" tone="amber" />
            <MrrMetricCard icon="i-lucide:files" tone="violet" label="同证件多病案号组" :value="summary.confirmedMultiRecordGroups" note="同一身份证号对应多个病案号。" />
            <MrrMetricCard icon="i-lucide:search" label="仅姓名相同的疑似组" :value="summary.suspectedMultiRecordGroups" tone="slate" />
          </template>
          <template #note>
            病案号数与住院次数不同。仅姓名相同的疑似组需人工核对，不能据此确认患者身份。
          </template>
        </MrrSummaryDialog>
      </template>
    </MrrPageHeader>
    <AppError v-if="summaryError" ref="summaryFailure" size="compact" :message="summaryError" retry-text="重试加载患者概况" @retry="retrySummary" />

    <div
      v-show="props.activeTab === 'patients'"
      class="detail-pane"
      role="region"
      aria-label="患者表格"
    >
      <slot name="patients" />
    </div>

    <div
      v-if="props.activeTab === 'missing'"
      ref="detailRegion"
      tabindex="-1"
      class="detail-pane mrr-focus-surface"
      role="region"
      :aria-label="missingTabLabel"
    >
      <MrrDataTablePanel title="缺少身份证号的患者记录" :loading="missingLoading" :result-key="missingRecords">
        <template #title-suffix>
          <MrrInfoTip label="查看身份证号为空说明" content="需要补录或人工核对" />
        </template>
        <AppLoading v-if="missingLoading && !missingRecords.length" type="table" :rows="5" />
        <AppError v-else-if="missingError" ref="detailFailure" :message="missingError" @retry="retryDetail" />
        <AppEmpty v-else-if="!missingRecords.length" description="暂无缺少身份证号的患者记录" />
        <el-table v-else :data="missingRecords" stripe>
          <el-table-column v-bind="tableSequenceColumn(missingRowOffset, missingRecords.length)" />
          <el-table-column prop="bah" label="病案号" min-width="140">
            <template #default="{ row }">
              <router-link
                v-if="canOpenArchiveByBah(row.bah)"
                :to="{ path: '/archive', query: { bah: row.bah, from: 'patients' } }"
                target="_blank"
                class="record-link"
              >
                {{ row.bah }}
              </router-link>
              <span v-else :title="row.bah ? '仅凭此编号不能定位唯一病案，需核对上架号' : undefined">{{ row.bah || '—' }}</span>
            </template>
          </el-table-column>
          <el-table-column prop="name" label="姓名" min-width="100" />
          <el-table-column prop="ruyuan" label="入院日期" min-width="168">
            <template #default="{ row }">
              <AdmissionDateCell :date="row.ruyuan" :time="row.admissiontime" />
            </template>
          </el-table-column>
          <el-table-column prop="admissiontime" label="入院时间" min-width="170" />
          <el-table-column prop="department" label="科室" min-width="140" show-overflow-tooltip />
          <el-table-column prop="bingqu" label="病区" min-width="130" show-overflow-tooltip />
          <el-table-column prop="chuangwei" label="床位" min-width="100" />
        </el-table>
        <template v-if="!missingError && missingTotal > 0" #pagination>
          <TablePagination
            label="缺少身份证号的患者记录" :page="missingPage" :size="missingSize" :total="missingTotal"
            @page-change="handleMissingPageChange" @size-change="handleMissingSizeChange"
          />
        </template>
      </MrrDataTablePanel>
    </div>

    <div
      v-else-if="props.activeTab === 'multi'"
      ref="detailRegion"
      tabindex="-1"
      class="detail-pane mrr-focus-surface"
      role="region"
      :aria-label="multiTabLabel"
    >
      <MrrDataTablePanel title="多病案号分组" :loading="multiLoading" :result-key="multiGroups">
        <template #filters>
          <MrrFilterBar embedded :focus-ring="false" class="multi-filter" role="group" aria-label="多病案识别依据" :aria-describedby="multiExplanationId">
            <el-switch v-model="includeSuspected" class="mrr-filter-field--option" aria-label="包含仅姓名相同的疑似分组" active-text="包含仅姓名相同的疑似分组" />
            <span :id="multiExplanationId" class="mrr-filter-field--option multi-filter__hint">按病案号原文区分，数量不代表住院次数。身份证号相同仍需核实，仅姓名相同可能是同名患者，需要人工核对。</span>
          </MrrFilterBar>
        </template>
        <AppLoading v-if="replacingGroups" type="table" :rows="5" />
        <AppError v-else-if="multiError" ref="detailFailure" :message="multiError" @retry="retryDetail" />
        <AppEmpty v-else-if="!multiGroups.length" :description="includeSuspected ? '暂无多病案号分组' : '暂无身份证号一致的多病案号分组'" />
        <el-table v-else :data="multiGroups" stripe>
          <el-table-column v-bind="tableSequenceColumn(multiRowOffset, multiGroups.length)" />
          <el-table-column label="识别依据" width="130" class-name="mrr-table-status-column">
            <template #default="{ row }">
              <el-tag :type="row.matchType === 'IDCARD' ? 'success' : 'warning'">
                {{ row.matchType === 'IDCARD' ? '身份证一致' : '仅姓名相同' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="patientName" label="患者姓名" min-width="140" show-overflow-tooltip />
          <el-table-column prop="maskedIdCard" label="身份证号" min-width="190">
            <template #default="{ row }">
              {{ row.maskedIdCard || '—' }}
            </template>
          </el-table-column>
          <el-table-column prop="archiveCount" label="不同病案号数" width="126" />
          <el-table-column label="病案号" min-width="280">
            <template #default="{ row }">
              <div class="archive-tags">
                <template v-for="archiveNumber in row.archiveNumbers" :key="archiveNumber">
                  <router-link
                    v-if="canOpenArchiveByBah(archiveNumber)"
                    :to="{ path: '/archive', query: { bah: archiveNumber, from: 'patients' } }"
                    target="_blank"
                    class="record-link"
                  >
                    {{ archiveNumber }}
                  </router-link>
                  <span v-else title="仅凭此编号不能定位唯一病案，需核对上架号">{{ archiveNumber }}</span>
                </template>
              </div>
            </template>
          </el-table-column>
          <el-table-column label="入院日期范围" min-width="210">
            <template #default="{ row }">
              {{ row.firstAdmissionDate || '—' }} ～ {{ row.lastAdmissionDate || '—' }}
            </template>
          </el-table-column>
        </el-table>
        <template v-if="!multiError && multiTotal > 0 && !replacingGroups" #pagination>
          <TablePagination
            label="多病案号分组" :page="multiPage" :size="multiSize" :total="multiTotal"
            @page-change="handleMultiPageChange" @size-change="handleMultiSizeChange"
          />
        </template>
      </MrrDataTablePanel>
    </div>
  </section>
</template>

<style scoped>
.analytics-panel {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-4);
}

/* 视图切换在页头右上角；切换显示时重放与分段控件一致的淡入。 */
.detail-pane {
  min-width: 0;
  animation: mrr-segmented-pane-enter var(--mrr-motion-move) var(--mrr-ease-out) backwards;
}

.multi-filter__hint {
  font-size: var(--mrr-font-size-xs);
  line-height: 1.5;
  color: var(--mrr-muted-foreground);
  overflow-wrap: anywhere;
}

.multi-filter :deep(.el-switch__label) {
  min-width: 0;
  height: auto;
  color: var(--mrr-card-foreground);
  white-space: normal;
}

.record-link {
  color: var(--mrr-navigation-active-foreground);
  text-decoration: underline;
  text-underline-offset: 2px;
}

.archive-tags {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2) 12px;
}
</style>
