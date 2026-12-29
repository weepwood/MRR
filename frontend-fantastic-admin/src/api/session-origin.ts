import { useUserStore } from '@/store/modules/user'

// Pin the caller before Axios schedules its asynchronous interceptors.
export function sessionOrigin() {
  const { token, sessionEpoch } = useUserStore()
  return { authOriginToken: token, authOriginEpoch: sessionEpoch, authSessionToken: token }
}
