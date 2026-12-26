import type { ArchiveRelationDetail, ArchiveSearchResult } from '@/api/modules/data-relations'
import { ElMessage } from 'element-plus'
import { nextTick, ref, watch } from 'vue'
import { getArchiveRelationDetail, searchDataRelationArchives } from '@/api/modules/data-relations'
import { readEncounterIdentity, sameReadEncounter } from '@/utils/encounter-read-identity'
import { isSessionAccessDenied } from '@/utils/session-access-denied'

export function useRelationArchive(allowed: () => boolean, sessionVersion: () => number, events: {
  resetDetail: () => void
  denied: () => void
  open: () => void
  ready: () => void
}) {
  const searchLoading = ref(false)
  const detailLoading = ref(false)

  const searchType = ref('BAH')
  const searchValue = ref('')

  const searchResults = ref<ArchiveSearchResult[]>([])
  const selectedArchive = ref<ArchiveSearchResult | null>(null)
  const searchError = ref(false)
  const searchCompleted = ref(false)
  const detailError = ref(false)

  let searchVersion = 0
  let detailVersion = 0
  let searchController: AbortController | undefined
  let detailController: AbortController | undefined

  const relationDetail = ref<ArchiveRelationDetail | null>(null)

  function invalidateArchiveDetail() {
    ++detailVersion
    detailController?.abort()
    detailController = undefined
    detailLoading.value = false
    selectedArchive.value = null
    relationDetail.value = null
    detailError.value = false
    events.resetDetail()
  }

  function invalidateArchiveSearch() {
    ++searchVersion
    searchController?.abort()
    searchController = undefined
    searchLoading.value = false
    searchResults.value = []
    searchError.value = false
    searchCompleted.value = false
    invalidateArchiveDetail()
  }
  watch([searchType, () => searchValue.value.trim()], invalidateArchiveSearch, { flush: 'sync' })

  function validArchive(row: ArchiveSearchResult) {
    return Number.isSafeInteger(row?.id) && row.id > 0
  }

  function clearDeniedArchive() {
    events.denied()
    searchError.value = true
  }

  async function searchArchives(openSingle = true) {
    const session = sessionVersion()
    if (!allowed()) { return }
    const value = searchValue.value.trim()
    if (!value) {
      ElMessage.warning('请输入查询值')
      return
    }

    if (searchLoading.value) { return }
    invalidateArchiveSearch()
    const current = searchVersion
    const controller = new AbortController()
    searchController = controller
    searchLoading.value = true
    try {
      const response = await searchDataRelationArchives(searchType.value, value, 20, controller.signal)
      if (current !== searchVersion) { return }
      if (!Array.isArray(response.data) || !response.data.every(validArchive)) { throw new Error('Invalid archive search results') }
      searchResults.value = response.data
      searchCompleted.value = true
      if (openSingle && searchResults.value.length === 1) {
        void openArchive(searchResults.value[0])
      }
    }
    catch (error) {
      if (session !== sessionVersion()) { return }
      if (isSessionAccessDenied(error)) { clearDeniedArchive() }
      else if (current === searchVersion) { searchError.value = true }
    }
    finally {
      if (current === searchVersion) {
        searchLoading.value = false
        searchController = undefined
      }
    }
  }

  function reviewedDetail(data: ArchiveRelationDetail | undefined, row: ArchiveSearchResult): ArchiveRelationDetail {
    const sameId = (id: unknown) => id === row.id || id === String(row.id)
    if (!data || !sameId(data.archive?.id)
      || (row.bah !== undefined && row.bah !== data.archive.bah)
      || (row.sjh !== undefined && row.sjh !== data.archive.sjh)) {
      throw new Error('Archive detail identity mismatch')
    }
    const master = data.archive.resolutionState === 'UNIQUE_MATCH' ? readEncounterIdentity(data.archive) : null
    const matches = (sample: Record<string, unknown>) => master && sameId(sample.archiveId)
      && sameReadEncounter(master, readEncounterIdentity(sample))
    for (const rows of [data.statistics, data.boxes, data.scanSamples, data.patients]) {
      if (!Array.isArray(rows) || rows.length > 50 || rows.some(sample =>
        !sample || typeof sample !== 'object' || Array.isArray(sample)
        || (sample.archiveId != null && !sameId(sample.archiveId))
        || (sample.identityState === 'MATCH' && !matches(sample)))) {
        throw new Error('Invalid archive sample')
      }
    }
    if (data.patients.some(patient => patient.archiveId != null)) { throw new Error('Invalid patient candidate') }
    const patients = data.patients.map(({ id, bah, sjh, relationMode }) => ({ id, bah, sjh, relationMode }))
    let patientRelation = data.patientRelation
    if (patientRelation?.patient) {
      const patient = patientRelation.patient
      const linked = patientRelation.state === 'LINKED' && patient.relationMode === 'ARCHIVE_ID'
        && patient.archiveId === String(row.id)
      if (!linked || patientRelation.identityState !== 'MATCH' || !matches(patient)) {
        patientRelation = { ...patientRelation, state: linked ? 'LINKED' : 'CONFLICT', identityState: 'REVIEW_REQUIRED', patient: null }
      }
    }
    // 兼容旧服务。未核实样本只保留编号和业务状态，避免从首行对比再次显示个人字段。
    const reviewedSamples = (rows: Record<string, unknown>[]) => rows.map((sample) => {
      if (sample.identityState === 'MATCH') { return sample }
      const { id, archiveId, bah, sjh, relationMode, identityState, pages, boxNo, expectedBoxNo, status, btype, uploadFlag, migrationStatus, hasOss } = sample
      return { id, archiveId, bah, sjh, relationMode, identityState, pages, boxNo, expectedBoxNo, status, btype, uploadFlag, migrationStatus, hasOss }
    })
    const comparisons = data.comparisons.filter(item => item.source !== 'mr_patient'
      && (item.source !== 'mr_statistics' || ['BAH', 'SJH'].includes(item.field) || data.statistics[0]?.identityState === 'MATCH'))
    return {
      ...data,
      patients,
      patientRelation,
      comparisons,
      statistics: reviewedSamples(data.statistics),
      boxes: reviewedSamples(data.boxes),
      scanSamples: reviewedSamples(data.scanSamples),
    }
  }

  async function openArchive(row: ArchiveSearchResult) {
    const session = sessionVersion()
    if (!allowed()) { return }
    if (selectedArchive.value?.id === row.id && selectedArchive.value.bah === row.bah
      && selectedArchive.value.sjh === row.sjh && (detailLoading.value || relationDetail.value)) {
      return
    }
    invalidateArchiveDetail()
    if (!validArchive(row)) {
      detailError.value = true
      return
    }
    const current = detailVersion
    const controller = new AbortController()
    detailController = controller
    selectedArchive.value = row
    detailLoading.value = true
    events.open()
    try {
      const response = await getArchiveRelationDetail(row.id, controller.signal)
      if (current !== detailVersion) { return }
      relationDetail.value = reviewedDetail(response.data, row)
    }
    catch (error) {
      if (session !== sessionVersion()) { return }
      if (isSessionAccessDenied(error)) { clearDeniedArchive() }
      else if (current === detailVersion) { detailError.value = true }
    }
    finally {
      if (current === detailVersion) {
        detailLoading.value = false
        detailController = undefined
      }
    }
    if (current === detailVersion && relationDetail.value) {
      await nextTick()
      if (current === detailVersion) { events.ready() }
    }
  }

  function retryArchive() {
    if (selectedArchive.value) { void openArchive(selectedArchive.value) }
  }

  return {
    searchType,
    searchValue,
    searchResults,
    searchLoading,
    searchCompleted,
    searchError,
    selectedArchive,
    detailLoading,
    detailError,
    relationDetail,
    searchArchives,
    openArchive,
    retryArchive,
    clearDeniedArchive,
    invalidateArchiveDetail,
    invalidateArchiveSearch,
    getDetailVersion: () => detailVersion,
  }
}
