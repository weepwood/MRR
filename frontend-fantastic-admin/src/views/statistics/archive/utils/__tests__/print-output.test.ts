import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { createPrintPlan, defaultPrintSettings } from '../print-document'
import { analyzeOriginalImage, createPrintLayoutPdf, prepareEnhancedPlan } from '../print-output'

const io = vi.hoisted(() => ({
  fetchImageBlob: vi.fn(),
  loadImageSource: vi.fn(),
  buildPdfBlob: vi.fn(),
}))
const worker = vi.hoisted(() => ({ enhance: vi.fn(), terminate: vi.fn() }))
vi.mock('@/utils/client-pdf', () => io)
vi.mock('../print-enhancement-worker', () => ({ createEnhancementWorker: () => worker }))

const images = [1, 2].map(id => ({ id, bah: 'synthetic', imageUrl: `/image/${id}`, pages: id, btype: 2 }))
function enhanced() {
  const settings = defaultPrintSettings()
  settings.enhancement.mode = 'gray'
  return createPrintPlan(images, settings)
}
const cleanup = vi.fn()
const revoke = vi.fn()
const ctx = {
  fillRect: vi.fn(),
  drawImage: vi.fn(),
  putImageData: vi.fn(),
  scale: vi.fn(),
  translate: vi.fn(),
  save: vi.fn(),
  restore: vi.fn(),
  rotate: vi.fn(),
  rect: vi.fn(),
  clip: vi.fn(),
  fillText: vi.fn(),
  beginPath: vi.fn(),
  measureText: vi.fn(() => ({ width: 3 })),
  getImageData: vi.fn(() => ({ width: 2, height: 1, data: Uint8ClampedArray.of(1, 2, 3, 255, 4, 5, 6, 255) })),
}
let controller: AbortController
const decoded = { width: 2, height: 1, source: {}, cleanup }
beforeEach(() => {
  vi.clearAllMocks()
  controller = new AbortController()
  io.fetchImageBlob.mockResolvedValue(new Blob(['fixture']))
  io.loadImageSource.mockResolvedValue(decoded)
  io.buildPdfBlob.mockReturnValue(new Blob(['pdf']))
  worker.enhance.mockImplementation(async image => image)
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(ctx as unknown as CanvasRenderingContext2D)
  vi.spyOn(HTMLCanvasElement.prototype, 'toBlob').mockImplementation((done, type) => done(new Blob(['encoded'], { type })))
  let index = 0
  vi.stubGlobal('URL', class extends URL {
    static createObjectURL = () => `blob:output-${++index}`
    static revokeObjectURL = revoke
  })
})
afterEach(() => {
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

it('preserves the original plan, prepares copies in order and releases each exactly once', async () => {
  const plan = enhanced()
  const progress = vi.fn()
  const copy = await prepareEnhancedPlan(plan, controller.signal, progress)
  expect(progress.mock.calls).toEqual([[1], [2]])
  expect(plan.images.map(i => i.imageUrl)).toEqual(['/image/1', '/image/2'])
  expect(copy.plan.images.map(i => i.imageUrl)).toEqual(['blob:output-1', 'blob:output-2'])
  expect(worker.terminate).toHaveBeenCalledTimes(1)
  expect(cleanup).toHaveBeenCalledTimes(2)
  expect(revoke).not.toHaveBeenCalled()
  copy.release()
  copy.release()
  expect(revoke.mock.calls).toEqual([['blob:output-1'], ['blob:output-2']])
})

it('keeps the original without fetching for an inactive effect and stops before decoding on abort', async () => {
  const plan = createPrintPlan(images, defaultPrintSettings())
  expect((await prepareEnhancedPlan(plan, controller.signal)).plan).toBe(plan)
  controller.abort()
  await expect(analyzeOriginalImage('/fixture', controller.signal)).rejects.toMatchObject({ name: 'AbortError' })
  await expect(prepareEnhancedPlan(enhanced(), controller.signal)).rejects.toMatchObject({ name: 'AbortError' })
  expect(io.fetchImageBlob).not.toHaveBeenCalled()
})

it('revokes completed pages when a later enhancement fails, including its decoder and worker', async () => {
  worker.enhance.mockResolvedValueOnce({}).mockRejectedValueOnce(new Error('synthetic failure'))
  await expect(prepareEnhancedPlan(enhanced(), controller.signal)).rejects.toThrow('synthetic failure')
  expect(revoke).toHaveBeenCalledExactlyOnceWith('blob:output-1')
  expect(cleanup).toHaveBeenCalledTimes(2)
  expect(worker.terminate).toHaveBeenCalledTimes(1)
})

it('rejects excessive dimensions and unavailable canvas before output and releases decoded sources', async () => {
  io.loadImageSource.mockResolvedValueOnce({ ...decoded, width: 8193 })
    .mockResolvedValueOnce({ ...decoded, width: 4096, height: 4096 })
  await expect(analyzeOriginalImage('/fixture', controller.signal)).rejects.toThrow('分析尺寸预算')
  await expect(prepareEnhancedPlan(enhanced(), controller.signal)).rejects.toThrow('增强尺寸预算')
  vi.mocked(HTMLCanvasElement.prototype.getContext).mockReturnValueOnce(null)
  await expect(analyzeOriginalImage('/fixture', controller.signal)).rejects.toThrow('无法创建影像画布')
  expect(cleanup).toHaveBeenCalledTimes(3)
  expect(ctx.drawImage).not.toHaveBeenCalled()
})

it('analyzes original samples without submitting an enhancement or PDF', async () => {
  const advice = await analyzeOriginalImage('/fixture', controller.signal)
  expect(advice.reason).toBeTruthy()
  expect(ctx.drawImage).toHaveBeenCalledWith(decoded.source, 0, 0, 2, 1)
  expect(cleanup).toHaveBeenCalledTimes(1)
  expect(worker.enhance).not.toHaveBeenCalled()
  expect(io.buildPdfBlob).not.toHaveBeenCalled()
})

it.each(['lossless', 'jpeg'] as const)('builds %s PDF with header, page labels and required watermark', async (pdfEncoding) => {
  vi.stubGlobal('CompressionStream', undefined)
  const settings = { ...defaultPrintSettings(), header: true, borderEnabled: true, originalPages: true, footer: 'footer', pageNumbers: true, watermarkText: 'copy', showSystemWatermark: true, pdfEncoding }
  const plan = createPrintPlan([images[0]], settings, 'required')
  const progress = vi.fn()
  await createPrintLayoutPdf(plan, controller.signal, progress)
  expect(progress).toHaveBeenCalledExactlyOnceWith(1)
  expect(cleanup).toHaveBeenCalledTimes(1)
  const labels = ctx.fillText.mock.calls.map(call => call[0])
  expect(labels).toContain('required')
  expect(labels).toContain('copy')
  expect(labels).toContain('footer')
  expect(labels).toContain('1 / 1')
  expect(ctx.rotate).toHaveBeenCalledWith(-Math.PI / 2)
  const [page] = io.buildPdfBlob.mock.calls[0][0]
  if (pdfEncoding === 'lossless') {
    expect(page.encoding).toBe('raw')
    expect(page.blob.size).toBe(page.width * page.height * 3)
  }
  else { expect(page.blob.type).toBe('image/jpeg') }
})

it('does not return a partial PDF when encoding fails or the job is cancelled after decode', async () => {
  const plan = createPrintPlan([images[0]], { ...defaultPrintSettings(), pdfEncoding: 'jpeg' })
  vi.mocked(HTMLCanvasElement.prototype.toBlob).mockImplementationOnce(done => done(null))
  await expect(createPrintLayoutPdf(plan, controller.signal)).rejects.toThrow('影像转换失败')
  io.loadImageSource.mockImplementationOnce(async () => { controller.abort(); return decoded })
  await expect(createPrintLayoutPdf(plan, controller.signal)).rejects.toMatchObject({ name: 'AbortError' })
  expect(cleanup).toHaveBeenCalledTimes(2)
  expect(io.buildPdfBlob).not.toHaveBeenCalled()
})
