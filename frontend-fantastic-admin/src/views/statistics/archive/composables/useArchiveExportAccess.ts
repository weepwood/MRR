import { getCurrentScope, watch } from 'vue'
import { useUserStore } from '@/store/modules/user'
import { archiveAccessMode } from '@/utils/archive-access-mode'
import { checkSessionPermission } from '@/utils/permission'

type Format = 'ZIP' | 'PDF'

// 静态演示使用浏览器内置的 Dev User，会话没有真实后端用户主键。
// 生产会话仍必须在交付前刷新服务端权限，演示会话只做本地共享会话复核。
const isDemoMode = import.meta.env.VITE_APP_DEMO_MODE

/** 权限变动立即收起任务。跨标签页的 storage 事件可能晚于文件返回，交付前再读一次共享令牌。 */
export function useArchiveExportAccess(format: () => Format | undefined, dismiss: () => void) {
  const user = useUserStore()
  function allowed(kind = format()) {
    const has = (key: string) => checkSessionPermission(user.profile?.roleCode, user.permissions, key)
    return archiveAccessMode.value === 'internal' && user.isSessionVerified && has('record:read')
      && !!kind && has(kind === 'PDF' ? 'record:pdf:export' : 'record:download')
  }

  if (getCurrentScope()) {
    watch([() => user.sessionEpoch, () => user.token, () => allowed()], ([epoch, token, valid], [oldEpoch, oldToken]) => {
      if (!valid || epoch !== oldEpoch || token !== oldToken) { dismiss() }
    }, { flush: 'sync' })
  }
  const ownsSession = (kind?: Format) => allowed(kind) && user.sharedSessionIsCurrent()
  async function revalidate() {
    if (!ownsSession() || (!isDemoMode && !await user.refreshOutputPermissions()) || !ownsSession()) {
      throw new Error('无法确认当前导出权限，请重新核对后再试')
    }
  }
  return Object.assign(ownsSession, { revalidate })
}
