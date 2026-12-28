import type { EffectiveSystemSettings } from '@/utils/system-settings'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, reactive } from 'vue'
import * as api from '@/api/modules/settings'
import { hasPermission } from '@/utils/session'
import { createDefaultSystemSettings, loadEffectiveSystemSettings, parseSystemSettings, serializeSystemSettings } from '@/utils/system-settings'
import { useUnifiedSettings } from '../useUnifiedSettings'

const { success, error, warning, info, confirm } = vi.hoisted(() => ({
  success: vi.fn(),
  error: vi.fn(),
  warning: vi.fn(),
  info: vi.fn(),
  confirm: vi.fn(),
}))
vi.mock('element-plus', () => ({ ElMessage: { success, error, warning, info } }))
vi.mock('@/ui/components/ActionDialog', () => ({ actionDialog: { confirm } }))
vi.mock('vue-router', () => ({
  useRoute: () => reactive({ query: {} }),
  useRouter: () => ({ replace: vi.fn().mockResolvedValue(undefined) }),
}))
vi.mock('@/utils/session', () => ({ hasPermission: vi.fn() }))
vi.mock('@/api/modules/settings', () => ({ saveSystemSettings: vi.fn() }))
vi.mock('@/utils/system-settings', async importOriginal => ({
  ...await importOriginal<typeof import('@/utils/system-settings')>(),
  loadEffectiveSystemSettings: vi.fn(),
}))

type State = ReturnType<typeof useUnifiedSettings>
type LoadResult = Awaited<ReturnType<typeof loadEffectiveSystemSettings>>

const serverSettings: EffectiveSystemSettings = { ...createDefaultSystemSettings(), systemName: '服务器名称', imageSource: 'oss' }
/** 本地缓存：开发者模式开着——正是读取失败后最不能被静默写回去的那类值。 */
const cachedSettings: EffectiveSystemSettings = { ...createDefaultSystemSettings(), systemName: '缓存名称', developerModeEnabled: true }

const fromServer = (): LoadResult => ({ settings: { ...serverSettings }, originals: serializeSystemSettings(serverSettings), source: 'server', serverReachable: true })
const serverDown = (): LoadResult => ({ settings: { ...cachedSettings }, source: 'local', serverReachable: false })
const serverEmpty = (): LoadResult => ({ settings: { ...cachedSettings }, source: 'local', serverReachable: true })

const wrappers: { unmount: () => void }[] = []
async function setup(first: LoadResult) {
  vi.mocked(loadEffectiveSystemSettings).mockResolvedValueOnce(first)
  let state!: State
  const wrapper = mount(defineComponent({
    setup() {
      state = useUnifiedSettings()
      return () => null
    },
  }))
  wrappers.push(wrapper)
  await flushPromises()
  return state
}

beforeEach(() => {
  vi.resetAllMocks()
  vi.mocked(hasPermission).mockReturnValue(true)
  vi.mocked(loadEffectiveSystemSettings).mockImplementation(async () => {
    const originals = { ...serializeSystemSettings(serverSettings), ...vi.mocked(api.saveSystemSettings).mock.lastCall?.[0] }
    return { settings: parseSystemSettings(originals), source: 'server', originals, serverReachable: true }
  })
  confirm.mockResolvedValue(undefined)
  vi.mocked(api.saveSystemSettings).mockResolvedValue({ data: undefined } as Awaited<ReturnType<typeof api.saveSystemSettings>>)
})
afterEach(() => wrappers.splice(0).forEach(wrapper => wrapper.unmount()))

describe('系统设置的可保存基线只来自服务器', () => {
  it('读取器异常时继续禁止写回，重试成功后才允许保存', async () => {
    const state = await setup(serverDown())
    vi.mocked(loadEffectiveSystemSettings).mockRejectedValueOnce(new Error('synthetic'))
    await state.handleReload()
    expect(error).toHaveBeenCalledWith('系统设置读取失败，当前内容未更新，请稍后重新加载')
    expect(state.loaded.value).toBe(false)
    expect(await state.handleSave()).toBe(false)
    expect(api.saveSystemSettings).not.toHaveBeenCalled()
    vi.mocked(loadEffectiveSystemSettings).mockResolvedValueOnce(fromServer())
    await state.handleReload()
    expect(state.loaded.value).toBe(true)
    expect(state.loadError.value).toBe('')
  })

  it.each([
    [{ systemAdminEmail: 'invalid' }, '系统管理员邮箱格式不正确'],
    [{ documentationUserGuideUrl: 'file:///invalid' }, '用户使用手册链接仅允许 HTTP(S) 地址或以 / 开头的站内路径'],
    [{ archiveIpMaxChanges: 21 }, '每日 IP 切换次数必须是 0 到 20 之间的整数'],
  ] as const)('校验失败时不确认、不写入，纠正后允许保存 %o', async (invalid, message) => {
    const state = await setup(fromServer())
    Object.assign(state.settings.value, invalid)
    expect(await state.handleSave()).toBe(false)
    expect(warning).toHaveBeenCalledWith(message)
    expect(confirm).not.toHaveBeenCalled()
    expect(api.saveSystemSettings).not.toHaveBeenCalled()
    Object.assign(state.settings.value, serverSettings, { archiveIpMaxChanges: 20 })
    expect(await state.handleSave()).toBe(true)
    expect(api.saveSystemSettings).toHaveBeenCalledWith({ archiveIpMaxChanges: '20' }, { archiveIpMaxChanges: '3' })
  })

  it('首次读取失败：不显示缓存值、不算修改、任何保存都不发请求', async () => {
    const state = await setup(serverDown())

    expect(state.loaded.value).toBe(false)
    expect(state.loadError.value).not.toBe('')
    expect(state.settings.value.developerModeEnabled).toBe(false)
    expect(state.settings.value.systemName).not.toBe('缓存名称')

    state.settings.value.systemShortName = '改动'
    expect(state.isDirty.value).toBe(false)
    expect(await state.handleSave()).toBe(false)
    expect(await state.handleSave({ confirmChanges: false })).toBe(false)
    expect(api.saveSystemSettings).not.toHaveBeenCalled()
  })

  it('重新加载成功后恢复：变更清单与实际提交一致', async () => {
    const state = await setup(serverDown())
    vi.mocked(loadEffectiveSystemSettings).mockResolvedValueOnce(fromServer())
    await state.handleReload()

    expect(state.loaded.value).toBe(true)
    expect(state.loadError.value).toBe('')
    expect(state.settings.value.systemName).toBe('服务器名称')
    expect(success).toHaveBeenCalledWith('设置已重新加载')

    state.settings.value.systemShortName = '改动'
    expect(state.changedKeys.value).toEqual(['systemShortName'])
    expect(await state.handleSave()).toBe(true)
    expect(api.saveSystemSettings).toHaveBeenCalledWith({ systemShortName: '改动' }, { systemShortName: 'MRR' })
  })

  it('已读取成功后再次重新加载失败：保留当前表单与基线，不报成功', async () => {
    const state = await setup(fromServer())
    vi.mocked(loadEffectiveSystemSettings).mockResolvedValueOnce(serverDown())
    await state.handleReload()

    expect(success).not.toHaveBeenCalled()
    expect(error).toHaveBeenCalled()
    expect(state.loaded.value).toBe(true)
    expect(state.settings.value.systemName).toBe('服务器名称')
    expect(state.settings.value.developerModeEnabled).toBe(false)
    expect(state.isDirty.value).toBe(false)
  })

  it('服务器可达但为空（全新部署）：以默认值为基线，不采用本地缓存，可以保存', async () => {
    const state = await setup(serverEmpty())

    expect(state.loaded.value).toBe(true)
    expect(state.settings.value.systemName).toBe(createDefaultSystemSettings().systemName)
    expect(state.settings.value.developerModeEnabled).toBe(false)

    state.settings.value.systemShortName = '改动'
    expect(await state.handleSave()).toBe(true)
    expect(api.saveSystemSettings).toHaveBeenCalledWith({ systemShortName: '改动' }, { systemShortName: null })
  })

  it('读取完成前不把默认值当作修改，离开页面不会触发「保存并离开」', async () => {
    let resolve!: (value: LoadResult) => void
    vi.mocked(loadEffectiveSystemSettings).mockReturnValueOnce(new Promise((yes) => { resolve = yes }))
    let state!: State
    wrappers.push(mount(defineComponent({ setup() { state = useUnifiedSettings(); return () => null } })))

    expect(state.isDirty.value).toBe(false)
    resolve(fromServer())
    await flushPromises()
    expect(state.loaded.value).toBe(true)
  })
  it('保存确认期间重复调用仅提交一次', async () => {
    const state = await setup(fromServer())
    state.settings.value.systemShortName = '合成改动'
    let resolve!: () => void
    const decision = new Promise<void>((yes) => { resolve = yes })
    confirm.mockReturnValue(decision)
    const first = state.handleSave()
    const second = state.handleSave()
    resolve()
    await Promise.all([first, second])
    expect(confirm).toHaveBeenCalledTimes(1)
    expect(api.saveSystemSettings).toHaveBeenCalledTimes(1)
  })

  it('确认期间新增编辑不进入已经确认的提交', async () => {
    const state = await setup(fromServer())
    state.settings.value.systemShortName = '合成已确认'
    let resolve!: () => void
    confirm.mockReturnValueOnce(new Promise<void>((yes) => { resolve = yes }))
    const task = state.handleSave()
    state.settings.value.systemShortName = '合成未确认'
    resolve()
    expect(await task).toBe(false)
    expect(api.saveSystemSettings).not.toHaveBeenCalled()
    expect(state.isDirty.value).toBe(true)
    expect(state.settings.value.systemShortName).toBe('合成未确认')
  })

  it('确认保存期间不允许重载、恢复或丢弃草稿', async () => {
    const state = await setup(fromServer())
    state.settings.value.systemShortName = '合成草稿'
    let resolve!: () => void
    const decision = new Promise<void>((yes) => { resolve = yes })
    confirm.mockReturnValue(decision)
    const save = state.handleSave()
    const reload = state.handleReload()
    const reset = state.handleReset()
    state.discardUnsavedChanges()
    resolve()
    await Promise.all([save, reload, reset])
    expect(confirm).toHaveBeenCalledTimes(1)
    expect(loadEffectiveSystemSettings).toHaveBeenCalledTimes(2)
    expect(api.saveSystemSettings).toHaveBeenCalledExactlyOnceWith({ systemShortName: '合成草稿' }, { systemShortName: 'MRR' })
  })

  it('已确认开发者模式配置在第二次确认期间变化时拒绝提交', async () => {
    const state = await setup(fromServer())
    state.settings.value.developerModeEnabled = true
    state.settings.value.developerModeAllowedSources = '127.0.0.1'
    let resolve!: () => void
    confirm.mockResolvedValueOnce(undefined).mockReturnValueOnce(new Promise<void>((yes) => { resolve = yes }))
    const task = state.handleSave()
    await flushPromises()
    expect(confirm).toHaveBeenCalledTimes(2)
    state.settings.value.systemShortName = '合成未确认'
    resolve()
    expect(await task).toBe(false)
    expect(api.saveSystemSettings).not.toHaveBeenCalled()
  })

  it('组件销毁后迟到确认不会发起保存', async () => {
    const state = await setup(fromServer())
    state.settings.value.systemShortName = '合成草稿'
    let resolve!: () => void
    confirm.mockReturnValueOnce(new Promise<void>((yes) => { resolve = yes }))
    const task = state.handleSave()
    wrappers.pop()!.unmount()
    resolve()
    expect(await task).toBe(false)
    expect(api.saveSystemSettings).not.toHaveBeenCalled()
    expect(success).not.toHaveBeenCalled()
  })

  it('请求在途的新草稿不会被成功响应标为已保存', async () => {
    const state = await setup(fromServer())
    state.settings.value.systemShortName = '合成已提交'
    let resolve!: (value: Awaited<ReturnType<typeof api.saveSystemSettings>>) => void
    vi.mocked(api.saveSystemSettings).mockReturnValueOnce(new Promise((yes) => { resolve = yes }))
    const task = state.handleSave()
    await flushPromises()
    expect(api.saveSystemSettings).toHaveBeenCalledExactlyOnceWith({ systemShortName: '合成已提交' }, { systemShortName: 'MRR' })
    state.settings.value.systemShortName = '合成后续草稿'
    resolve({ data: undefined } as Awaited<ReturnType<typeof api.saveSystemSettings>>)
    expect(await task).toBe(true)
    expect(state.settings.value.systemShortName).toBe('合成后续草稿')
    expect(state.changedKeys.value).toEqual(['systemShortName'])
  })
})

describe('多人修改与分区恢复', () => {
  it('两个旧页面分别修改缩略图和帮助链接，后保存的页面不回写旧宽度', async () => {
    const first = await setup(fromServer())
    const second = await setup(fromServer())
    const db: Record<string, string> = { archiveThumbnailSize: '200' }
    vi.mocked(loadEffectiveSystemSettings).mockImplementation(async () => ({
      settings: parseSystemSettings(db),
      source: 'server',
      originals: { ...db },
      serverReachable: true,
    }))
    vi.mocked(api.saveSystemSettings).mockImplementation(async (changes) => {
      Object.assign(db, changes)
      return { data: undefined } as Awaited<ReturnType<typeof api.saveSystemSettings>>
    })
    first.settings.value.archiveThumbnailSize = 240
    second.settings.value.documentationUserGuideUrl = '/docs/guide/'
    await first.handleSave()
    await second.handleSave()
    expect(db.archiveThumbnailSize).toBe('240')
    expect(second.settings.value.archiveThumbnailSize).toBe(240)
    expect(db.documentationUserGuideUrl).toBe('/docs/guide/')
  })

  it('档案浏览恢复默认只替换本组草稿，不改其他分区且不会立即写库', async () => {
    const state = await setup(fromServer())
    state.settings.value.systemName = '其他分区草稿'
    state.activeSection.value = 'archive'
    await state.handleReset()
    expect(state.settings.value.imageSource).toBe('local')
    expect(state.settings.value.systemName).toBe('其他分区草稿')
    expect(api.saveSystemSettings).not.toHaveBeenCalled()
  })

  it('冲突显示三方值，采用服务器值只撤回冲突字段，保留其他修改', async () => {
    const state = await setup(fromServer())
    state.settings.value.systemName = '我的名称'
    state.settings.value.documentationUserGuideUrl = ''
    vi.mocked(api.saveSystemSettings).mockRejectedValueOnce({ code: 409 })
    const current = { ...serverSettings, systemName: '其他管理员' }
    vi.mocked(loadEffectiveSystemSettings).mockResolvedValueOnce({ ...fromServer(), settings: current, originals: serializeSystemSettings(current) })
    expect(await state.handleSave()).toBe(false)
    expect(state.conflicts.value).toEqual([expect.objectContaining({ before: '服务器名称', mine: '我的名称', server: '其他管理员' })])
    expect(await state.handleSave()).toBe(false)
    expect(api.saveSystemSettings).toHaveBeenCalledTimes(1)
    state.resolveConflict('systemName', true)
    expect(state.settings.value.systemName).toBe('其他管理员')
    expect(state.changedKeys.value).toEqual(['documentationUserGuideUrl'])
    expect(state.settings.value.documentationUserGuideUrl).toBe('')
  })

  it('回执中断后只核对原结果，关闭开关和主动清空都能写入', async () => {
    const state = await setup(fromServer())
    state.settings.value.archiveRememberSelection = false
    state.settings.value.documentationUserGuideUrl = ''
    vi.mocked(api.saveSystemSettings).mockRejectedValueOnce(new Error('timeout'))
    expect(await state.handleSave()).toBe(false)
    expect(state.needsCheck.value).toBe(true)
    expect(await state.handleSave()).toBe(false)
    await state.checkLatest()
    expect(state.needsCheck.value).toBe(false)
    expect(state.isDirty.value).toBe(false)
    expect(api.saveSystemSettings).toHaveBeenCalledExactlyOnceWith(
      { archiveRememberSelection: 'false', documentationUserGuideUrl: '' },
      { archiveRememberSelection: 'true', documentationUserGuideUrl: '/docs/' },
    )
  })

  it('无管理权限时禁止保存和恢复', async () => {
    vi.mocked(hasPermission).mockReturnValue(false)
    const state = await setup(fromServer())
    state.settings.value.systemName = '只读'
    await state.handleReset()
    expect(await state.handleSave()).toBe(false)
    expect(confirm).not.toHaveBeenCalled()
    expect(api.saveSystemSettings).not.toHaveBeenCalled()
  })
})
