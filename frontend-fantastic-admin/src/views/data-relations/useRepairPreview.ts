import type { DataQualityIssue, RepairPreview } from '@/api/modules/data-relations'
import { ref, watch } from 'vue'
import { getDataQualityRepairPreview } from '@/api/modules/data-relations'
import { isSessionAccessDenied } from '@/utils/session-access-denied'

export function useRepairPreview(allowed: () => boolean, sessionVersion: () => number, clearQualityEvidence: () => void) {
  const previewLoading = ref(false)

  const repairPreview = ref<RepairPreview | null>(null)
  const previewVisible = ref(false)
  const previewError = ref(false)
  const previewIssue = ref<DataQualityIssue>()
  let previewVersion = 0
  function invalidatePreview() {
    previewVersion++
    previewLoading.value = false
    repairPreview.value = null
    previewError.value = false
    previewIssue.value = undefined
  }
  watch(previewVisible, (visible) => {
    if (!visible) { invalidatePreview() }
  }, { flush: 'sync' })

  async function showRepairPreview(issue: DataQualityIssue) {
    const session = sessionVersion()
    if (!allowed()) { return }
    const current = ++previewVersion
    previewIssue.value = issue
    previewVisible.value = true
    previewLoading.value = true
    previewError.value = false
    repairPreview.value = null
    try {
      const response = await getDataQualityRepairPreview(issue.id)
      if (current !== previewVersion) { return }
      if (!response.data || response.data.issue.id !== issue.id) { throw new Error('Preview identity mismatch') }
      repairPreview.value = response.data
    }
    catch (error) {
      if (session !== sessionVersion()) { return }
      if (isSessionAccessDenied(error)) { clearQualityEvidence() }
      else if (current === previewVersion) { previewError.value = true }
    }
    finally {
      if (current === previewVersion) { previewLoading.value = false }
    }
  }

  function retryPreview() {
    if (previewIssue.value) { void showRepairPreview(previewIssue.value) }
  }

  return {
    previewLoading,
    repairPreview,
    previewVisible,
    previewError,
    previewIssue,
    invalidatePreview,
    showRepairPreview,
    retryPreview,
  }
}
