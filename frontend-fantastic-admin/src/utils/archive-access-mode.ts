import { readonly, ref } from 'vue'

export type ArchiveAccessMode = 'internal' | 'external-ticket' | 'archive-legacy'

const currentArchiveAccessMode = ref<ArchiveAccessMode>('internal')

export const archiveAccessMode = readonly(currentArchiveAccessMode)

export function setArchiveAccessMode(mode: ArchiveAccessMode): void {
  currentArchiveAccessMode.value = mode
  if (typeof document === 'undefined') {
    return
  }
  if (mode === 'internal') {
    delete document.documentElement.dataset.mrrAccessMode
  }
  else {
    document.documentElement.dataset.mrrAccessMode = mode
  }
}
