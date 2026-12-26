import type { MigrationJob, MigrationRecordQuery, MigrationScanRecord } from '@/api/modules/oss'
import type { MigrationLogRecord } from '@/api/types'
import { onActivated, onBeforeUnmount, onDeactivated, reactive, ref, watch } from 'vue'
import { getMigrationJob, getMigrationJobs, getMigrationLogs, getPendingManagementRecords, getWaitingSjhRecords } from '@/api/modules/oss'
import { pageRowOffset } from '@/utils/table-sequence'

/** 三个列表独立加载，任务历史不能推断全局运行状态。 */
export function useMigrationLists(loading: { records: boolean, jobs: boolean, logs: boolean, detail: boolean }) {
  let active = true

  type RecordTab = 'pending' | 'waiting'

  interface RecordFilterState {
    folder: string
    bah: string
    sjh: string
    limit: number
  }

  const records = ref<MigrationScanRecord[]>([])
  const recordTab = ref<RecordTab>('pending')
  function selectRecordTab(value: string | number) {
    recordTab.value = value === 'waiting' ? 'waiting' : 'pending'
  }
  const recordReturned = ref(0)
  const recordHasMore = ref(false)
  const selectedRecords = ref<MigrationScanRecord[]>([])
  const jobs = ref<MigrationJob[]>([])
  const jobTotal = ref(0)
  const jobRowOffset = ref(0)
  const logRowOffset = ref(0)
  const jobPage = ref(1)
  const jobSize = ref(10)

  const recordsFailed = ref(false)
  const logsFailed = ref(false)
  const jobHistoryError = ref(false)
  const jobHistoryPage = ref<number>()
  const jobDetail = ref<MigrationJob>()
  const jobDetailId = ref<number>()
  const jobDetailError = ref(false)
  let historyGeneration = 0
  let detailGeneration = 0
  let recordGeneration = 0
  let logGeneration = 0

  let resumeHistory = false
  let resumeRecords = false
  let resumeLogs = false
  const jobDrawerVisible = ref(false)
  const logs = ref<MigrationLogRecord[]>([])
  const logTotal = ref(0)
  const logPage = ref(1)
  const logSize = ref(20)
  const logStatus = ref('')
  const logScanId = ref<number>()
  const selectedLogs = ref<MigrationLogRecord[]>([])

  const recordFilters = reactive<RecordFilterState>({
    folder: '',
    bah: '',
    sjh: '',
    limit: 100,
  })

  watch(recordTab, () => {
    selectedRecords.value = []
    void loadRecords()
  })

  function recordQuery(): MigrationRecordQuery {
    return {
      limit: recordFilters.limit,
      folder: recordFilters.folder || undefined,
      bah: recordFilters.bah.trim() || undefined,
      sjh: recordFilters.sjh.trim() || undefined,
    }
  }

  async function loadRecords() {
    if (!active) { return }
    const generation = ++recordGeneration
    loading.records = true
    try {
      const response = recordTab.value === 'pending'
        ? await getPendingManagementRecords(recordQuery())
        : await getWaitingSjhRecords(recordQuery())
      if (generation !== recordGeneration) { return }
      if (!Array.isArray(response.data?.list)) { throw new TypeError('列表响应无效') }
      recordsFailed.value = false
      records.value = response.data.list
      recordReturned.value = response.data?.returned ?? records.value.length
      recordHasMore.value = Boolean(response.data?.hasMore)
      selectedRecords.value = []
    }
    catch {
      if (generation !== recordGeneration) { return }
      recordsFailed.value = true
      records.value = []
      selectedRecords.value = []
      recordReturned.value = 0; recordHasMore.value = false
    }
    finally {
      if (generation === recordGeneration) { loading.records = false }
    }
  }

  function resetRecordFilters() {
    recordFilters.folder = ''
    recordFilters.bah = ''
    recordFilters.sjh = ''
    recordFilters.limit = 100
    void loadRecords()
  }

  async function loadJobs() {
    if (!active) { return }
    const generation = ++historyGeneration
    const requestedPage = jobPage.value
    const requestedSize = jobSize.value
    loading.jobs = true
    jobHistoryError.value = false
    try {
      const response = await getMigrationJobs({ page: requestedPage, size: requestedSize })
      if (generation !== historyGeneration) { return }
      if (!response.data || !Array.isArray(response.data.list)) {
        throw new Error('任务列表响应为空')
      }
      jobs.value = response.data.list
      jobRowOffset.value = pageRowOffset(response.data.page ?? requestedPage, response.data.size ?? requestedSize)
      jobTotal.value = response.data.total ?? 0
      jobHistoryPage.value = requestedPage
      // A history page cannot establish whether a global active job exists.
      // Readiness and the existing job polling own currentJob.
    }
    catch {
      if (generation === historyGeneration) {
        jobHistoryError.value = true
      }
    }
    finally {
      if (generation === historyGeneration) { loading.jobs = false }
    }
  }

  async function loadLogs() {
    if (!active) { return }
    const generation = ++logGeneration
    loading.logs = true
    try {
      const params = {
        status: logStatus.value || undefined,
        scanId: logScanId.value,
        page: logPage.value,
        size: logSize.value,
      }
      const response = await getMigrationLogs(params)
      if (generation !== logGeneration) { return }
      if (!Array.isArray(response.data?.list)) { throw new TypeError('列表响应无效') }
      logsFailed.value = false
      logs.value = response.data.list
      logRowOffset.value = pageRowOffset(response.data?.page ?? params.page, response.data?.size ?? params.size)
      logTotal.value = response.data?.total ?? 0
      selectedLogs.value = []
    }
    catch {
      if (generation !== logGeneration) { return }
      logsFailed.value = true
      logs.value = []
      selectedLogs.value = []
      logTotal.value = 0; logRowOffset.value = 0
    }
    finally {
      if (generation === logGeneration) { loading.logs = false }
    }
  }

  async function showJobDetail(job: MigrationJob) {
    if (job.id == null || !active) { return }
    jobDetailId.value = job.id
    jobDrawerVisible.value = true
    await reloadJobDetail()
  }

  async function reloadJobDetail() {
    const id = jobDetailId.value
    if (id == null || !jobDrawerVisible.value || !active) { return }
    const generation = ++detailGeneration
    jobDetail.value = undefined
    jobDetailError.value = false
    loading.detail = true
    try {
      const response = await getMigrationJob(id)
      if (generation !== detailGeneration) { return }
      if (!response.data || response.data.id !== id) {
        throw new Error('任务详情不匹配')
      }
      jobDetail.value = response.data
    }
    catch {
      if (generation === detailGeneration) {
        jobDetailError.value = true
      }
    }
    finally {
      if (generation === detailGeneration) { loading.detail = false }
    }
  }

  function clearJobDetail() {
    detailGeneration++
    jobDetailId.value = undefined
    jobDetail.value = undefined
    jobDetailError.value = false
    loading.detail = false
  }

  watch(jobDrawerVisible, (visible) => {
    if (!visible) { clearJobDetail() }
  }, { flush: 'sync' })

  function resetLogFilters() {
    logStatus.value = ''
    logScanId.value = undefined
    logPage.value = 1
    void loadLogs()
  }

  function suspend() {
    active = false
    resumeHistory = loading.jobs
    resumeRecords = loading.records
    resumeLogs = loading.logs
    historyGeneration++
    recordGeneration++
    logGeneration++
    loading.jobs = false
    loading.records = false
    loading.logs = false
    jobDrawerVisible.value = false
    clearJobDetail()
  }
  onDeactivated(suspend)
  onBeforeUnmount(suspend)
  onActivated(() => {
    active = true
    if (resumeHistory) {
      resumeHistory = false
      if (!loading.jobs) { void loadJobs() }
    }
    if (resumeRecords) {
      resumeRecords = false
      if (!loading.records) { void loadRecords() }
    }
    if (resumeLogs) {
      resumeLogs = false
      if (!loading.logs) { void loadLogs() }
    }
  })

  return {
    records,
    recordTab,
    selectRecordTab,
    recordReturned,
    recordHasMore,
    selectedRecords,
    recordFilters,
    recordsFailed,
    loadRecords,
    resetRecordFilters,
    jobs,
    jobTotal,
    jobRowOffset,
    jobPage,
    jobSize,
    jobHistoryError,
    jobHistoryPage,
    jobDetail,
    jobDetailId,
    jobDetailError,
    jobDrawerVisible,
    loadJobs,
    showJobDetail,
    reloadJobDetail,
    logs,
    logTotal,
    logPage,
    logSize,
    logStatus,
    logScanId,
    logRowOffset,
    selectedLogs,
    logsFailed,
    loadLogs,
    resetLogFilters,
  }
}
