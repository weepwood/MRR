import type { ToolbarItemId } from './toolbar-registry'
import type { ExternalArchiveSession } from '@/api/modules/external-archive'
import { archiveAccessMode } from '@/utils/archive-access-mode'

// 外部会话只使用阅读工具。即使浏览器保存了旧布局，也不能带回内部操作。
const readingTools: readonly ToolbarItemId[] = ['zoom', 'fit', 'rotate', 'magnifier', 'enhance', 'mode']

export function canUseReaderTool(id: ToolbarItemId) {
  return archiveAccessMode.value === 'internal' || readingTools.includes(id)
}

export function allowsExternalZip(session: Pick<ExternalArchiveSession, 'allowDownload' | 'history'> | null) {
  return archiveAccessMode.value === 'external-ticket' && session?.allowDownload === true
    && (session.history === false || session.history === undefined)
}
