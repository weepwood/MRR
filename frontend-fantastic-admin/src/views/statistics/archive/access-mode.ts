import type { ArchiveAccessMode } from '@/utils/archive-access-mode'

export type { ArchiveAccessMode } from '@/utils/archive-access-mode'
export { archiveAccessMode, setArchiveAccessMode } from '@/utils/archive-access-mode'

export function resolveArchiveAccessMode(
  explicitMode: 'internal' | 'external-ticket' = 'internal',
  runtimeMode = '',
): ArchiveAccessMode {
  if (explicitMode === 'external-ticket' || runtimeMode === 'external-ticket') {
    return 'external-ticket'
  }
  return runtimeMode === 'archive-legacy' ? 'archive-legacy' : 'internal'
}

export function isExternalArchiveAccessMode(mode: ArchiveAccessMode): boolean {
  return mode !== 'internal'
}

export function shouldShowArchiveSearchCard(mode: ArchiveAccessMode): boolean {
  return !isExternalArchiveAccessMode(mode)
}

export function canRenderArchiveRoute(routeName: unknown, mode: ArchiveAccessMode): boolean {
  return routeName === 'archive' && isExternalArchiveAccessMode(mode)
}
