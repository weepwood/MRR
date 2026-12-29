import { afterEach, expect, it, vi } from 'vitest'
import { createMemoryHistory, createRouter } from 'vue-router'
import { clearExternalArchiveSession, externalArchiveSession, getExternalArchiveContext } from '@/api/modules/external-archive'
import { archiveAccessMode, setArchiveAccessMode } from '@/utils/archive-access-mode'
import { setupRoutes } from './guards'

vi.mock('@/api/modules/external-archive', async importOriginal => ({
  ...await importOriginal<typeof import('@/api/modules/external-archive')>(),
  getExternalArchiveContext: vi.fn(),
}))

const context = vi.mocked(getExternalArchiveContext)
const granted = { code: 200, message: 'ok', data: { cases: [{ bah: '000001' }], clientId: 'mock', externalUserId: 'mock', allowDownload: false, expiresIn: 60 } }

function createNavigation() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { name: 'archive', path: '/archive', component: {} },
      { name: 'externalArchive', path: '/archive/external', component: {} },
      { name: 'publicStatus', path: '/status', component: {} },
    ],
  })
  setupRoutes(router)
  return router
}

afterEach(() => {
  context.mockReset()
  clearExternalArchiveSession()
  setArchiveAccessMode('internal')
})

it('离开调阅入口后旧授权不能恢复外调状态', async () => {
  const router = createNavigation()
  let resolve!: (result: typeof granted) => void
  context.mockImplementationOnce(() => new Promise((done) => { resolve = done }))
  const old = router.push('/archive?external=ticket')
  await vi.waitFor(() => expect(context).toHaveBeenCalledOnce())
  await router.push('/status')
  expect(context.mock.calls[0][0]?.signal?.aborted).toBe(true)
  resolve(granted)
  await old
  expect(router.currentRoute.value.name).toBe('publicStatus')
  expect(externalArchiveSession.value).toBeNull()
  expect(archiveAccessMode.value).toBe('internal')
})

it('旧入口迟到拒绝不能清空已核验的新会话或重定向', async () => {
  const router = createNavigation()
  let reject!: (reason: Error) => void
  context.mockImplementationOnce(() => new Promise((_, fail) => { reject = fail }))
  const old = router.push('/archive?id=external-ticket')
  await vi.waitFor(() => expect(context).toHaveBeenCalledOnce())
  context.mockResolvedValueOnce(granted)
  await router.push('/archive?external=ticket')
  reject(new Error('expired'))
  await old
  expect(router.currentRoute.value.fullPath).toBe('/archive?external=ticket')
  expect(externalArchiveSession.value).toEqual(granted.data)
  expect(archiveAccessMode.value).toBe('external-ticket')
})

it('空授权拒绝访问，只保留定位参数，不转发票据', async () => {
  const router = createNavigation()
  context.mockResolvedValueOnce({ ...granted, data: { ...granted.data, cases: [] } })
  await router.push('/archive?external=ticket&ticket=synthetic&bah=000001&sjh=000002')
  expect(router.currentRoute.value.name).toBe('externalArchive')
  expect(router.currentRoute.value.query).toEqual({ bah: '000001', sjh: '000002' })
  expect(externalArchiveSession.value).toBeNull()
  expect(archiveAccessMode.value).toBe('internal')
})

it('重新选择当前页面时也取消在途的调阅授权', async () => {
  const router = createNavigation()
  await router.push('/status')
  let resolve!: (result: typeof granted) => void
  context.mockImplementationOnce(() => new Promise((done) => { resolve = done }))
  const old = router.push('/archive?external=ticket')
  await vi.waitFor(() => expect(context).toHaveBeenCalledOnce())
  await router.push('/status')
  resolve(granted)
  await old
  expect(router.currentRoute.value.path).toBe('/status')
  expect(externalArchiveSession.value).toBeNull()
  expect(archiveAccessMode.value).toBe('internal')
})

it('授权已过期时不能进入外部影像模式', async () => {
  const router = createNavigation()
  context.mockResolvedValueOnce({ ...granted, data: { ...granted.data, expiresIn: 0 } })
  await router.push('/archive?external=ticket')
  expect(router.currentRoute.value.name).toBe('externalArchive')
  expect(externalArchiveSession.value).toBeNull()
  expect(archiveAccessMode.value).toBe('internal')
})

it('外调复核期间授权换成其他病案时不得进入阅片页', async () => {
  const router = createNavigation()
  context.mockResolvedValueOnce(granted)
  await router.push('/archive?external=ticket&bah=000002')
  expect(router.currentRoute.value.name).toBe('externalArchive')
  expect(router.currentRoute.value.query).toEqual({ bah: '000002' })
  expect(externalArchiveSession.value).toBeNull()
  expect(archiveAccessMode.value).toBe('internal')
})
