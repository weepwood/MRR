import type { ComputedRef, InjectionKey } from 'vue'
import type { ArchiveScrollbarMode } from '../composables/useArchiveLocalPreferences'

export const archiveScrollbarModeKey: InjectionKey<ComputedRef<ArchiveScrollbarMode>> = Symbol('archive-scrollbar-mode')
