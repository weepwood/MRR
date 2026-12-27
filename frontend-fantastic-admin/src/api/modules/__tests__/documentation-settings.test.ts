import { describe, expect, it, vi } from 'vitest'
import { getRequest } from '../../index'
import {
  DEFAULT_DOCUMENTATION_SETTINGS,
  getPublicDocumentationSettings,
  normalizeDocumentationSettings,
} from '../documentation-settings'

vi.mock('../../index', () => ({
  getRequest: vi.fn(),
}))

describe('documentation settings', () => {
  it('配置请求失败不能把默认地址伪装为已加载的设置', async () => {
    const failure = new Error('offline')
    vi.mocked(getRequest).mockRejectedValueOnce(failure)
    await expect(getPublicDocumentationSettings()).rejects.toBe(failure)
  })

  it.each([null, [], 'offline'])('无效的配置响应 %j 不能展示默认链接', async (data) => {
    vi.mocked(getRequest).mockResolvedValueOnce({ code: 200, message: '', data })
    await expect(getPublicDocumentationSettings()).rejects.toThrow('文档链接配置无效')
  })

  it('normalizes safe configured links', () => {
    expect(normalizeDocumentationSettings({
      documentationUserGuideUrl: ' https://docs.example.test/user/ ',
      documentationDeveloperUrl: '/development/',
      documentationOperationsUrl: '',
    })).toEqual({
      documentationUserGuideUrl: 'https://docs.example.test/user/',
      documentationDeveloperUrl: '/development/',
      documentationOperationsUrl: '',
    })
  })

  it('falls back when a public response contains unsafe links', () => {
    expect(normalizeDocumentationSettings({
      documentationUserGuideUrl: 'javascript:alert(1)',
      documentationDeveloperUrl: '//docs.example.test/internal',
      documentationOperationsUrl: 'https://user:secret@example.test/operations',
    })).toEqual(DEFAULT_DOCUMENTATION_SETTINGS)
  })
})
