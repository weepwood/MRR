<script setup lang="ts">
import { ref, useId, watch } from 'vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import { getArchiveIdCardError } from '@/features/archive/lookup/archive-search-rules'
import ArchiveRecentLookups from '@/features/archive/lookup/ArchiveRecentLookups.vue'
import ArchiveSearchBar from '@/features/archive/lookup/ArchiveSearchBar.vue'
import { normalizeIdCardInput } from '@/utils/identifier-input'
import { getArchiveLookupValidationMessage } from '@/utils/medical-record-code'

defineProps<{ recentLimit: number }>()
const emit = defineEmits<{
  search: [query: { bah: string, sjh: string }, idCard: string]
  closed: []
}>()
const open = defineModel<boolean>({ required: true })
const search = ref<InstanceType<typeof ArchiveSearchBar>>()
const bah = ref('')
const sjh = ref('')
const idCard = ref('')
const error = ref('')
const errorId = `next-lookup-error-${useId()}`

// 编辑或退出只改弹窗草稿。只有通过校验的显式查询才交给页面原有的路由和查询逻辑。
watch(open, () => {
  bah.value = ''
  sjh.value = ''
  idCard.value = ''
  error.value = ''
})
watch([bah, sjh, idCard], () => { error.value = '' })

function onOpened() {
  if (!document.activeElement?.closest('.next-lookup input')) { search.value?.focusRecordNumber() }
}

function submit(recent?: { bah: string, sjh: string }) {
  if (!open.value) { return }
  const identity = recent ? '' : normalizeIdCardInput(idCard.value)
  const query = { bah: (recent?.bah ?? bah.value).trim(), sjh: (recent?.sjh ?? sjh.value).trim() }
  const message = identity ? getArchiveIdCardError(identity) : getArchiveLookupValidationMessage(query.bah, query.sjh)
  if (message) {
    error.value = identity ? `身份证号${message}` : message
    return
  }
  open.value = false
  emit('search', query, identity)
}
</script>

<template>
  <MrrDialog v-model="open" title="查下一份" :footer="false" width="min(520px, 94vw)" @opened="onOpened" @closed="emit('closed')">
    <div class="next-lookup">
      <ArchiveSearchBar
        ref="search"
        v-model:search-bah="bah"
        v-model:search-sjh="sjh"
        v-model:search-id-card="idCard"
        labelled embedded
        :error-id="error ? errorId : undefined"
        @search="submit()"
      />
      <p v-if="error" :id="errorId" role="alert">
        {{ error }}
      </p>
      <slot />
      <ArchiveRecentLookups :limit="recentLimit" heading-tag="h3" @select="submit" />
    </div>
  </MrrDialog>
</template>

<style scoped>
.next-lookup {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-4);
}

.next-lookup [role="alert"] {
  margin: 0;
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-tone-danger);
}
</style>
