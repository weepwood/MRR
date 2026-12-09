<script setup lang="ts">
import type {
  PatientAnalyticsSummary,
  PatientMultiRecordGroup,
  PatientRecord,
} from '@/api/modules/patients'
import { onMounted, onScopeDispose, ref, toRef, useId, watch } from 'vue'
import {
  getMissingIdCardPatients,
  getPatientAnalyticsSummary,
  getPatientMultiRecordGroups,
} from '@/api/modules/patients'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import MrrDataTablePanel from '@/components/MrrDataTablePanel/index.vue'
import MrrFilterBar from '@/components/MrrFilterBar/index.vue'

import { useCrudList } from '@/composables/useCrudList'
import { useUserStore } from '@/store/modules/user'
import useAuth from '@/utils/composables/useAuth'
import { requiresSjhForBah, toMedicalRecordCodeSearchTerm } from '@/utils/medical-record-code'
import { handleContentTabKey } from '@/utils/segmented-tabs'
import { tableSequenceColumn } from '@/utils/table-sequence'

const props = withDefaults(defineProps<{
  refreshKey?: number
}>(), {
  refreshKey: 0,
})

const currentYear = new Date().getFullYear()

const summaryLoading = ref(false)
const summaryError = ref('')
const summary = ref<PatientAnalyticsSummary>()

const activeDetailTab = ref<'patients' | 'missing' | 'multi'>('patients')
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
  fetchApi: async (params, { isCurrent }) => {
    if (isCurrent()) { missingError.value = '' }
    try { return await getMissingIdCardPatients(params) }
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
  fetchApi: async (params, { isCurrent }) => {
    if (isCurrent()) { multiError.value = '' }
    try { return await getPatientMultiRecordGroups(params) }
    catch (error: unknown) {
      if (isCurrent()) { multiError.value = error instanceof Error ? error.message : '多病案分组加载失败' }
      return { list: [], total: 0, page: params.page, size: params.size }
    }
  },
})
const includeSuspected = toRef(multiQuery, 'includeSuspected')
const multiExplanationId = useId()

// The statistics response only carries BAH, not a verified encounter selector.
function canOpenArchiveByBah(bah: unknown) {
  return /^[1-9]\d*$/.test(toMedicalRecordCodeSearchTerm(bah)) && !requiresSjhForBah(bah)
}

let summaryGeneration = 0
let disposed = false
watch([session.key, allowed], () => {
  summaryGeneration++
  summary.value = undefined
  summaryError.value = ''
  summaryLoading.value = false
}, { flush: 'sync' })
onScopeDispose(() => {
  disposed = true
  summaryGeneration++
  summaryLoading.value = false
})

async function loadSummary() {
  if (disposed || !allowed()) { return }
  const token = ++summaryGeneration
  const isCurrent = () => !disposed && token === summaryGeneration && allowed()
  summaryLoading.value = true
  summaryError.value = ''
  try {
    const response = await getPatientAnalyticsSummary(currentYear)
    if (isCurrent()) { summary.value = response.data }
  }
  catch (error: unknown) {
    if (isCurrent()) {
      summary.value = undefined
      summaryError.value = error instanceof Error ? error.message : '患者统计加载失败'
    }
  }
  finally {
    if (isCurrent()) { summaryLoading.value = false }
  }
}

function reloadAll() {
  void loadSummary()
  void loadMissingRecords()
  void loadMultiGroups()
}

watch(includeSuspected, () => { void searchMultiGroups() })
watch(() => props.refreshKey, reloadAll)
onMounted(reloadAll)
</script>

<template>
  <section class="analytics-panel">
    <el-alert
      v-if="summaryError"
      :title="summaryError"
      type="error"
      show-icon
      :closable="false"
    />

    <AppLoading v-else-if="summaryLoading && !summary" type="stats" />
    <section v-if="summary" v-loading="summaryLoading" class="mrr-metric-grid mrr-metric-grid--four mrr-metric-grid--dense mrr-metric-grid--mobile-compact" aria-label="患者数据概况">
      <MrrMetricCard
        icon="i-lucide:users-round"
        label="患者数据行"
        :value="summary.totalRecords"
        :note="`不同病案号 ${summary.totalArchives} 个（历史口径）`"
      />
      <MrrMetricCard
        icon="i-lucide:calendar-days"
        :label="`${summary.year} 年不同病案号`"
        :value="summary.yearArchives"
        note="按入院日期统计 BAH，非住院份数"
      />
      <MrrMetricCard
        icon="i-lucide:id-card"
        label="身份证号为空"
        tone="warning"
        :value-tone="summary.missingIdCardRecords ? 'warning' : 'default'"
        :value="summary.missingIdCardRecords"
        note="需要补录或人工核对"
      />
      <MrrMetricCard
        icon="i-lucide:files"
        label="证件号多BAH分组"
        :value="summary.confirmedMultiRecordGroups"
        :note="`另有疑似 ${summary.suspectedMultiRecordGroups} 组`"
      />
    </section>

    <el-tabs v-model="activeDetailTab" class="detail-tabs" @keydown="handleContentTabKey">
      <el-tab-pane label="患者表格" name="patients">
        <slot name="patients" />
      </el-tab-pane>

      <el-tab-pane name="missing">
        <template #label>
          身份证为空记录（{{ summary?.missingIdCardRecords ?? (missingError ? '—' : missingTotal) }}）
        </template>
        <MrrDataTablePanel title="缺少身份证号的患者记录">
          <AppError v-if="missingError" :message="missingError" @retry="loadMissingRecords" />
          <el-table v-else v-loading="missingLoading" :data="missingRecords" stripe>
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
            <el-table-column prop="ruyuan" label="入院日期" min-width="120" />
            <el-table-column prop="admissiontime" label="入院时间" min-width="170" />
            <el-table-column prop="department" label="科室" min-width="140" show-overflow-tooltip />
            <el-table-column prop="bingqu" label="病区" min-width="130" show-overflow-tooltip />
            <el-table-column prop="chuangwei" label="床位" min-width="100" />
          </el-table>
          <template v-if="!missingError" #pagination>
            <el-pagination
              v-model:current-page="missingPage"
              v-model:page-size="missingSize"
              :total="missingTotal"
              :page-sizes="[10, 20, 50, 100]"
              layout="total, prev, pager, next, jumper, sizes"
              @current-change="handleMissingPageChange"
              @size-change="handleMissingSizeChange"
            />
          </template>
        </MrrDataTablePanel>
      </el-tab-pane>

      <el-tab-pane name="multi">
        <template #label>
          多病案号分组（{{ multiError ? '—' : multiTotal }}）
        </template>
        <MrrDataTablePanel title="多病案号分组">
          <template #filters>
            <MrrFilterBar embedded :focus-ring="false" class="multi-filter" role="group" aria-label="多病案识别依据" :aria-describedby="multiExplanationId">
              <el-switch v-model="includeSuspected" class="mrr-filter-field--option" aria-label="包含仅姓名相同的疑似分组" active-text="包含仅姓名相同的疑似分组" />
              <span :id="multiExplanationId" class="mrr-filter-field--option multi-filter__hint">按不同 BAH 字符串分组，不代表住院次数；同证件号仍需核实，姓名相同可能是同名患者，需要人工核对。</span>
            </MrrFilterBar>
          </template>
          <AppError v-if="multiError" :message="multiError" @retry="loadMultiGroups" />
          <el-table v-else v-loading="multiLoading" :data="multiGroups" stripe>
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
            <el-table-column prop="archiveCount" label="不同BAH数" width="110" />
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
          <template v-if="!multiError" #pagination>
            <el-pagination
              v-model:current-page="multiPage"
              v-model:page-size="multiSize"
              :total="multiTotal"
              :page-sizes="[10, 20, 50, 100]"
              layout="total, prev, pager, next, jumper, sizes"
              @current-change="handleMultiPageChange"
              @size-change="handleMultiSizeChange"
            />
          </template>
        </MrrDataTablePanel>
      </el-tab-pane>
    </el-tabs>
  </section>
</template>

<style scoped>
.analytics-panel {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-4);
}

.detail-tabs {
  min-width: 0;
}

.detail-tabs :deep(.el-tabs__item.is-active) {
  color: var(--mrr-navigation-active-foreground);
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

@media (max-width: 600px) {
  .detail-tabs :deep(.el-tabs__nav) {
    display: flex;
    width: 100%;
  }

  .detail-tabs :deep(.el-tabs__item) {
    flex: 1 1 0;
    min-width: 0;
    height: auto;
    min-height: var(--mrr-control-height);
    padding: var(--mrr-space-2);
    font-size: 12px;
    line-height: 1.4;
    text-align: center;
    overflow-wrap: anywhere;
    white-space: normal;
  }
}
</style>
