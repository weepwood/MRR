import type { Pinia } from 'pinia'
import type { Router } from 'vue-router'
import { expect, it, vi } from 'vitest'
import { setArchiveAccessMode } from './archive-access-mode'
import { installArchiveWatermark } from './archive-watermark-installer'
import { SYSTEM_SETTINGS_UPDATED_EVENT } from './system-settings'

const { load, user } = vi.hoisted(() => ({
  load: vi.fn(),
  user: { account: 'sample', sessionEpoch: 1, profile: {} },
}))
vi.mock('@/api/modules/external-archive', () => ({ externalArchiveSession: { value: { externalUserId: 'HIS-operator' } } }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => user }))
vi.mock('./system-settings', () => ({
  createDefaultSystemSettings: () => ({ archiveWatermarkEnabled: true, archiveWatermarkOpacity: 14 }),
  loadEffectiveSystemSettings: load,
  SYSTEM_SETTINGS_UPDATED_EVENT: 'mock-settings-change',
  SYSTEM_SETTINGS_STORAGE_KEY: 'mock-settings',
  readLocalSystemSettings: vi.fn(),
}))
vi.mock('./archive-watermark', () => ({
  ARCHIVE_WATERMARK_BACKGROUND_SIZE: '200px',
  resolveArchiveWatermarkUserId: () => user.account,
  formatArchiveWatermarkTime: () => '12:30',
  createArchiveWatermarkDataUrl: (name: string) => `/mock/${name}.png`,
}))

it('只合并已显示水印的内部翻页，同步新会话与病案，离开后不再刷新', async () => {
  vi.useFakeTimers()
  const settings = { archiveWatermarkEnabled: true, archiveWatermarkOpacity: 14 }
  load.mockResolvedValue({ settings })
  const currentRoute = { value: { path: '/archive', query: { bah: '1' } as Record<string, string> } }
  let after!: (to: typeof currentRoute.value, from: typeof currentRoute.value) => void
  const router = { currentRoute, afterEach: (fn: typeof after) => { after = fn } }
  function go(page: string, bah = '1', path = '/archive') {
    const from = currentRoute.value
    currentRoute.value = { path, query: { bah, page } }
    after(currentRoute.value, from)
  }
  const mark = () => document.querySelector<HTMLElement>('[data-archive-watermark]')
  try {
    installArchiveWatermark(router as unknown as Router, {} as Pinia)
    await vi.advanceTimersByTimeAsync(0)
    expect(mark()?.style.backgroundImage).toContain('sample.png')
    for (let i = 2; i < 30; i++) { go(String(i)) }
    expect(load).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(1000)
    expect(load).toHaveBeenCalledTimes(2)
    go('30')
    go('1', '2')
    expect(load).toHaveBeenCalledTimes(3)
    await vi.advanceTimersByTimeAsync(1000)
    expect(load).toHaveBeenCalledTimes(3)
    user.sessionEpoch++
    user.account = 'second'
    go('2', '2')
    await vi.advanceTimersByTimeAsync(0)
    expect(load).toHaveBeenCalledTimes(4)
    expect(mark()?.style.backgroundImage).toContain('second.png')
    window.dispatchEvent(new CustomEvent(SYSTEM_SETTINGS_UPDATED_EVENT, { detail: { ...settings, archiveWatermarkEnabled: false } }))
    expect(mark()).toBeNull()
    go('3', '2')
    expect(load).toHaveBeenCalledTimes(5)
    await vi.advanceTimersByTimeAsync(0)
    go('4', '2')
    setArchiveAccessMode('external-ticket')
    go('5', '2')
    currentRoute.value.query.userid = 'untrusted-route-value'
    expect(load).toHaveBeenCalledTimes(5)
    window.dispatchEvent(new CustomEvent(SYSTEM_SETTINGS_UPDATED_EVENT, { detail: { ...settings, archiveWatermarkEnabled: false } }))
    await vi.advanceTimersByTimeAsync(0)
    expect(mark()?.style.backgroundImage).toContain('HIS-operator.png')
    setArchiveAccessMode('internal')
    go('5', '2', '/archive/embed')
    expect(load).toHaveBeenCalledTimes(6)
    go('6', '2', '/archive/embed')
    expect(load).toHaveBeenCalledTimes(7)
    go('', '', '/home')
    await vi.advanceTimersByTimeAsync(61000)
    expect(mark()).toBeNull()
    expect(load).toHaveBeenCalledTimes(7)
  }
  finally {
    go('', '', '/home')
    setArchiveAccessMode('internal')
    vi.useRealTimers()
  }
})
