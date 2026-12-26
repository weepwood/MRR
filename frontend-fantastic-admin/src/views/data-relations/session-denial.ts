import { useUserStore } from '@/store/modules/user'
import { isSessionAccessDenied } from '@/utils/session-access-denied'

/** 切换记录不使同一会话的拒绝失效，换号后则不能清理新账号的数据。 */
export function captureDenialHandler(clearDenied: () => void) {
  const session = useUserStore()
  const epoch = session.sessionEpoch
  const token = session.token
  return (error: unknown) => {
    if (session.sessionEpoch !== epoch || session.token !== token || !isSessionAccessDenied(error)) { return false }
    clearDenied()
    return true
  }
}
