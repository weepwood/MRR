import { flushPromises, shallowMount } from '@vue/test-utils'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import Browser from './index.vue'

const api = vi.hoisted(() => ({
  getNginxBrowserServers: vi.fn(),
  browseNginxDirectory: vi.fn(),
  fetchNginxBrowserFile: vi.fn(),
}))
const message = vi.hoisted(() => ({ warning: vi.fn(), error: vi.fn() }))
const showFileInTab = vi.hoisted(() => vi.fn())
vi.mock('@/api/modules/nginx-browser', () => api)
vi.mock('@/store/modules/menu', () => ({ useMenuStore: () => ({ hasWorkspaceSwitch: () => false }) }))
vi.mock('element-plus', () => ({ ElMessage: message }))
vi.mock('./opened-files', () => ({
  FILE_LIMIT_MESSAGE: 'too large',
  NGINX_BROWSER_MAX_FILE_BYTES: 100,
  availableFileTabBytes: () => 80,
  showFileInTab,
}))
const image = { name: 'demo.png', path: 'a/demo.png', directory: false, size: 42 }
const folder = { ...image, path: 'v1.2/', name: 'v1.2', directory: true }
const text = { ...image, name: 'demo.txt', path: 'demo.txt' }

interface BrowserState {
  loading: boolean
  addressInput: string
  error: string
  selectedEntry?: typeof image
  page?: { server: string, offset: number }
  breadcrumbs: { path: string }[]
  navigate: (path: string) => void
  openEntry: (file: typeof image) => void
  selectEntry: (file: typeof image) => void
  changeServer: (server: string) => void
  jumpToPage: (page: number) => void
  goBack: () => void
  goUp: () => void
  refresh: () => void
  previewVisible: boolean
  previewUrl: string
  previewFailed: boolean
  readFile: (file: typeof image, action: 'open' | 'download') => Promise<void>
}
let wrapper: ReturnType<typeof shallowMount>
let state: BrowserState
const revoke = vi.fn()
const browse = api.browseNginxDirectory
const fetchFile = api.fetchNginxBrowserFile
function directory(query: { path: string, server: string, offset: number, limit: number }) {
  return { data: { ...query, totalEntries: 400, entries: [folder, image], loadedBytes: 42 } }
}
async function mountPage() {
  wrapper = shallowMount(Browser, { global: { stubs: { MrrPageShell: { template: '<section><slot /></section>' } } } })
  state = wrapper.vm as unknown as BrowserState
  await flushPromises()
}
beforeEach(() => {
  vi.resetAllMocks()
  vi.stubGlobal('URL', class extends URL {
    static createObjectURL = () => 'blob:demo'
    static revokeObjectURL = revoke
  })
  api.getNginxBrowserServers.mockResolvedValue({ data: [
    { key: 'spare', configured: true },
    { key: 'default', configured: true },
    { key: 'off', configured: false },
  ] })
  browse.mockImplementation(directory)
  fetchFile.mockResolvedValue(new Blob(['demo'], { type: 'text/plain' }))
})
afterEach(() => {
  wrapper?.unmount()
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

it('uses the configured default, validates pages and discards history on node switch', async () => {
  await mountPage()
  expect(state.page?.server).toBe('default')
  state.changeServer('off')
  for (const page of [0, 1, 1.5, 3]) { state.jumpToPage(page) }
  expect(browse).toHaveBeenCalledTimes(1)
  state.jumpToPage(2)
  await flushPromises()
  expect(state.page?.offset).toBe(200)
  state.navigate(' //a/b ')
  await flushPromises()
  expect(state.breadcrumbs.map(c => c.path)).toEqual(['', 'a/', 'a/b/'])
  state.goUp()
  await flushPromises()
  expect(state.addressInput).toBe('a/')
  state.goBack()
  await flushPromises()
  expect(state.addressInput).toBe('a/b/')
  state.changeServer('spare')
  await flushPromises()
  state.goBack()
  expect(state.page).toMatchObject({ server: 'spare', offset: 0, path: '' })
})

it('locates a pasted file across pages and enters a folder containing dots', async () => {
  await mountPage()
  browse.mockImplementationOnce(q => ({ data: { ...q, totalEntries: 3, entries: [folder] } }))
  state.navigate('/a/demo.png')
  await flushPromises()
  expect(state.selectedEntry).toEqual(image)
  expect(state.page?.offset).toBe(1)
  state.navigate('v1.2')
  await flushPromises()
  expect(state.addressInput).toBe('v1.2/')
  state.openEntry({ ...folder, path: 'child/' })
  await flushPromises()
  expect(state.addressInput).toBe('child/')
})

it('ignores a slow previous response and distinguishes transient errors from access loss', async () => {
  await mountPage()
  let finish!: () => void
  browse.mockImplementationOnce(q => new Promise((resolve) => { finish = () => resolve(directory(q)) }))
  state.navigate('old')
  const signal = browse.mock.calls.at(-1)![1]
  state.navigate('current')
  await flushPromises()
  finish()
  await flushPromises()
  expect(signal.aborted).toBe(true)
  expect(state.addressInput).toBe('current/')
  browse.mockRejectedValueOnce(new Error('private'))
  state.refresh()
  await flushPromises()
  expect(state.error).toContain('上次成功')
  expect(state.addressInput).toBe('current/')
  browse.mockRejectedValueOnce({ response: { status: 403 } })
  state.refresh()
  await flushPromises()
  expect(state.page).toBeUndefined()
  expect(state.error).toContain('没有文件浏览权限')
  expect(state.loading).toBe(false)
})

it('retries failed server discovery and cancels in-flight previews on unmount', async () => {
  api.getNginxBrowserServers.mockRejectedValueOnce({ code: 401 })
  await mountPage()
  expect(state.error).toContain('权限')
  state.refresh()
  await flushPromises()
  fetchFile.mockImplementationOnce(() => new Promise(() => {}))
  state.openEntry(image)
  expect(state.previewVisible).toBe(true)
  wrapper.unmount()
  expect(fetchFile.mock.calls[0][2].aborted).toBe(true)
})

it('reclaims preview URLs, surfaces oversized streams and avoids oversized reads', async () => {
  await mountPage()
  state.openEntry(image)
  await flushPromises()
  expect(state.previewUrl).toBe('blob:demo')
  state.selectEntry(text)
  expect(revoke).toHaveBeenCalledWith('blob:demo')
  expect(state.previewUrl).toBe('')
  fetchFile.mockRejectedValueOnce(new RangeError('preview size limit exceeded'))
  state.openEntry(image)
  await flushPromises()
  expect(state.previewFailed).toBe(true)
  state.openEntry({ ...image, size: 101 })
  await state.readFile({ ...text, size: 81 }, 'open')
  expect(fetchFile).toHaveBeenCalledTimes(2)
  expect(message.warning).toHaveBeenCalledTimes(3)
})

it('opens inline text without an opener and closes the new tab on failure', async () => {
  await mountPage()
  const tab = { opener: {}, close: vi.fn() }
  vi.spyOn(window, 'open').mockReturnValue(tab as unknown as Window)
  state.openEntry(text)
  await flushPromises()
  expect(tab.opener).toBeNull()
  expect(showFileInTab).toHaveBeenCalledWith(tab, expect.any(Blob))
  fetchFile.mockRejectedValueOnce(new Error('private'))
  await state.readFile(text, 'open')
  expect(tab.close).toHaveBeenCalledOnce()
  expect(message.error).toHaveBeenCalledWith('文件读取失败，请重试。')
})

it('downloads with the entry name and releases the temporary URL after the grace period', async () => {
  await mountPage()
  vi.useFakeTimers()
  const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
  await state.readFile(text, 'download')
  expect(click.mock.contexts[0]).toMatchObject({ download: text.name })
  expect(revoke).not.toHaveBeenCalled()
  vi.advanceTimersByTime(60_000)
  expect(revoke).toHaveBeenCalledWith('blob:demo')
})
