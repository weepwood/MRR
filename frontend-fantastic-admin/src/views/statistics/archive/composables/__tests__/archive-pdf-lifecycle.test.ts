import type { EffectScope, Ref } from 'vue'
import type { GalleryImage } from '../../types'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { effectScope, ref } from 'vue'
import { setArchiveAccessMode } from '@/utils/archive-access-mode'
import { useArchivePrint } from '../useArchivePrint'

const api = vi.hoisted(() => ({
  getSelectedImagesPdfExportPlan: vi.fn(),
  downloadSelectedImagesPdf: vi.fn(),
  createArchiveExportJob: vi.fn(),
  getArchiveExportJob: vi.fn(),
  cancelArchiveExportJob: vi.fn(),
}))
const clientPdf = vi.hoisted(() => ({ createPdfFromImageUrls: vi.fn() }))
const message = vi.hoisted(() => ({ error: vi.fn(), info: vi.fn(), warning: vi.fn(), success: vi.fn() }))
vi.mock('@/api/modules/archive-export', () => api)
vi.mock('@/utils/composables/useAuth', () => ({ default: () => ({ auth: () => true }) }))
vi.mock('@/utils/client-pdf', () => clientPdf)
vi.mock('element-plus', () => ({ ElMessage: message }))

function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason: unknown) => void
  const promise = new Promise<T>((done, fail) => { resolve = done; reject = fail })
  return { promise, resolve, reject }
}

const images: GalleryImage[] = [{ id: 1, bah: 'TEST', imageUrl: '/test-1.jpg' }]
const otherImages: GalleryImage[] = [{ id: 2, bah: 'TEST', imageUrl: '/test-2.jpg' }]
const selectedPlan = { format: 'PDF', selectedCount: 1, wholeArchive: false }
const pendingJob = { id: 'old-pdf', format: 'PDF', scope: 'SELECTED_IMAGES', plannedCount: 1, status: 'PENDING' }

describe('选页 PDF 异步生命周期', () => {
  const scopes: EffectScope[] = []
  let selected: Ref<GalleryImage[]>
  function setup() {
    const scope = effectScope()
    scopes.push(scope)
    selected = ref(images.map(image => ({ ...image })))
    return { scope, pdf: scope.run(() => useArchivePrint(selected))! }
  }
  function changeSelection() {
    selected.value = otherImages
  }

  beforeEach(() => {
    vi.resetAllMocks()
    vi.useFakeTimers()
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    vi.stubGlobal('URL', class extends URL {
      static createObjectURL = vi.fn(() => 'blob:test-pdf')
      static revokeObjectURL = vi.fn()
    })
    api.cancelArchiveExportJob.mockResolvedValue({ data: { ...pendingJob, status: 'CANCELLED' } })
  })
  afterEach(() => {
    scopes.splice(0).forEach(scope => scope.stop())
    setArchiveAccessMode('internal')
    vi.clearAllTimers()
    vi.useRealTimers()
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
  })

  it.each([undefined, 0, -1, 1, 1.5, Number.MAX_SAFE_INTEGER + 1])('选页记录缺失、重复或无效时停止规划 %s', async (id) => {
    const { pdf } = setup()
    await pdf.exportSelectedPdf([...images, { ...otherImages[0], id }])
    expect(message.warning).toHaveBeenCalledOnce()
    expect(api.getSelectedImagesPdfExportPlan).not.toHaveBeenCalled()
  })

  it.each(['external-ticket', 'archive-legacy'] as const)('切换到 %s 后作废在途规划，禁止新建内部任务', async (mode) => {
    const { pdf } = setup()
    const plan = deferred<unknown>()
    api.getSelectedImagesPdfExportPlan.mockReturnValueOnce(plan.promise)
    const pending = pdf.exportSelectedPdf(images)
    setArchiveAccessMode(mode)
    await pdf.exportSelectedPdf(images)
    setArchiveAccessMode('internal')
    plan.resolve({ data: { ...selectedPlan, executionMode: 'BACKEND_JOB' } })
    await pending
    expect(api.getSelectedImagesPdfExportPlan).toHaveBeenCalledOnce()
    expect(api.createArchiveExportJob).not.toHaveBeenCalled()
    expect(api.cancelArchiveExportJob).not.toHaveBeenCalled()
    expect(pdf.exportingPdf.value).toBe(false)
  })

  it.each([
    { executionMode: 'UNKNOWN' },
    { executionMode: 'BACKEND_STREAM', format: 'ZIP' },
    { executionMode: 'BACKEND_STREAM', selectedCount: 0 },
    { executionMode: 'BACKEND_STREAM', wholeArchive: true },
  ])('异常选页规划不能触发下载 %j', async (data) => {
    api.getSelectedImagesPdfExportPlan.mockResolvedValue({ data: { ...selectedPlan, ...data } })
    const { pdf } = setup()
    await pdf.exportSelectedPdf(images)
    expect(api.downloadSelectedImagesPdf).not.toHaveBeenCalled()
    expect(message.error).toHaveBeenCalledOnce()
  })

  it('权限撤销后迟到的 PDF 规划不能继续执行', async () => {
    const plan = deferred<{ data: { executionMode: string } }>()
    api.getSelectedImagesPdfExportPlan.mockReturnValue(plan.promise)
    const { pdf } = setup()
    const running = pdf.exportSelectedPdf(images)
    pdf.dismissPdfJob()
    plan.resolve({ data: { ...selectedPlan, executionMode: 'BACKEND_STREAM' } })
    await running
    expect(api.downloadSelectedImagesPdf).not.toHaveBeenCalled()
    expect(pdf.exportingPdf.value).toBe(false)
  })

  it.each(['BACKEND_JOB', 'CLIENT_PDF', 'BACKEND_STREAM'])('规划返回前切页不再执行旧 %s', async (mode) => {
    const plan = deferred<{ data: { executionMode: string } }>()
    api.getSelectedImagesPdfExportPlan.mockReturnValue(plan.promise)
    api.createArchiveExportJob.mockResolvedValue({ data: pendingJob })
    api.downloadSelectedImagesPdf.mockResolvedValue(new Blob(['pdf']))
    clientPdf.createPdfFromImageUrls.mockResolvedValue(new Blob(['pdf']))
    const { pdf } = setup()
    const running = pdf.exportSelectedPdf(images)
    changeSelection()
    plan.resolve({ data: { ...selectedPlan, executionMode: mode } })
    await running
    expect(api.createArchiveExportJob).not.toHaveBeenCalled()
    expect(api.downloadSelectedImagesPdf).not.toHaveBeenCalled()
    expect(clientPdf.createPdfFromImageUrls).not.toHaveBeenCalled()
    expect(message.success).not.toHaveBeenCalled()
  })

  it('创建请求未返回时切页会丢弃旧任务并取消迟到任务', async () => {
    api.getSelectedImagesPdfExportPlan.mockResolvedValue({ data: { ...selectedPlan, executionMode: 'BACKEND_JOB' } })
    const created = deferred<{ data: typeof pendingJob }>()
    api.createArchiveExportJob.mockReturnValue(created.promise)
    const { pdf } = setup()
    const running = pdf.exportSelectedPdf(images)
    await Promise.resolve()
    expect(api.createArchiveExportJob).toHaveBeenCalledTimes(1)
    changeSelection()
    created.resolve({ data: pendingJob })
    await running
    expect(pdf.pdfJob.value).toBeNull()
    expect(api.cancelArchiveExportJob).toHaveBeenCalledWith('old-pdf')
    expect(message.info).not.toHaveBeenCalled()
  })

  it('创建请求未返回时离页会取消迟到任务', async () => {
    api.getSelectedImagesPdfExportPlan.mockResolvedValue({ data: { ...selectedPlan, executionMode: 'BACKEND_JOB' } })
    const created = deferred<{ data: typeof pendingJob }>()
    api.createArchiveExportJob.mockReturnValue(created.promise)
    const { scope, pdf } = setup()
    const running = pdf.exportSelectedPdf(images)
    await Promise.resolve()
    scope.stop()
    created.resolve({ data: pendingJob })
    await running
    expect(api.cancelArchiveExportJob).toHaveBeenCalledWith('old-pdf')
    expect(pdf.pdfJob.value).toBeNull()
    expect(message.info).not.toHaveBeenCalled()
  })

  it('旧创建迟到只取消旧任务，不清除新请求的 loading 和任务', async () => {
    api.getSelectedImagesPdfExportPlan.mockResolvedValue({ data: { ...selectedPlan, executionMode: 'BACKEND_JOB' } })
    const oldCreated = deferred<{ data: typeof pendingJob }>()
    const newCreated = deferred<{ data: typeof pendingJob }>()
    api.createArchiveExportJob.mockReturnValueOnce(oldCreated.promise).mockReturnValueOnce(newCreated.promise)
    const { pdf } = setup()
    const oldRun = pdf.exportSelectedPdf(images)
    await Promise.resolve()
    changeSelection()
    const newRun = pdf.exportSelectedPdf(otherImages)
    await Promise.resolve()
    oldCreated.resolve({ data: pendingJob })
    await oldRun
    expect(pdf.exportingPdf.value).toBe(true)
    expect(pdf.pdfJob.value).toBeNull()
    newCreated.resolve({ data: { ...pendingJob, id: 'new-pdf' } })
    await newRun
    expect(pdf.exportingPdf.value).toBe(false)
    expect(pdf.pdfJob.value?.id).toBe('new-pdf')
    expect(api.cancelArchiveExportJob).toHaveBeenCalledTimes(1)
    expect(api.cancelArchiveExportJob).toHaveBeenCalledWith('old-pdf')
  })

  it.each(['CLIENT_PDF', 'BACKEND_STREAM'])('%s 返回前切页不会保存旧文件', async (mode) => {
    api.getSelectedImagesPdfExportPlan.mockResolvedValue({ data: { ...selectedPlan, executionMode: mode } })
    const blob = deferred<Blob>()
    clientPdf.createPdfFromImageUrls.mockReturnValue(blob.promise)
    api.downloadSelectedImagesPdf.mockReturnValue(blob.promise)
    const { pdf } = setup()
    const running = pdf.exportSelectedPdf(images)
    await Promise.resolve()
    changeSelection()
    blob.resolve(new Blob(['old-pdf']))
    await running
    expect(URL.createObjectURL).not.toHaveBeenCalled()
    expect(message.success).not.toHaveBeenCalled()
  })

  it.each(['PLAN', 'CLIENT_PDF', 'BACKEND_STREAM'])('%s 等待期间离页不会执行或保存旧结果', async (mode) => {
    const plan = deferred<{ data: { executionMode: string } }>()
    const blob = deferred<Blob>()
    api.getSelectedImagesPdfExportPlan.mockReturnValue(mode === 'PLAN'
      ? plan.promise
      : Promise.resolve({ data: { ...selectedPlan, executionMode: mode } }))
    clientPdf.createPdfFromImageUrls.mockReturnValue(blob.promise)
    api.downloadSelectedImagesPdf.mockReturnValue(blob.promise)
    api.createArchiveExportJob.mockResolvedValue({ data: pendingJob })
    const { scope, pdf } = setup()
    const running = pdf.exportSelectedPdf(images)
    await Promise.resolve()
    scope.stop()
    plan.resolve({ data: { ...selectedPlan, executionMode: 'BACKEND_JOB' } })
    blob.resolve(new Blob(['old-pdf']))
    await running
    expect(api.createArchiveExportJob).not.toHaveBeenCalled()
    expect(URL.createObjectURL).not.toHaveBeenCalled()
    expect(message.success).not.toHaveBeenCalled()
  })

  it.each(['selection', 'dispose'])('客户端合成在 %s 后主动取消取图', async (action) => {
    api.getSelectedImagesPdfExportPlan.mockResolvedValue({ data: { ...selectedPlan, executionMode: 'CLIENT_PDF' } })
    const blob = deferred<Blob>()
    clientPdf.createPdfFromImageUrls.mockReturnValue(blob.promise)
    const { scope, pdf } = setup()
    const running = pdf.exportSelectedPdf(images)
    await Promise.resolve()
    const signal = clientPdf.createPdfFromImageUrls.mock.calls[0][2] as AbortSignal | undefined
    expect(signal?.aborted).toBe(false)
    if (action === 'dispose') { scope.stop() }
    else { changeSelection() }
    expect(signal?.aborted).toBe(true)
    blob.resolve(new Blob(['old-pdf']))
    await running
    expect(URL.createObjectURL).not.toHaveBeenCalled()
  })

  it('旧请求报错和 finally 不影响切页后启动的新请求', async () => {
    const oldPlan = deferred<never>()
    const newPlan = deferred<{ data: { executionMode: string } }>()
    api.getSelectedImagesPdfExportPlan.mockReturnValueOnce(oldPlan.promise).mockReturnValueOnce(newPlan.promise)
    api.downloadSelectedImagesPdf.mockResolvedValue(new Blob(['new-pdf']))
    const { pdf } = setup()
    const oldRun = pdf.exportSelectedPdf(images)
    changeSelection()
    const newRun = pdf.exportSelectedPdf(otherImages)
    oldPlan.reject(new Error('过期请求失败'))
    await oldRun
    expect(message.error).not.toHaveBeenCalled()
    expect(pdf.exportingPdf.value).toBe(true)
    newPlan.resolve({ data: { ...selectedPlan, executionMode: 'BACKEND_STREAM' } })
    await newRun
    expect(pdf.exportingPdf.value).toBe(false)
    expect(api.downloadSelectedImagesPdf).toHaveBeenCalledWith([2])
    expect(URL.createObjectURL).toHaveBeenCalledTimes(1)
  })

  it('重复点击相同选择只请求一次规划', async () => {
    const plan = deferred<{ data: { executionMode: string } }>()
    api.getSelectedImagesPdfExportPlan.mockReturnValue(plan.promise)
    api.downloadSelectedImagesPdf.mockResolvedValue(new Blob(['pdf']))
    const { pdf } = setup()
    const first = pdf.exportSelectedPdf(images)
    const second = pdf.exportSelectedPdf(images)
    plan.resolve({ data: { ...selectedPlan, executionMode: 'BACKEND_STREAM' } })
    await Promise.all([first, second])
    expect(api.getSelectedImagesPdfExportPlan).toHaveBeenCalledTimes(1)
  })

  it('相同选页通知不会中断有效导出，规划使用开始时的影像快照', async () => {
    const plan = deferred<{ data: { executionMode: string } }>()
    api.getSelectedImagesPdfExportPlan.mockReturnValue(plan.promise)
    clientPdf.createPdfFromImageUrls.mockResolvedValue(new Blob(['pdf']))
    const { pdf } = setup()
    const mutable = images.map(image => ({ ...image }))
    const running = pdf.exportSelectedPdf(mutable)
    selected.value = images.map(image => ({ ...image }))
    mutable[0].imageUrl = '/changed-after-start.jpg'
    plan.resolve({ data: { ...selectedPlan, executionMode: 'CLIENT_PDF' } })
    await running
    expect(clientPdf.createPdfFromImageUrls).toHaveBeenCalledWith(['/test-1.jpg'], undefined, expect.any(AbortSignal))
    expect(message.success).toHaveBeenCalledTimes(1)
  })

  it('同一影像编号切换上架号时丢弃旧 PDF 规划，不能触发下载', async () => {
    const { pdf } = setup()
    selected.value = [{ id: 1, bah: '10000201', sjh: '20000201' }]
    const plan = deferred<unknown>()
    api.getSelectedImagesPdfExportPlan.mockReturnValueOnce(plan.promise)
    const pending = pdf.exportSelectedPdf(selected.value)
    selected.value = [{ id: 1, bah: '10000201', sjh: '20000202' }]
    plan.resolve({ data: { ...selectedPlan, executionMode: 'BACKEND_STREAM' } })
    await pending
    expect(api.downloadSelectedImagesPdf).not.toHaveBeenCalled()
    expect(HTMLAnchorElement.prototype.click).not.toHaveBeenCalled()
  })
})
