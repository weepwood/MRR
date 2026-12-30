import type { ExternalArchiveSession } from '@/api/modules/external-archive'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { effectScope, ref } from 'vue'
import { setArchiveAccessMode } from '@/utils/archive-access-mode'
import { useArchiveImages } from '../useArchiveImages'

const { query, start, plan, stream, externalDownload, allowed, message } = vi.hoisted(() => ({
  query: vi.fn(),
  start: vi.fn(),
  plan: vi.fn(),
  stream: vi.fn(),
  externalDownload: vi.fn(),
  allowed: { value: true },
  message: { warning: vi.fn(), error: vi.fn(), success: vi.fn() },
}))
vi.mock('element-plus', () => ({ ElMessage: message }))
vi.mock('@/api/modules/archive-export', () => ({ getArchiveZipExportPlan: plan, downloadArchiveZip: stream }))
vi.mock('@/api/modules/external-archive', () => ({
  downloadExternalArchive: externalDownload,
  externalArchiveSession: { value: null },
  getExternalArchiveImages: vi.fn(),
}))
vi.mock('@/api/modules/image', () => ({ getImgByCode: query, updateImageType: vi.fn() }))
vi.mock('@/api/modules/search', () => ({ getPatientByBah: vi.fn(), getPatientByArchive: vi.fn(), getArchiveCasesByIdCard: vi.fn(), getArchiveCasesByToken: vi.fn() }))
vi.mock('@/utils/composables/useAuth', () => ({ default: () => ({ auth: () => allowed.value }) }))
vi.mock('@/features/archive/lookup/useArchiveSearchHistory', () => ({
  addArchiveSearchHistory: vi.fn(),
  captureArchiveSearchHistorySession: vi.fn(() => null),
}))
vi.mock('../useArchiveExportJob', () => ({
  useArchiveExportJob: () => ({ job: {}, cancelling: false, downloading: false, start, discard: vi.fn() }),
}))

const scopes: ReturnType<typeof effectScope>[] = []
function archive(session: ExternalArchiveSession | null = null) {
  const scope = effectScope()
  scopes.push(scope)
  const value = scope.run(() => useArchiveImages({ externalSession: ref(session) }))!
  value.searchBah.value = 'SYNTHETIC-ARCHIVE'
  value.images.value = [{ id: 1, bah: 'SYNTHETIC-ARCHIVE' }]
  return value
}

beforeEach(() => {
  vi.clearAllMocks()
  setArchiveAccessMode('internal')
  allowed.value = true
  start.mockResolvedValue(undefined)
  plan.mockResolvedValue({ data: { executionMode: 'BACKEND_JOB' } })
})
afterEach(() => { scopes.splice(0).forEach(scope => scope.stop()); setArchiveAccessMode('internal') })

describe('internal archive ZIP download', () => {
  it('starts one existing background job without planning or streaming the archive again', async () => {
    const value = archive()
    await value.handleDownload()
    expect(start).toHaveBeenCalledExactlyOnceWith({ format: 'ZIP', bah: 'SYNTHETIC-ARCHIVE', sjh: undefined })
    expect(plan).not.toHaveBeenCalled()
    expect(stream).not.toHaveBeenCalled()
    expect(value.downloading.value).toBe(false)
  })

  it.each([
    ['00000101', '', undefined],
    ['10000001', '00000101', '00000101'],
  ])('exports the loaded encounter %s despite pending search edits', async (bah, sjh, expectedShelf) => {
    const value = archive()
    value.searchBah.value = bah
    value.searchSjh.value = sjh
    query.mockResolvedValueOnce({ data: [{ id: 1, bah, sjh, img_url: '/synthetic.png' }] })
    await value.loadImages()
    expect(value.images.value).toHaveLength(1)
    value.searchBah.value = '00000202'
    value.searchSjh.value = ''
    await value.handleDownload()
    expect(start).toHaveBeenCalledExactlyOnceWith({ format: 'ZIP', bah, sjh: expectedShelf })
  })

  it('retains the shelf constraint when the lookup used only a shelf number', async () => {
    const value = archive()
    value.searchBah.value = ''
    value.searchSjh.value = '00000101'
    query.mockResolvedValueOnce({ data: [{ id: 1, bah: '101', sjh: '00000101', img_url: '/synthetic.png' }] })
    await value.loadImages()
    value.searchSjh.value = '00000202'
    await value.handleDownload()
    expect(start).toHaveBeenCalledExactlyOnceWith({ format: 'ZIP', bah: '101', sjh: '00000101' })
  })

  it('rejects missing download permission without requesting any export API', async () => {
    allowed.value = false
    await archive().handleDownload()
    expect(start).not.toHaveBeenCalled()
    expect(plan).not.toHaveBeenCalled()
    expect(message.warning).toHaveBeenCalledWith('当前账号没有病案下载权限')
  })

  it('rejects an empty archive without starting or planning a job', async () => {
    const value = archive()
    value.images.value = []
    await value.handleDownload()
    expect(start).not.toHaveBeenCalled()
    expect(plan).not.toHaveBeenCalled()
    expect(message.warning).toHaveBeenCalledWith('当前档案没有可下载的影像')
  })

  it('restores the loading state and shows a failed task creation without falling back to streaming', async () => {
    start.mockRejectedValueOnce(new Error('synthetic safe task error'))
    const value = archive()
    await value.handleDownload()
    expect(value.downloading.value).toBe(false)
    expect(message.error).toHaveBeenCalledWith('synthetic safe task error')
    expect(stream).not.toHaveBeenCalled()
  })

  it('keeps the external-ticket download path and never creates an internal task', async () => {
    setArchiveAccessMode('external-ticket')
    externalDownload.mockRejectedValueOnce(new Error('synthetic external failure'))
    const value = archive({
      clientId: 'synthetic-client',
      externalUserId: 'synthetic-user',
      allowDownload: true,
      expiresIn: 60,
      cases: [{ bah: 'SYNTHETIC-ARCHIVE' }],
    })
    await value.handleDownload()
    expect(externalDownload).toHaveBeenCalledExactlyOnceWith('SYNTHETIC-ARCHIVE', undefined, { signal: expect.any(AbortSignal) })
    expect(start).not.toHaveBeenCalled()
    expect(plan).not.toHaveBeenCalled()
    expect(value.downloading.value).toBe(false)
  })

  it('rejects an expired external session without creating an internal job', async () => {
    setArchiveAccessMode('external-ticket')
    await archive().handleDownload()
    expect(start).not.toHaveBeenCalled()
    expect(externalDownload).not.toHaveBeenCalled()
    expect(message.warning).toHaveBeenCalledWith('外部影像会话已失效，请重新发起访问')
  })

  it('never accepts a download flag on an external history grant', async () => {
    setArchiveAccessMode('external-ticket')
    await archive({
      clientId: 'synthetic-client',
      externalUserId: 'synthetic-user',
      allowDownload: true,
      history: true,
      expiresIn: 60,
      cases: [{ bah: 'SYNTHETIC-ARCHIVE' }],
    }).handleDownload()
    expect(start).not.toHaveBeenCalled()
    expect(externalDownload).not.toHaveBeenCalled()
  })

  it('keeps the external download grant requirement', async () => {
    setArchiveAccessMode('external-ticket')
    await archive({
      clientId: 'synthetic-client',
      externalUserId: 'synthetic-user',
      allowDownload: false,
      expiresIn: 60,
      cases: [{ bah: 'SYNTHETIC-ARCHIVE' }],
    }).handleDownload()
    expect(start).not.toHaveBeenCalled()
    expect(externalDownload).not.toHaveBeenCalled()
    expect(message.warning).toHaveBeenCalledWith('外部系统未授予批量下载权限')
  })
  it('does not start a browser download for a late response after external session loss', async () => {
    setArchiveAccessMode('external-ticket')
    const session = ref<ExternalArchiveSession | null>({
      clientId: 'synthetic-client',
      externalUserId: 'synthetic-user',
      allowDownload: true,
      expiresIn: 60,
      cases: [{ bah: '123' }],
    })
    const scope = effectScope()
    scopes.push(scope)
    const value = scope.run(() => useArchiveImages({ externalSession: session }))!
    value.searchBah.value = '123'
    value.images.value = [{ id: 1, bah: '123' }]
    let resolve!: (value: { data: Blob }) => void
    externalDownload.mockReturnValueOnce(new Promise((yes) => { resolve = yes }))
    const create = vi.fn(() => 'blob:synthetic')
    vi.stubGlobal('URL', class extends URL { static createObjectURL = create; static revokeObjectURL = vi.fn() })
    try {
      const task = value.handleDownload()
      expect(externalDownload).toHaveBeenCalledTimes(1)
      session.value = null
      resolve({ data: new Blob(['synthetic'], { type: 'application/zip' }) })
      await task
      expect(create).not.toHaveBeenCalled()
      expect(message.success).not.toHaveBeenCalled()
      expect(value.downloading.value).toBe(false)
    }
    finally { vi.unstubAllGlobals() }
  })
})

it('整案 ZIP 创建未返回时切换就诊，新任务不受旧任务失败和清理影响', async () => {
  const value = archive()
  async function load(sjh: string) {
    value.searchBah.value = '10000201'
    value.searchSjh.value = sjh
    query.mockResolvedValueOnce({ data: [{ id: 1, bah: '10000201', sjh, img_url: '/synthetic.png' }] })
    await value.loadImages()
  }
  await load('20000201')
  let fail!: (error: Error) => void
  let finish!: () => void
  start.mockReturnValueOnce(new Promise((_, reject) => { fail = reject }))
    .mockReturnValueOnce(new Promise<void>((resolve) => { finish = resolve }))
  const first = value.handleDownload()
  await load('20000202')
  const second = value.handleDownload()
  expect(start).toHaveBeenCalledTimes(2)
  expect(start).toHaveBeenLastCalledWith({ format: 'ZIP', bah: '10000201', sjh: '20000202' })
  fail(new Error('late'))
  await first
  expect(message.error).not.toHaveBeenCalled()
  expect(value.downloading.value).toBe(true)
  finish()
  await second
  expect(value.downloading.value).toBe(false)
})

it('同一外调会话切换住院后，即使旧 ZIP 返回也不保存且请求已取消', async () => {
  setArchiveAccessMode('external-ticket')
  const a = { bah: '16138201', sjh: '720911' }
  const b = { bah: a.bah, sjh: '720912' }
  const value = archive({ clientId: 'client', externalUserId: 'user', allowDownload: true, expiresIn: 90, cases: [a, b] })
  value.loadedImageQuery.value = a
  value.images.value = [{ ...a, id: 1 }]
  let finish!: (result: { data: Blob }) => void
  externalDownload.mockReturnValueOnce(new Promise((resolve) => { finish = resolve }))
  const create = vi.fn(() => 'blob:synthetic')
  vi.stubGlobal('URL', class extends URL { static createObjectURL = create; static revokeObjectURL = vi.fn() })
  try {
    const pending = value.handleDownload()
    const signal = externalDownload.mock.calls[0][2]?.signal
    value.loadedImageQuery.value = b
    value.images.value = [{ ...b, id: 2 }]
    finish({ data: new Blob(['synthetic']) })
    await pending
    expect(create).not.toHaveBeenCalled()
    expect(signal?.aborted).toBe(true)
    expect(value.downloading.value).toBe(false)
    expect(message.success).not.toHaveBeenCalled()
  }
  finally { vi.unstubAllGlobals() }
})
