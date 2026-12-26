import type { DataQualityIssue, DataQualitySummary, DataRelationOverview } from '@/api/modules/data-relations'
import { ref } from 'vue'
import { getDataQualityIssues, getDataQualitySummary, getDataRelationOverview } from '@/api/modules/data-relations'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { useRepairPreview } from './useRepairPreview'

export function useRelationOverview(allowed: () => boolean, sessionVersion: () => number, resetIssueFilters: () => void) {
  const overviewLoading = ref(false)

  const overview = ref<DataRelationOverview | null>(null)
  const qualitySummary = ref<DataQualitySummary | null>(null)
  const issues = ref<DataQualityIssue[]>([])
  const qualityLoading = ref(false)
  const qualityFailed = ref(false)
  const qualityLoaded = ref(false)

  let overviewVersion = 0
  let qualityVersion = 0

  const overviewFailed = ref(false)
  const preview = useRepairPreview(allowed, sessionVersion, clearQualityEvidence)
  const { previewVisible, previewIssue } = preview
  function resetOverview() {
    ++overviewVersion
    ++qualityVersion
    overviewFailed.value = false
    overviewLoading.value = false
    overview.value = null
    qualitySummary.value = null
    issues.value = []
    qualityLoading.value = false
    qualityFailed.value = false
    qualityLoaded.value = false
    resetIssueFilters()
  }

  function invalidateSamples() {
    ++qualityVersion
    qualityLoading.value = false
    qualityLoaded.value = false
    issues.value = []
    resetIssueFilters()
    preview.invalidatePreview()
    previewVisible.value = false
  }

  async function loadOverview() {
    const current = ++overviewVersion
    overviewLoading.value = true
    try {
      const response = await getDataRelationOverview()
      if (current !== overviewVersion) { return }
      if (!response.data || !Array.isArray(response.data.relations)) { throw new Error('关联概览数据不完整') }
      overview.value = response.data
      overviewFailed.value = false
    }
    catch (error) {
      if (current !== overviewVersion) { return }
      overviewFailed.value = true
      overview.value = null
      throw error
    }
    finally {
      if (current === overviewVersion) { overviewLoading.value = false }
    }
  }

  function retryOverview() {
    if (!overviewLoading.value) { void loadOverview().catch(() => {}) }
  }

  function clearQualityEvidence() {
    ++qualityVersion
    qualityLoading.value = false
    qualityFailed.value = true
    previewVisible.value = false
    qualityLoaded.value = false
    qualitySummary.value = null
    issues.value = []
    resetIssueFilters()
  }

  async function loadQualityData() {
    const session = sessionVersion()
    const current = ++qualityVersion
    qualityLoading.value = true
    qualityFailed.value = false
    try {
      // Pin sample reads to the summary's run; on summary failure still check
      // sample access so a transport failure cannot mask an authorization denial.
      const summaryRequest = getDataQualitySummary()
      const sampleRequest = allowed()
        ? summaryRequest.then(
            (response) => {
              if (current !== qualityVersion || !allowed()) { return { data: [] as DataQualityIssue[] } }
              const run = response.data?.latestRun
              if (run === null) { return { data: [] as DataQualityIssue[] } }
              if (!run || !Number.isSafeInteger(run.id) || run.id <= 0) { throw new Error('检查批次编号无效') }
              return getDataQualityIssues(300, run.id)
            },
            error => current === qualityVersion && allowed() && !isSessionAccessDenied(error)
              ? getDataQualityIssues(300)
              : { data: [] as DataQualityIssue[] },
          )
        : Promise.resolve({ data: [] as DataQualityIssue[] })
      const [summaryResult, issueResult] = await Promise.allSettled([summaryRequest, sampleRequest])
      if (session !== sessionVersion()) { return }
      const failures = [summaryResult, issueResult].filter(result => result.status === 'rejected')
      const failure = failures.find(result => isSessionAccessDenied(result.reason)) ?? failures[0]
      if (current !== qualityVersion) {
        if (failure && isSessionAccessDenied(failure.reason)) { clearQualityEvidence() }
        return
      }
      if (failure) { throw failure.reason }
      if (summaryResult.status !== 'fulfilled' || issueResult.status !== 'fulfilled') { throw new Error('Invalid quality response') }
      const summaryResponse = summaryResult.value
      const issueResponse = issueResult.value
      if (!summaryResponse.data || !Array.isArray(issueResponse.data)) { throw new Error('Invalid quality response') }
      if (previewIssue.value && (qualitySummary.value?.latestRun?.id !== summaryResponse.data.latestRun?.id
        || !issueResponse.data.some(issue => issue.id === previewIssue.value?.id))) {
        previewVisible.value = false
      }
      qualitySummary.value = summaryResponse.data
      issues.value = allowed() ? issueResponse.data : []
      qualityLoaded.value = allowed()
    }
    catch (error) {
      if (current === qualityVersion) {
        qualityFailed.value = true
        if (isSessionAccessDenied(error)) {
          clearQualityEvidence()
        }
      }
      throw error
    }
    finally {
      if (current === qualityVersion) { qualityLoading.value = false }
    }
  }

  function retryQualityData() {
    void loadQualityData().catch(() => {})
  }

  return {
    ...preview,
    overview,
    overviewLoading,
    overviewFailed,
    qualitySummary,
    qualityFailed,
    qualityLoading,
    qualityLoaded,
    issues,
    loadOverview,
    retryOverview,
    loadQualityData,
    retryQualityData,
    resetOverview,
    invalidateSamples,
  }
}
