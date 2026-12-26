import type { Ref } from 'vue'
import type { MigrationJob, MigrationReadiness } from '@/api/modules/oss'
import type { MigrationStatistics } from '@/api/types'
import { ElMessage } from 'element-plus'
import { computed, onActivated, onBeforeUnmount, onDeactivated, ref } from 'vue'
import { getMigrationJob, getMigrationReadiness, getMigrationStatistics, getPendingFolders } from '@/api/modules/oss'
import { useLatestQuery } from '@/composables/useLatestQuery'
import { ACTIVE_STATUSES, validJob } from '../job-status'

export function useMigrationOverview(loading: { readiness: boolean }, currentJob: Ref<MigrationJob | undefined>, startPolling: () => void) {
  interface FolderSummary {
    folder: string
    cnt: number
  }

  const stats = ref<MigrationStatistics>({})
  const readiness = ref<MigrationReadiness>()
  const folders = ref<FolderSummary[]>([])

  let readinessGeneration = 0

  const hasActiveJob = computed(() => Boolean(
    currentJob.value && ACTIVE_STATUSES.has(currentJob.value.status ?? ''),
  ))

  const statsFailed = ref(false)
  const foldersFailed = ref(false)
  let active = true
  const statistics = useLatestQuery(() => active)
  const directories = useLatestQuery(() => active)

  function loadStats() {
    return statistics.run(({ signal }) => getMigrationStatistics(signal), ({ data }) => {
      if (!data || ![data.totalCount, data.migratedCount, data.pendingCount].every(
        count => typeof count === 'number' && Number.isSafeInteger(count) && count >= 0,
      )) { throw new TypeError('迁移统计数据不完整') }
      stats.value = data
      statsFailed.value = false
    }, { onError() { statsFailed.value = true; stats.value = {} } })
  }

  function loadFolders() {
    return directories.run(({ signal }) => getPendingFolders(signal), ({ data }) => {
      if (!Array.isArray(data)) { throw new TypeError('目录响应无效') }
      folders.value = data
      foldersFailed.value = false
    }, { onError() { foldersFailed.value = true; folders.value = [] } })
  }

  async function loadReadiness(showMessage = false) {
    if (!active) { return }
    const request = ++readinessGeneration
    const observed = currentJob.value
    const isCurrent = () => active && request === readinessGeneration && currentJob.value === observed
    loading.readiness = true
    try {
      const response = await getMigrationReadiness(100)
      if (!isCurrent()) { return }
      if (typeof response.data?.ready !== 'boolean') { throw new TypeError('迁移前检查结果不完整，请重新检查') }
      const active = response.data.activeJob
      if (active && (active.id == null || !validJob(active, active.id) || !ACTIVE_STATUSES.has(active.status ?? ''))) {
        throw new Error('活动任务状态无效，请重新刷新')
      }
      readiness.value = response.data
      if (active) {
        currentJob.value = active
        if (currentJob.value.status !== 'paused') { startPolling() }
      }
      else if (hasActiveJob.value && observed?.id != null) {
        // A missing active job alone cannot confirm how the last task ended.
        const id = observed.id
        const current = await getMigrationJob(id)
        if (!isCurrent()) { return }
        if (!validJob(current.data, id)) { throw new Error('未确认原任务状态，请重新刷新') }
        currentJob.value = current.data
        if (hasActiveJob.value && current.data.status !== 'paused') { startPolling() }
      }
      if (showMessage) {
        ElMessage.success('迁移前检查已重新执行')
      }
    }
    catch (error) {
      if (!isCurrent()) { return }
      readiness.value = undefined
      if (!showMessage) { throw error }
      ElMessage.error(error instanceof Error && error.message ? error.message : '迁移前检查失败，请重试')
    }
    finally {
      if (request === readinessGeneration) { loading.readiness = false }
    }
  }

  let resumeStats = false
  let resumeFolders = false
  let resumeReadiness = false
  function suspend() {
    active = false
    resumeStats = statistics.loading.value
    resumeFolders = directories.loading.value
    resumeReadiness = loading.readiness
    statistics.cancel()
    directories.cancel()
    readinessGeneration++
    loading.readiness = false
  }
  onDeactivated(suspend)
  onBeforeUnmount(suspend)
  onActivated(() => {
    if (active) { return }
    active = true
    if (resumeStats) { void loadStats() }
    if (resumeFolders) { void loadFolders() }
    if (resumeReadiness) { void loadReadiness().catch(() => { /* readiness 已清空，面板提供重试。 */ }) }
  })

  return {
    stats,
    statsFailed,
    folders,
    foldersFailed,
    readiness,
    hasActiveJob,
    loadReadiness,
    loadStats,
    loadFolders,
  }
}
