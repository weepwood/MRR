import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  clearExternalArchiveSession,
  downloadExternalArchive,
  exchangeExternalArchiveTicket,
  externalArchiveSession,
  externalLogoutStatus,
  getExternalArchiveContext,
  getExternalArchiveImages,
  logoutExternalArchive,
  setExternalArchiveSession,
} from '../external-archive'

const transport = vi.hoisted(() => {
  const instance = { get: vi.fn(), post: vi.fn(), interceptors: { response: { use: vi.fn() } } }
  return { instance, create: vi.fn((_config: unknown) => instance) }
})
vi.mock('axios', () => ({ default: { create: transport.create } }))
const synthetic = {
  clientId: 'synthetic-client',
  externalUserId: 'synthetic-user',
  allowDownload: true,
  expiresIn: 60,
  cases: [{ bah: '000123', sjh: '000456' }],
}
const clientConfiguration = transport.create.mock.calls[0]?.[0]
const [onResponse, onFailure] = transport.instance.interceptors.response.use.mock.calls[0]

beforeEach(() => {
  clearExternalArchiveSession()
  transport.instance.get.mockReset()
  transport.instance.post.mockReset()
})
afterEach(() => {
  clearExternalArchiveSession()
  vi.unstubAllEnvs()
  vi.restoreAllMocks()
})

describe('外部影像客户端请求契约', () => {
  it('注销期间清空会话、合并重复点击，超时后可手动重试', async () => {
    setExternalArchiveSession(synthetic)
    transport.instance.post.mockRejectedValueOnce(new Error('timeout')).mockResolvedValueOnce({ code: 200 })
    const first = logoutExternalArchive()
    expect(externalArchiveSession.value).toBeNull()
    expect(externalLogoutStatus.value).toBe('pending')
    await Promise.all([first, logoutExternalArchive()])
    expect(externalLogoutStatus.value).toBe('failed')
    expect(transport.instance.post).toHaveBeenCalledExactlyOnceWith('/api/v1/external/archive/logout', null, { timeout: 15000 })
    await logoutExternalArchive()
    expect(externalLogoutStatus.value).toBe('done')
    expect(transport.instance.post).toHaveBeenCalledTimes(2)
    expect(transport.instance.get).not.toHaveBeenCalled()
  })

  it('迟到的注销失败不能对新会话显示重试', async () => {
    setExternalArchiveSession(synthetic)
    transport.instance.post.mockRejectedValueOnce(new Error('timeout'))
    const first = logoutExternalArchive()
    setExternalArchiveSession(synthetic)
    await first
    expect(externalLogoutStatus.value).toBe('idle')
    expect(externalArchiveSession.value).toEqual(synthetic)
  })

  it('导航已取消的请求仍然拒绝，但迟到的 401 不清理新会话', async () => {
    const controller = new AbortController()
    controller.abort()
    setExternalArchiveSession(synthetic)
    const config = { url: '/api/v1/external/archive/context', signal: controller.signal }
    await expect(onResponse({ config, data: { code: 401 } })).rejects.toThrow()
    expect(externalArchiveSession.value).toEqual(synthetic)
    const error = { config, response: { status: 401 } }
    await expect(onFailure(error)).rejects.toBe(error)
    expect(externalArchiveSession.value).toEqual(synthetic)
  })

  it('票据交换和上下文校验将导航取消信号交给实际客户端', () => {
    const { signal } = new AbortController()
    exchangeExternalArchiveTicket('synthetic-ticket', { signal })
    getExternalArchiveContext({ signal })
    expect(transport.instance.post.mock.calls[0][2].signal).toBe(signal)
    expect(transport.instance.get.mock.calls[0][1].signal).toBe(signal)
  })

  it('旧注销请求的 401 不清除后来建立的会话', async () => {
    setExternalArchiveSession(synthetic)
    const config = { url: '/api/v1/external/archive/logout' }
    await expect(onResponse({ config, data: { code: 401 } })).rejects.toThrow()
    expect(externalArchiveSession.value).toEqual(synthetic)
    const error = { config, response: { status: 401 } }
    await expect(onFailure(error)).rejects.toBe(error)
    expect(externalArchiveSession.value).toEqual(synthetic)
  })

  it('使用独立凭据客户端，票据交换及上下文保留调用超时', () => {
    expect(clientConfiguration).toEqual(expect.objectContaining({ withCredentials: true, responseType: 'json' }))
    exchangeExternalArchiveTicket('synthetic-ticket', { timeout: 5000 })
    getExternalArchiveContext({ timeout: 3000 })
    expect(transport.instance.post).toHaveBeenCalledExactlyOnceWith('/api/v1/external/archive/session', { ticket: 'synthetic-ticket' }, { timeout: 5000, externalSessionRevision: expect.any(Number) })
    expect(transport.instance.get).toHaveBeenCalledExactlyOnceWith('/api/v1/external/archive/context', { timeout: 3000, externalSessionRevision: expect.any(Number) })
  })

  it('查询保留病案组合键和刷新语义，下载仅使用二进制响应', () => {
    vi.spyOn(Date, 'now').mockReturnValue(123456)
    vi.stubEnv('MODE', 'production')
    getExternalArchiveImages('000123', '', true)
    downloadExternalArchive('000123', '000456')
    expect(transport.instance.get.mock.calls).toEqual([
      ['/api/v1/external/archive/images', {
        externalSessionRevision: expect.any(Number),
        params: { bah: '000123', sjh: undefined, _: 123456 },
        headers: { 'Cache-Control': 'no-cache', 'Pragma': 'no-cache' },
      }],
      ['/api/v1/external/archive/download', { externalSessionRevision: expect.any(Number), params: { bah: '000123', sjh: '000456' }, responseType: 'blob' }],
    ])
  })

  it('静态演示不能发起真实档案下载', async () => {
    vi.stubEnv('MODE', 'pages')
    await expect(downloadExternalArchive('000123')).rejects.toThrow('静态演示')
    expect(transport.instance.get).not.toHaveBeenCalled()
  })

  it('成功 JSON 解包、二进制保留完整响应，明确的会话失效清除状态', async () => {
    setExternalArchiveSession(synthetic)
    expect(externalArchiveSession.value).toEqual(synthetic)
    getExternalArchiveImages('000123', '000456')
    const config = transport.instance.get.mock.calls.at(-1)![1]
    const payload = { code: 200, data: synthetic }
    expect(onResponse({ config, data: payload })).toBe(payload)
    const blob = { config: { ...config, responseType: 'blob' }, data: new Blob(['synthetic']) }
    expect(onResponse(blob)).toBe(blob)
    await expect(onResponse({ config, data: { code: 403, message: 'synthetic denied' } })).rejects.toThrow('synthetic denied')
    expect(externalArchiveSession.value).toEqual(synthetic)
    await expect(onResponse({ config, data: { code: 401, message: 'synthetic expired' } })).rejects.toThrow('synthetic expired')
    expect(externalArchiveSession.value).toBeNull()
    setExternalArchiveSession(synthetic)
    getExternalArchiveImages('000123', '000456')
    const error = Object.assign(new Error('synthetic expired'), { config: transport.instance.get.mock.calls.at(-1)![1], response: { status: 401 } })
    await expect(onFailure(error)).rejects.toBe(error)
    expect(externalArchiveSession.value).toBeNull()
  })
  it('迟到的旧会话401不能清除新会话', async () => {
    setExternalArchiveSession(synthetic)
    getExternalArchiveImages('000123', '000456')
    const config = transport.instance.get.mock.calls[0][1]
    const next = { ...synthetic, externalUserId: 'replacement' }
    setExternalArchiveSession(next)
    const error = Object.assign(new Error('expired'), { config, response: { status: 401 } })
    await expect(onFailure(error)).rejects.toBeDefined()
    expect(externalArchiveSession.value).toEqual(next)
  })
  it('迟到的旧会话成功响应不能交付', async () => {
    setExternalArchiveSession(synthetic)
    getExternalArchiveImages('000123', '000456')
    const config = transport.instance.get.mock.calls[0][1]
    setExternalArchiveSession({ ...synthetic, externalUserId: 'replacement' })
    await expect(Promise.resolve().then(() => onResponse({ config, data: { code: 200, data: [] } }))).rejects.toThrow()
  })
  it('内存会话到期自动清理，替换会话不受旧定时器影响', () => {
    vi.useFakeTimers()
    try {
      setExternalArchiveSession({ ...synthetic, expiresIn: 1 })
      vi.advanceTimersByTime(500)
      setExternalArchiveSession({ ...synthetic, expiresIn: 2 })
      vi.advanceTimersByTime(500)
      expect(externalArchiveSession.value).not.toBeNull()
      vi.advanceTimersByTime(1500)
      expect(externalArchiveSession.value).toBeNull()
    }
    finally { vi.useRealTimers() }
  })
})
