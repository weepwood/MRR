import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import * as api from '@/api/modules/settings'
import {
  createDefaultSystemSettings,
  loadArchiveDefaults,
  loadEffectiveSystemSettings,
  readLocalSystemSettings,
  SYSTEM_SETTINGS_STORAGE_KEY,
  SYSTEM_SETTINGS_UPDATED_EVENT,
  writeLocalSystemSettings,
} from '../system-settings'

vi.mock('@/api/modules/settings', () => ({ getSystemSettings: vi.fn(), getArchiveSettings: vi.fn() }))

type SettingsResponse = Awaited<ReturnType<typeof api.getSystemSettings>>
const respond = (data: Record<string, string>) => ({ code: 200, data } as unknown as SettingsResponse)

/**
 * 读取来源契约。
 *
 * 只读消费者（档案袋、水印、患者页、页面标题）在后端不可用时要能降级到缓存或默认值，
 * 但设置页只能以服务器读取成功的数据作为「可保存基线」。两类调用方共用同一个加载器，
 * 因此加载器必须如实报告服务器是否可达，而不是把失败吞成一次普通的回退。
 */
describe('loadEffectiveSystemSettings 读取来源', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    localStorage.clear()
  })
  afterEach(() => localStorage.clear())

  it('服务器返回设置：来源为 server，并标记服务器可达', async () => {
    vi.mocked(api.getSystemSettings).mockResolvedValueOnce(respond({ systemName: '服务器名称', developerModeEnabled: 'false' }))
    const result = await loadEffectiveSystemSettings()
    expect(result.source).toBe('server')
    expect(result.serverReachable).toBe(true)
    expect(result.settings.systemName).toBe('服务器名称')
  })

  it('请求失败：回退到本地缓存，但明确标记服务器不可达', async () => {
    localStorage.setItem(SYSTEM_SETTINGS_STORAGE_KEY, JSON.stringify({ ...createDefaultSystemSettings(), systemName: '缓存名称', developerModeEnabled: true }))
    vi.mocked(api.getSystemSettings).mockRejectedValueOnce(new Error('network'))
    const result = await loadEffectiveSystemSettings()
    expect(result.source).toBe('local')
    expect(result.serverReachable).toBe(false)
    expect(result.settings.systemName).toBe('缓存名称')
  })

  it('请求失败且没有缓存：回退到默认值，同样标记服务器不可达', async () => {
    vi.mocked(api.getSystemSettings).mockRejectedValueOnce(new Error('network'))
    const result = await loadEffectiveSystemSettings()
    expect(result.source).toBe('default')
    expect(result.serverReachable).toBe(false)
  })

  it('服务器可达但尚无任何设置（全新部署）：标记可达，只读消费者仍可用缓存', async () => {
    localStorage.setItem(SYSTEM_SETTINGS_STORAGE_KEY, JSON.stringify({ ...createDefaultSystemSettings(), systemName: '缓存名称' }))
    vi.mocked(api.getSystemSettings).mockResolvedValueOnce(respond({}))
    const result = await loadEffectiveSystemSettings()
    expect(result.serverReachable).toBe(true)
    expect(result.source).toBe('local')
  })
  it('保存关闭身份证显示与复制后，旧读取不得覆盖或广播旧开关', async () => {
    let resolve!: (value: SettingsResponse) => void
    vi.mocked(api.getSystemSettings).mockReturnValueOnce(new Promise((yes) => { resolve = yes }))
    const pending = loadEffectiveSystemSettings()
    await vi.waitFor(() => expect(api.getSystemSettings).toHaveBeenCalledOnce())
    const newest = { ...createDefaultSystemSettings(), systemName: '已保存配置' }
    writeLocalSystemSettings(newest)
    const listener = vi.fn()
    window.addEventListener(SYSTEM_SETTINGS_UPDATED_EVENT, listener)
    try {
      resolve(respond({ systemName: '旧配置', patientIdCardRevealEnabled: 'true', patientIdCardCopyEnabled: 'true' }))
      const result = await pending
      expect(result.settings).toEqual(newest)
      expect(result.serverReachable).toBe(false)
      expect(readLocalSystemSettings()).toEqual(newest)
      expect(listener).not.toHaveBeenCalled()
    }
    finally { window.removeEventListener(SYSTEM_SETTINGS_UPDATED_EVENT, listener) }
  })
  it('后发请求先完成时，前发请求不得覆盖最新成功结果', async () => {
    let resolve!: (value: SettingsResponse) => void
    vi.mocked(api.getSystemSettings).mockReturnValueOnce(new Promise((yes) => { resolve = yes })).mockResolvedValueOnce(respond({ systemName: '新配置' }))
    const pending = loadEffectiveSystemSettings()
    await vi.waitFor(() => expect(api.getSystemSettings).toHaveBeenCalledOnce())
    const latest = await loadEffectiveSystemSettings()
    resolve(respond({ systemName: '旧配置' }))
    const old = await pending
    expect(latest.source).toBe('server')
    expect(old.settings.systemName).toBe('新配置')
    expect(old.serverReachable).toBe(false)
    expect(readLocalSystemSettings()?.systemName).toBe('新配置')
  })
  it('请求失败时按完成时的最新缓存降级，而不是请求开始时的缓存', async () => {
    localStorage.setItem(SYSTEM_SETTINGS_STORAGE_KEY, JSON.stringify({ ...createDefaultSystemSettings(), patientIdCardCopyEnabled: true }))
    let reject!: (value: Error) => void
    vi.mocked(api.getSystemSettings).mockReturnValueOnce(new Promise((_, no) => { reject = no }))
    const pending = loadEffectiveSystemSettings()
    await vi.waitFor(() => expect(api.getSystemSettings).toHaveBeenCalledOnce())
    writeLocalSystemSettings(createDefaultSystemSettings())
    reject(new Error('synthetic'))
    expect((await pending).settings.patientIdCardCopyEnabled).toBe(false)
  })
  it('另一标签页修改本地缓存后，旧请求不得回写', async () => {
    let resolve!: (value: SettingsResponse) => void
    vi.mocked(api.getSystemSettings).mockReturnValueOnce(new Promise((yes) => { resolve = yes }))
    const pending = loadEffectiveSystemSettings()
    await vi.waitFor(() => expect(api.getSystemSettings).toHaveBeenCalledOnce())
    localStorage.setItem(SYSTEM_SETTINGS_STORAGE_KEY, JSON.stringify({ ...createDefaultSystemSettings(), systemName: '另一标签页配置' }))
    resolve(respond({ systemName: '旧配置' }))
    const result = await pending
    expect(result.serverReachable).toBe(false)
    expect(result.settings.systemName).toBe('另一标签页配置')
    expect(readLocalSystemSettings()?.systemName).toBe('另一标签页配置')
  })

  it('较新的读取晚于较早读取完成时仍可正常更新配置', async () => {
    let first!: (value: SettingsResponse) => void
    let second!: (value: SettingsResponse) => void
    vi.mocked(api.getSystemSettings).mockReturnValueOnce(new Promise((yes) => { first = yes })).mockReturnValueOnce(new Promise((yes) => { second = yes }))
    const a = loadEffectiveSystemSettings()
    await vi.waitFor(() => expect(api.getSystemSettings).toHaveBeenCalledOnce())
    const b = loadEffectiveSystemSettings()
    await vi.waitFor(() => expect(api.getSystemSettings).toHaveBeenCalledTimes(2))
    first(respond({ systemName: '第一份' }))
    expect((await a).source).toBe('server')
    second(respond({ systemName: '第二份' }))
    expect((await b).source).toBe('server')
    expect(readLocalSystemSettings()?.systemName).toBe('第二份')
  })
  it('本地存储写入失败时，迟到请求仍不能恢复已关闭的开关', async () => {
    localStorage.setItem(SYSTEM_SETTINGS_STORAGE_KEY, JSON.stringify({ ...createDefaultSystemSettings(), patientIdCardCopyEnabled: true }))
    let resolve!: (value: SettingsResponse) => void
    vi.mocked(api.getSystemSettings).mockReturnValueOnce(new Promise((yes) => { resolve = yes }))
    const pending = loadEffectiveSystemSettings()
    await vi.waitFor(() => expect(api.getSystemSettings).toHaveBeenCalledOnce())
    const setItem = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('synthetic storage quota') })
    try {
      writeLocalSystemSettings(createDefaultSystemSettings())
      resolve(respond({ patientIdCardCopyEnabled: 'true' }))
      expect((await pending).settings.patientIdCardCopyEnabled).toBe(false)
    }
    finally { setItem.mockRestore() }
  })
})

describe('普通阅片者读取展示默认值', () => {
  beforeEach(() => { vi.resetAllMocks() })
  afterEach(() => { localStorage.clear() })

  it('只调用阅读接口，缺省展示项不继承旧值，也不发布局部数据到全局缓存', async () => {
    const cached = { ...createDefaultSystemSettings(), archiveThumbnailSize: 300, archiveWatermarkOpacity: 25 }
    localStorage.setItem(SYSTEM_SETTINGS_STORAGE_KEY, JSON.stringify(cached))
    vi.mocked(api.getArchiveSettings).mockResolvedValueOnce(respond({ archiveAutoFit: 'false', archiveWatermarkOpacity: '5' }))
    const result = await loadArchiveDefaults(false)
    expect(result.source).toBe('server')
    expect(result.settings).toMatchObject({ archiveAutoFit: false, archiveThumbnailSize: 200, archiveWatermarkOpacity: 25 })
    expect(api.getSystemSettings).not.toHaveBeenCalled()
    expect(readLocalSystemSettings()).toEqual(cached)
  })

  it('区分全院尚无覆盖值与无法读取时暂用本机缓存', async () => {
    localStorage.setItem(SYSTEM_SETTINGS_STORAGE_KEY, JSON.stringify({ archiveThumbnailSize: 300 }))
    vi.mocked(api.getArchiveSettings).mockResolvedValueOnce(respond({})).mockRejectedValueOnce(new Error('offline'))
    expect(await loadArchiveDefaults(false)).toMatchObject({ source: 'default', settings: { archiveThumbnailSize: 200 } })
    expect(await loadArchiveDefaults(false)).toMatchObject({ source: 'local', settings: { archiveThumbnailSize: 300 } })
  })
})
