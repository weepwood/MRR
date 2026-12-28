import type { ComputedRef } from 'vue'
import type { GalleryImage } from '../types'
import type { useArchiveImages } from './useArchiveImages'
import { computed } from 'vue'
import { resolveArchiveLookup, toMedicalRecordCodeSearchTerm } from '@/utils/medical-record-code'

type Lookup = Pick<ReturnType<typeof useArchiveImages>, 'searchBah' | 'searchSjh' | 'searchIdCard' | 'loadedImageQuery' | 'submittedImageQuery' | 'loading' | 'idCardLoading' | 'images'>

/** 输入仅用于检索。关联住院按已接受的原始编号对定位，资料卡只显示已查实的编号。 */
export function useArchiveLookupState(
  lookup: Lookup,
  currentImage: ComputedRef<GalleryImage | null>,
  context: () => { internal: boolean, external: boolean, id: string, bah: string },
) {
  const { searchBah, searchSjh, searchIdCard, submittedImageQuery, loadedImageQuery, loading, idCardLoading } = lookup
  const pendingResult = computed(() => loading.value || idCardLoading.value)
  const canSelect = computed(() => context().internal && !pendingResult.value && !!loadedImageQuery.value)
  const resultBah = computed(() => currentImage.value?.bah || lookup.images.value[0]?.bah || '')
  const resultSjh = computed(() => {
    if (!loadedImageQuery.value) { return '' }
    // 对低位病案，普通请求的 sjh 为空，不能回退到未采信的输入。外调仅有已验证的精确编号对。
    const verified = context().external ? loadedImageQuery.value : submittedImageQuery.value
    return currentImage.value?.sjh || verified?.sjh || ''
  })
  const draftChanged = computed(() => {
    const loaded = loadedImageQuery.value
    return !!loaded && context().internal && (searchBah.value.trim() !== loaded.bah
      || searchSjh.value.trim() !== loaded.sjh || !!searchIdCard.value.trim())
  })
  const outputBlocked = computed(() => pendingResult.value || draftChanged.value || !loadedImageQuery.value)

  const searchPending = computed(() => {
    if (idCardLoading.value) { return true }
    if (!loading.value) { return false }
    const pending = submittedImageQuery.value
    const { internal, id, bah } = context()
    if (!internal || id || !pending || searchIdCard.value.trim()) { return true }
    // 只有新的有效普通编号可以替换在途查询。高位病案号还参与返回结果的住院核对。
    const next = resolveArchiveLookup(searchBah.value, searchSjh.value)
    return !!next.validationMessage || (toMedicalRecordCodeSearchTerm(next.requestBah) === toMedicalRecordCodeSearchTerm(pending.bah)
      && toMedicalRecordCodeSearchTerm(next.requestSjh) === toMedicalRecordCodeSearchTerm(pending.sjh)
      && toMedicalRecordCodeSearchTerm(next.bah) === toMedicalRecordCodeSearchTerm(bah))
  })

  function restoreLoaded() {
    const loaded = loadedImageQuery.value
    if (!loaded || !context().internal) { return }
    searchBah.value = loaded.bah
    searchSjh.value = loaded.sjh
    searchIdCard.value = ''
  }

  return { resultBah, resultSjh, draftChanged, restoreLoaded, pendingResult, canSelect, searchPending, outputBlocked }
}
