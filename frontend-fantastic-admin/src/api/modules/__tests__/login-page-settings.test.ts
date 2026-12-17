import { describe, expect, it, vi } from 'vitest'
import {
  DEFAULT_LOGIN_PAGE_SETTINGS,
  getPublicLoginPageSettings,
  normalizeLoginPageSettings,
} from '../login-page-settings'

const { getRequest } = vi.hoisted(() => ({ getRequest: vi.fn() }))
vi.mock('../../index', () => ({ getRequest }))

describe('login page settings', () => {
  it('uses configured branding and falls back for blank values', () => {
    const settings = normalizeLoginPageSettings({
      systemName: '医院病案影像平台',
      systemShortName: '影像平台',
      systemEnglishName: '   ',
      loginFeatureEnabled: 'false',
    })

    expect(settings.systemName).toBe('医院病案影像平台')
    expect(settings.systemShortName).toBe('影像平台')
    expect(settings.systemEnglishName).toBe(DEFAULT_LOGIN_PAGE_SETTINGS.systemEnglishName)
    expect(settings.loginFeatureEnabled).toBe(false)
  })

  it('keeps administrator contact hidden unless the public endpoint marks it visible', () => {
    const hidden = normalizeLoginPageSettings({
      systemAdminPhone: '0571-12345678',
      systemAdminContactVisible: 'false',
    })
    const visible = normalizeLoginPageSettings({
      systemAdminContactVisible: 'true',
      systemAdminDisplayName: 'MRR 运维组',
      systemAdminPhone: '0571-12345678',
    })

    expect(hidden.systemAdminContactVisible).toBe(false)
    expect(visible.systemAdminContactVisible).toBe(true)
    expect(visible.systemAdminDisplayName).toBe('MRR 运维组')
    expect(visible.systemAdminPhone).toBe('0571-12345678')
  })
})

it('公开默认值只包含登录展示和联系字段，不继承内部设置或用户修改', async () => {
  const { createDefaultSystemSettings } = await import('@/utils/system-settings')
  const internal = createDefaultSystemSettings()
  const publicDefaults = normalizeLoginPageSettings()
  expect(publicDefaults.systemName).toBe('MRR 病案文件管理系统')
  expect(publicDefaults.systemAdminContactVisible).toBe(false)
  expect(Object.keys(DEFAULT_LOGIN_PAGE_SETTINGS).sort()).toEqual(Object.keys(publicDefaults).sort())
  expect(publicDefaults).not.toHaveProperty('systemAdminPublicVisible')
  expect(publicDefaults).not.toHaveProperty('developerModeAllowedSources')
  internal.systemName = '本地修改'
  internal.systemAdminPublicVisible = true
  expect(createDefaultSystemSettings().systemName).toBe('MRR 病案文件管理系统')
  expect(normalizeLoginPageSettings()).toEqual(publicDefaults)
})

describe('getPublicLoginPageSettings', () => {
  it('请求公开配置接口并归一化登录页展示字段', async () => {
    getRequest.mockResolvedValueOnce({
      data: { systemName: '公开院名', loginFeatureEnabled: 'true', systemAdminPhone: '0571-00000000' },
    })

    const settings = await getPublicLoginPageSettings()

    expect(getRequest).toHaveBeenCalledWith('/api/v1/public/config/login-page', { skipGlobalError: true })
    expect(settings.systemName).toBe('公开院名')
    expect(settings.loginFeatureEnabled).toBe(true)
    expect(settings.systemAdminContactVisible).toBe(false)
  })

  it('公开配置读取失败时回退默认值而不抛出', async () => {
    getRequest.mockRejectedValueOnce(new Error('network down'))

    await expect(getPublicLoginPageSettings()).resolves.toEqual(DEFAULT_LOGIN_PAGE_SETTINGS)
  })
})
