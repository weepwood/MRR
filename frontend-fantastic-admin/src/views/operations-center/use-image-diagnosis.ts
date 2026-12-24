import type { Ref } from 'vue'
import type { ImageContentVerification, ImageSourceDiagnosis } from '@/api/modules/operations'
import { ElMessage } from 'element-plus'
import { onBeforeUnmount, onDeactivated, reactive, ref, watch } from 'vue'
import { diagnoseImageSource, verifyImageContent } from '@/api/modules/operations'
import { useUserStore } from '@/store/modules/user'
import { isSessionAccessDenied } from '@/utils/session-access-denied'

export function useImageDiagnosis(activeTab: Ref<string>, allowed: Readonly<Ref<boolean>>, loading: { image: boolean, content: boolean }) {
  const session = useUserStore()
  let generation = 0
  const available = () => session.isSessionVerified && allowed.value && activeTab.value === 'image'
  const imageForm = reactive<{ bah: string, sjh: string, imageId?: number }>({
    bah: '',
    sjh: '',
    imageId: undefined,
  })
  const imageDiagnosis = ref<ImageSourceDiagnosis>()
  const contentVerification = ref<ImageContentVerification>()
  const contentError = ref('')
  let contentGeneration = 0
  const contentStatusLabels: Record<string, string> = {
    VERIFIED: '已有校验和匹配',
    READABLE_NO_BASELINE: '可读，缺少有效校验基线',
    SIZE_MISMATCH: '文件大小不匹配',
    CHECKSUM_MISMATCH: '校验和不匹配',
    EMPTY: '空文件',
    READ_FAILED: '读取或关闭失败',
    SOURCE_UNAVAILABLE: '来源不可用',
    MISSING_OR_UNREADABLE: '缺失或不可读',
    BUDGET_EXCEEDED: '超过读取预算，未完成',
    BUSY: '校验资源繁忙',
    TIMEOUT: '校验超时',
    INTERRUPTED: '校验中断',
  }
  function clearContentVerification() {
    contentGeneration++
    contentVerification.value = undefined
    contentError.value = ''
  }
  function invalidate() {
    generation++
    imageDiagnosis.value = undefined
    clearContentVerification()
    loading.image = false
    loading.content = false
  }
  watch([imageForm, activeTab], invalidate, { flush: 'sync', deep: true })
  function clearDiagnosis() {
    invalidate()
    Object.assign(imageForm, { bah: '', sjh: '', imageId: undefined })
  }
  watch([allowed, () => session.token, () => session.sessionEpoch, () => session.isSessionVerified], clearDiagnosis, { flush: 'sync' })
  onDeactivated(clearDiagnosis)
  onBeforeUnmount(clearDiagnosis)

  async function runImageDiagnosis() {
    if (!available() || loading.image) { return }
    const { bah, sjh, imageId } = imageForm
    if (!bah.trim() && !sjh.trim() && !imageId) {
      ElMessage.warning('病案号、上架号、图片 ID 至少填写一项')
      return
    }
    const current = ++generation
    imageDiagnosis.value = undefined
    loading.image = true
    try {
      const result = await diagnoseImageSource({ bah: bah.trim() || undefined, sjh: sjh.trim() || undefined, imageId })
      if (current === generation && available()) { imageDiagnosis.value = result }
    }
    catch (error) {
      if (current !== generation || !available()) { return }
      if (isSessionAccessDenied(error)) { clearDiagnosis() }
      ElMessage.error('来源诊断失败，请重新查询')
    }
    finally {
      if (current === generation) { loading.image = false }
    }
  }
  async function runContentVerification() {
    const id = imageForm.imageId
    if (!available() || !id || loading.content || loading.image) { return }
    clearContentVerification()
    const current = contentGeneration
    loading.content = true
    try {
      const result = await verifyImageContent(id)
      if (current === contentGeneration && result.imageId === id) { contentVerification.value = result }
    }
    catch (error) {
      if (current !== contentGeneration || !available()) { return }
      if (isSessionAccessDenied(error)) { clearDiagnosis() }
      contentError.value = '影像正文校验失败，请重试'
    }
    finally { if (current === contentGeneration) { loading.content = false } }
  }
  return { imageForm, imageDiagnosis, contentVerification, contentError, contentStatusLabels, runImageDiagnosis, runContentVerification }
}
