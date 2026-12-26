import { computed, watch } from 'vue'
import { archiveAccessMode } from '@/utils/archive-access-mode'

interface Access {
  epoch: number
  verified: boolean
  search: boolean
  read: boolean
  zip: boolean
  pdf: boolean
}

/** 切换身份时先解除输出任务的本地绑定，再清空选择，避免用新身份取消旧任务。 */
export function useArchiveAccessScope(
  access: () => Access,
  invalidate: { clear: () => void, zip: () => void, pdf: () => void },
) {
  const isExternalTicketMode = computed(() => archiveAccessMode.value === 'external-ticket')
  const showSelectionStatus = computed(() => archiveAccessMode.value === 'internal')

  watch([archiveAccessMode, access], ([mode, next], [previousMode, previous]) => {
    const lostRead = next.epoch !== previous.epoch || (previous.verified && !next.verified)
      || (previous.search && !next.search) || (previous.read && !next.read)
    const clear = mode !== previousMode || (mode !== 'external-ticket' && lostRead)
    if (clear || (previous.zip && !next.zip)) { invalidate.zip() }
    if (clear || (previous.pdf && !next.pdf)) { invalidate.pdf() }
    if (clear) { invalidate.clear() }
  }, { flush: 'sync' })

  return { isExternalTicketMode, showSelectionStatus }
}
