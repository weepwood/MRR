<script setup lang="ts">
import { onBeforeUnmount, onDeactivated, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getArchiveCasesByIdCard } from '@/api/modules/search'
import { useUserStore } from '@/store/modules/user'
import { chooseArchiveCase } from '@/utils/archive-case-selection'
import { describeIdCardInput, ID_CARD_PATTERN, isSafeArchiveLinkToken, normalizeIdCardInput } from '@/utils/identifier-input'
import { getArchiveLookupValidationMessage, normalizeMedicalRecordCode } from '@/utils/medical-record-code'
import { hasPermission } from '@/utils/session'
import ArchiveSearchBar from '@/views/statistics/archive/components/ArchiveSearchBar.vue'

defineOptions({ name: 'HomeArchiveLookup' })
const props = withDefaults(defineProps<{ size?: 'small' | 'wide' | 'large', editing?: boolean }>(), { size: 'wide', editing: false })
const router = useRouter()
const route = useRoute()
const userStore = useUserStore()
const form = reactive({ bah: '', sjh: '', idCard: '' })
const errorMessage = ref('')
const loading = ref(false)
let generation = 0
let controller: AbortController | undefined

function cancelLookup() {
  generation++
  controller?.abort()
  controller = undefined
  loading.value = false
}
function clearSensitive() {
  cancelLookup()
  form.bah = ''
  form.sjh = ''
  form.idCard = ''
  errorMessage.value = ''
}
watch(() => [form.bah, form.sjh, form.idCard], () => {
  cancelLookup()
  errorMessage.value = ''
}, { flush: 'sync' })
watch(() => [userStore.sessionEpoch, userStore.isSessionVerified, hasPermission('record:read'), hasPermission('search:read'), route.path, props.editing], clearSensitive, { flush: 'sync' })
onDeactivated(clearSensitive)
onBeforeUnmount(clearSensitive)

async function submit() {
  if (props.editing || loading.value || !userStore.isSessionVerified || !hasPermission('record:read')) { return }
  const bah = normalizeMedicalRecordCode(form.bah)
  const sjh = normalizeMedicalRecordCode(form.sjh)
  const idCard = normalizeIdCardInput(form.idCard)
  errorMessage.value = ''
  if (idCard) {
    if (!hasPermission('search:read')) {
      form.idCard = ''
      errorMessage.value = '缺少病案搜索权限'
      return
    }
    if (!ID_CARD_PATTERN.test(idCard)) {
      errorMessage.value = describeIdCardInput(idCard).message || '请输入正确的 15 位或 18 位身份证号'
      return
    }
    const revision = ++generation
    controller = new AbortController()
    loading.value = true
    const valid = () => revision === generation && userStore.isSessionVerified && hasPermission('record:read') && hasPermission('search:read') && !props.editing && route.path === '/'
    try {
      const response = await getArchiveCasesByIdCard(idCard, controller.signal)
      if (!valid()) { return }
      const result = response.data
      const first = chooseArchiveCase(result?.cases || [])
      if (!result?.token || !result.cases?.length) {
        errorMessage.value = '未查询到该患者的影像病案'
        return
      }
      if (!isSafeArchiveLinkToken(result.token, idCard)) {
        errorMessage.value = '身份证查询链接无效，请重新查询'
        return
      }
      const firstBah = normalizeMedicalRecordCode(first?.bah)
      const firstSjh = normalizeMedicalRecordCode(first?.sjh)
      // Only the server-issued token and case identifiers enter the route.
      await router.push({ path: '/archive/embed', query: { id: result.token, ...(firstBah ? { bah: firstBah } : {}), ...(firstSjh ? { sjh: firstSjh } : {}) } })
      form.idCard = ''
    }
    catch {
      if (valid()) { errorMessage.value = '身份证查询失败，请重试' }
    }
    finally {
      if (revision === generation) {
        loading.value = false
        controller = undefined
      }
    }
    return
  }
  errorMessage.value = getArchiveLookupValidationMessage(bah, sjh)
  if (errorMessage.value) { return }
  await router.push({ path: '/archive/embed', query: { ...(bah ? { bah } : {}), ...(sjh ? { sjh } : {}) } })
}
</script>

<template>
  <section class="home-lookup" aria-label="病案影像查询" @click.stop @keydown.stop>
    <ArchiveSearchBar
      v-model:search-bah="form.bah"
      v-model:search-sjh="form.sjh"
      v-model:search-id-card="form.idCard"
      labelled
      embedded
      :disabled="props.editing"
      :loading="loading"
      error-id="home-lookup-error"
      @search="submit"
    />
    <p id="home-lookup-error" class="home-lookup__error" :class="{ 'sr-only': !errorMessage }" role="alert" aria-live="polite">
      {{ errorMessage }}
    </p>
  </section>
</template>

<style scoped>
.home-lookup {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: var(--mrr-space-2);
  min-width: 0;
}

/* 字段标签退为次要文字，让输入内容成为视觉主体；卡面上仍满足 4.5:1 对比度。 */
.home-lookup :deep(.search-field__label) {
  color: var(--mrr-muted-foreground);
}

/* 首页卡片宽度充足，查询按钮使用完整主操作宽度，不再为窄侧栏收窄内边距。 */
.home-lookup :deep(.id-card-search-fields .el-button) {
  min-width: 88px;
  padding-inline: var(--mrr-space-4);
}

.home-lookup__error {
  flex: 0 0 auto;
  margin: 0;
  font-size: var(--mrr-font-size-xs);
  line-height: 1.5;
  color: var(--mrr-destructive);
}
</style>
