import { shallowMount } from '@vue/test-utils'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import Login from './login.vue'

const probe = vi.hoisted(() => vi.fn())
const push = vi.hoisted(() => vi.fn())
const copy = vi.hoisted(() => vi.fn())
const query = vi.hoisted(() => ({ session: 'expired', redirect: '/home', mode: 'login' }))
vi.mock('vue-router', () => ({ useRoute: () => ({ query }), useRouter: () => ({ push }) }))
vi.mock('@/store/modules/settings', () => ({ useSettingsStore: () => ({ settings: { home: { fullPath: '/default' } } }) }))
vi.mock('@/api/modules/client-environment', () => ({ getPublicClientEnvironment: probe }))
vi.mock('@/api/modules/login-page-settings', () => ({
  DEFAULT_LOGIN_PAGE_SETTINGS: { systemName: 'initial' },
  getPublicLoginPageSettings: async () => ({ systemName: 'updated', loginFeatureEnabled: true }),
  LOGIN_PAGE_SETTINGS_UPDATED_EVENT: 'demo-copy-update',
}))
vi.mock('@/utils/copy-text', () => ({ copyText: copy }))
vi.mock('@/components/AccountForm/LoginForm.vue', () => ({ default: { name: 'LoginForm', template: '<form />' } }))
vi.mock('@/components/AccountForm/RegisterForm.vue', () => ({ default: { name: 'RegisterForm', template: '<form />' } }))
vi.mock('@/components/SystemAdminContactPopover/index.vue', () => ({ default: { template: '<aside />' } }))

interface State {
  account: string
  environmentOpen: boolean
  localCurrentTime: string
  clientProbe: { reachable: boolean } | null
  sessionNotice?: { type: string }
  showRegister: (name: string) => void
  handleRegistrationSubmitted: (name: string) => void
  handleLogin: () => void
  openEnvironmentForKeyboard: () => void
  closeEnvironmentForKeyboard: () => void
  onEnvironmentPopoverShow: () => void
  copyEnvironmentReport: () => Promise<void>
}
let wrapper: ReturnType<typeof shallowMount>
let state: State
async function render() {
  wrapper = shallowMount(Login, {
    global: {
      stubs: { FaCopyright: true, FaIcon: true, MrrTooltip: true, ElAlert: true, ElIcon: true, ElPopover: true },
    },
  })
  state = wrapper.vm as unknown as State
  await vi.advanceTimersByTimeAsync(0)
}
beforeEach(() => {
  vi.useFakeTimers()
  vi.stubGlobal('__SYSTEM_INFO__', { product: { version: '1.0' } })
  vi.resetAllMocks()
  probe.mockResolvedValue({ reachable: true })
  query.session = 'expired'
})
afterEach(() => {
  wrapper?.unmount()
  document.body.replaceChildren()
  vi.unstubAllGlobals()
  vi.useRealTimers()
})

it('keeps a trimmed account across registration and returns to the selected destination', async () => {
  await render()
  expect(state.sessionNotice?.type).toBe('info')
  await wrapper.findAll('[role="tab"]')[1].trigger('click')
  expect(state.sessionNotice).toBeUndefined()
  state.showRegister(' demo ')
  state.handleRegistrationSubmitted(' ')
  expect(state.account).toBe('demo')
  state.handleLogin()
  expect(push).toHaveBeenCalledWith('/home')
})

it('applies live page settings and releases network, settings and clock listeners after unmount', async () => {
  query.session = 'unavailable'
  await render()
  expect(state.sessionNotice?.type).toBe('warning')
  expect(wrapper.get('h1').text()).toBe('updated')
  window.dispatchEvent(new CustomEvent('demo-copy-update', { detail: { systemName: 'updated again' } }))
  await nextTick()
  expect(wrapper.get('h1').text()).toBe('updated again')
  const time = state.localCurrentTime
  await vi.advanceTimersByTimeAsync(1000)
  expect(state.localCurrentTime).not.toBe(time)
  window.dispatchEvent(new Event('online'))
  await vi.advanceTimersByTimeAsync(0)
  const calls = probe.mock.calls.length
  expect(calls).toBeGreaterThan(1)
  wrapper.unmount()
  window.dispatchEvent(new Event('online'))
  await vi.advanceTimersByTimeAsync(60000)
  expect(probe).toHaveBeenCalledTimes(calls)
  expect(vi.getTimerCount()).toBe(0)
})

it('backs off after failures and stops retrying after recovery', async () => {
  probe.mockResolvedValueOnce({ reachable: false }).mockResolvedValueOnce({ reachable: false })
  await render()
  await vi.advanceTimersByTimeAsync(1999)
  expect(probe).toHaveBeenCalledOnce()
  await vi.advanceTimersByTimeAsync(4000)
  expect(probe).toHaveBeenCalledTimes(2)
  await vi.advanceTimersByTimeAsync(1)
  expect(state.clientProbe?.reachable).toBe(true)
  await vi.advanceTimersByTimeAsync(60000)
  expect(probe).toHaveBeenCalledTimes(3)
})

it('ignores a late probe after unmount and never starts another retry', async () => {
  let finish!: (value: unknown) => void
  probe.mockImplementationOnce(() => new Promise((resolve) => { finish = resolve }))
  await render()
  window.dispatchEvent(new Event('online'))
  wrapper.unmount()
  finish({ reachable: false })
  await vi.advanceTimersByTimeAsync(10000)
  expect(state.clientProbe).toBeNull()
  expect(probe).toHaveBeenCalledOnce()
})

it('supports delayed keyboard focus and copying the environment report', async () => {
  await render()
  state.openEnvironmentForKeyboard()
  await nextTick()
  const panel = document.createElement('div')
  panel.id = 'login-environment-panel'
  panel.innerHTML = '<div class="environment-actions"><button>Copy</button></div>'
  document.body.append(panel)
  state.onEnvironmentPopoverShow()
  await nextTick()
  expect(document.activeElement).toBe(panel.querySelector('button'))
  await state.copyEnvironmentReport()
  expect(copy).toHaveBeenCalledWith(expect.any(String), expect.objectContaining({ success: expect.stringContaining('已复制') }))
  state.closeEnvironmentForKeyboard()
  expect(state.environmentOpen).toBe(false)
})
