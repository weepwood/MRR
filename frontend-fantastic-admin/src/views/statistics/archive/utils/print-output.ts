import type { PrintPlan } from './print-document'
import type { ClientPdfImage } from '@/utils/client-pdf'
import { ARCHIVE_LAYOUT_PDF_MAX_IMAGES, requireArchiveExportSize } from '@/utils/archive-export-budget'
import { buildPdfBlob, fetchImageBlob, loadImageSource } from '@/utils/client-pdf'
import { getTypeLabel } from '../constants'
import { advisePrintEnhancement, PRINT_ADVICE_EDGE } from './print-advice'
import { createPrintPlan } from './print-document'
import { enhancementActive, MAX_ENHANCE_PIXELS } from './print-enhancement'
import { createEnhancementWorker } from './print-enhancement-worker'

function check(signal: AbortSignal) {
  if (signal.aborted) { throw new DOMException('输出已取消', 'AbortError') }
}
function canvasBlob(canvas: HTMLCanvasElement, type: string, quality?: number) {
  return new Promise<Blob>((resolve, reject) => canvas.toBlob(blob => blob ? resolve(blob) : reject(new Error('影像转换失败')), type, quality))
}
function context(canvas: HTMLCanvasElement) {
  const ctx = canvas.getContext('2d', { alpha: false, willReadFrequently: true })
  if (!ctx) { throw new Error('无法创建影像画布') }
  ctx.fillStyle = '#fff'
  ctx.fillRect(0, 0, canvas.width, canvas.height)
  return ctx
}

/** Explicit analysis of one original page, using the existing authorized source path. */
export async function analyzeOriginalImage(imageUrl: string, signal: AbortSignal) {
  check(signal)
  const blob = await fetchImageBlob(imageUrl, signal)
  requireArchiveExportSize(blob.size)
  const decoded = await loadImageSource(blob)
  const canvas = document.createElement('canvas')
  try {
    check(signal)
    if (!decoded.width || !decoded.height || decoded.width * decoded.height > MAX_ENHANCE_PIXELS || Math.max(decoded.width, decoded.height) > 8192) { throw new Error('影像超出分析尺寸预算') }
    const scale = Math.min(1, PRINT_ADVICE_EDGE / Math.max(decoded.width, decoded.height))
    canvas.width = Math.max(1, Math.round(decoded.width * scale))
    canvas.height = Math.max(1, Math.round(decoded.height * scale))
    const ctx = context(canvas)
    ctx.drawImage(decoded.source, 0, 0, canvas.width, canvas.height)
    const data = ctx.getImageData(0, 0, canvas.width, canvas.height)
    return advisePrintEnhancement(data.data, data.width, data.height)
  }
  finally { decoded.cleanup(); canvas.width = canvas.height = 0 }
}

/**
 * One output snapshot is shared by preview and native print. Revoke every
 * derived URL on replacement, cancellation or dialog close.
 */
export async function prepareEnhancedPlan(plan: PrintPlan, signal: AbortSignal, onProgress?: (n: number) => void) {
  const urls: string[] = []
  const release = () => { urls.splice(0).forEach(url => URL.revokeObjectURL(url)) }
  if (!enhancementActive(plan.settings.enhancement)) { return { plan, release } }
  let worker: ReturnType<typeof createEnhancementWorker> | undefined
  try {
    let bytes = 0
    const images = []
    for (const image of plan.images) {
      check(signal)
      const blob = await fetchImageBlob(image.imageUrl!, signal)
      requireArchiveExportSize(blob.size)
      const decoded = await loadImageSource(blob)
      const canvas = document.createElement('canvas')
      try {
        check(signal)
        if (!decoded.width || !decoded.height || decoded.width * decoded.height > MAX_ENHANCE_PIXELS || Math.max(decoded.width, decoded.height) > 8192) {
          throw new Error('单张影像超出增强尺寸预算，请使用原始影像打印')
        }
        canvas.width = decoded.width
        canvas.height = decoded.height
        const ctx = context(canvas)
        ctx.drawImage(decoded.source, 0, 0)
        const pixels = ctx.getImageData(0, 0, canvas.width, canvas.height)
        worker ??= createEnhancementWorker()
        const enhanced = await worker.enhance(pixels, plan.settings.enhancement, signal)
        check(signal)
        ctx.putImageData(enhanced, 0, 0)
        const output = await canvasBlob(canvas, 'image/png')
        check(signal)
        bytes += output.size
        requireArchiveExportSize(bytes)
        const url = URL.createObjectURL(output)
        urls.push(url)
        images.push({ ...image, imageUrl: url })
        onProgress?.(images.length)
      }
      finally {
        decoded.cleanup()
        canvas.width = canvas.height = 0
      }
      await new Promise<void>(resolve => setTimeout(resolve, 0))
    }
    check(signal)
    return { plan: createPrintPlan(images, plan.settings, plan.securityMark, plan.securityOpacity, plan.filename), release }
  }
  catch (error) { release(); throw error }
  finally { worker?.terminate() }
}

/**
 * All current layout decorations are rendered into the PDF page.
 * Raster text is not searchable; no decorations may be silently omitted.
 */
export function supportsDirectPdf(plan: PrintPlan) {
  return plan.images.length > 0 && plan.images.length <= ARCHIVE_LAYOUT_PDF_MAX_IMAGES
}

function drawText(ctx: CanvasRenderingContext2D, text: string, x: number, y: number, width: number, pt: number, align: CanvasTextAlign = 'left') {
  if (!text || width <= 0) { return }
  ctx.fillStyle = '#111827'
  ctx.font = `${pt * 25.4 / 72}px Arial, "Microsoft YaHei", sans-serif`
  ctx.textAlign = align
  ctx.textBaseline = 'middle'
  // Clip rather than squeezing text to unreadable size.
  ctx.save()
  ctx.beginPath()
  ctx.rect(align === 'right' ? x - width : align === 'center' ? x - width / 2 : x, y - 3.5, width, 7)
  ctx.clip()
  ctx.fillText(text, x, y)
  ctx.restore()
}

function drawWatermark(ctx: CanvasRenderingContext2D, plan: PrintPlan, text: string, required: boolean) {
  if (!text) { return }
  const s = plan.settings
  const tile = required || s.watermarkLayout === 'tile'
  const n = tile ? 3 : 1
  const pt = required ? 12 : s.watermarkSize
  ctx.save()
  ctx.globalAlpha = (required ? plan.securityOpacity : s.watermarkOpacity) / 100
  ctx.fillStyle = '#222'
  ctx.font = `${pt * 25.4 / 72}px Arial, "Microsoft YaHei", sans-serif`
  ctx.textAlign = 'center'
  ctx.textBaseline = 'middle'
  for (let y = 0; y < n; y++) {
    for (let x = 0; x < n; x++) {
      ctx.save()
      ctx.translate((x + 0.5) * plan.width / n, (y + 0.5) * (plan.height - 0.6) / n)
      ctx.rotate((required ? -25 : s.watermarkAngle) * Math.PI / 180)
      const limit = plan.width / n
      const lines: string[] = []
      let line = ''
      for (const char of text.slice(0, 120)) {
        if (line && ctx.measureText(line + char).width > limit) { lines.push(line); line = '' }
        line += char
      }
      if (line) { lines.push(line) }
      const lineHeight = pt * 25.4 / 72 * 1.2
      lines.forEach((value, i) => ctx.fillText(value, 0, (i - (lines.length - 1) / 2) * lineHeight))
      ctx.restore()
    }
  }
  ctx.restore()
}

async function encodePaper(canvas: HTMLCanvasElement, ctx: CanvasRenderingContext2D, lossless: boolean): Promise<ClientPdfImage> {
  if (!lossless) { return { blob: await canvasBlob(canvas, 'image/jpeg', 0.98), width: canvas.width, height: canvas.height } }
  const rgba = ctx.getImageData(0, 0, canvas.width, canvas.height).data
  const rgb = new Uint8Array(canvas.width * canvas.height * 3)
  for (let i = 0, j = 0; i < rgba.length; i += 4, j += 3) {
    rgb[j] = rgba[i]
    rgb[j + 1] = rgba[i + 1]
    rgb[j + 2] = rgba[i + 2]
  }
  // Use zlib-wrapped DEFLATE where supported; older browsers get raw RGB
  // (still lossless) subject to exactly the same output budget.
  const raw = new Blob([rgb])
  const compressed = typeof CompressionStream === 'function'
    ? await new Response(raw.stream().pipeThrough(new CompressionStream('deflate'))).blob()
    : null
  return { blob: compressed || raw, encoding: compressed ? 'flate' : 'raw', width: canvas.width, height: canvas.height }
}

export async function createPrintLayoutPdf(plan: PrintPlan, signal: AbortSignal, onProgress?: (n: number) => void) {
  if (!supportsDirectPdf(plan)) { throw new Error(`排版 PDF 最多 ${ARCHIVE_LAYOUT_PDF_MAX_IMAGES} 张影像，请分批导出`) }
  const dpi = 300
  const px = dpi / 25.4
  const pages: ClientPdfImage[] = []
  let bytes = 0
  for (const [index, sheet] of plan.sheets.entries()) {
    check(signal)
    const canvas = document.createElement('canvas')
    canvas.width = Math.round(plan.width * px)
    canvas.height = Math.round(plan.height * px)
    if (canvas.width * canvas.height > 20_000_000) { throw new Error('纸张超出 PDF 合成尺寸预算') }
    try {
      const ctx = context(canvas)
      ctx.scale(canvas.width / plan.width, canvas.height / plan.height)
      ctx.imageSmoothingQuality = 'high'
      const s = plan.settings
      const contentWidth = plan.width - s.margins.left - s.margins.right
      if (s.header) { drawText(ctx, `住院病案 · ${sheet[0].bah || ''}`, s.margins.left, s.margins.top + 3.5, contentWidth, 9) }
      for (const [i, image] of sheet.entries()) {
        check(signal)
        const blob = await fetchImageBlob(image.imageUrl!, signal)
        requireArchiveExportSize(blob.size)
        const decoded = await loadImageSource(blob)
        try {
          check(signal)
          const x = plan.settings.margins.left + i % plan.columns * (plan.cellWidth + plan.gap)
          const y = plan.settings.margins.top + plan.headerHeight + Math.floor(i / plan.columns) * (plan.cellHeight + plan.gap)
          const bw = plan.borderWidth
          if (bw > 0) {
            ctx.fillStyle = '#111827'
            ctx.fillRect(x, y, plan.cellWidth, plan.imageBoxHeight)
            ctx.fillStyle = '#fff'
            ctx.fillRect(x + bw, y + bw, plan.imageWidth, plan.imageHeight)
          }
          const rotate = plan.settings.autoRotate && decoded.width !== decoded.height && (decoded.width > decoded.height) !== (plan.imageWidth > plan.imageHeight)
          const w = rotate ? decoded.height : decoded.width
          const h = rotate ? decoded.width : decoded.height
          const scale = Math.min(plan.imageWidth / w, plan.imageHeight / h)
          ctx.save()
          ctx.translate(x + bw + plan.imageWidth / 2, y + bw + (plan.settings.align === 'top' && !rotate ? h * scale / 2 : plan.imageHeight / 2))
          if (rotate) { ctx.rotate(-Math.PI / 2) }
          ctx.drawImage(decoded.source, -decoded.width * scale / 2, -decoded.height * scale / 2, decoded.width * scale, decoded.height * scale)
          ctx.restore()
          if (s.originalPages) { drawText(ctx, `P${image.pages ?? '-'} · ${getTypeLabel(image.btype)}`, x + plan.cellWidth / 2, y + plan.imageBoxHeight + 2.5, plan.cellWidth, 8, 'center') }
        }
        finally { decoded.cleanup() }
      }
      if (plan.footerHeight) {
        const y = plan.height - 0.6 - s.margins.bottom - 3.5
        drawText(ctx, s.footer.slice(0, 80), s.margins.left, y, contentWidth - (s.pageNumbers ? 20 : 0), 9)
        if (s.pageNumbers) { drawText(ctx, `${index + 1} / ${plan.sheets.length}`, plan.width - s.margins.right, y, 20, 9, 'right') }
      }
      if (s.showSystemWatermark) { drawWatermark(ctx, plan, plan.securityMark, true) }
      drawWatermark(ctx, plan, s.watermarkText, false)
      const page = await encodePaper(canvas, ctx, s.pdfEncoding === 'lossless')
      check(signal)
      bytes += page.blob.size
      requireArchiveExportSize(bytes)
      pages.push(page)
      onProgress?.(index + 1)
    }
    finally { canvas.width = canvas.height = 0 }
  }
  check(signal)
  return buildPdfBlob(pages, { width: plan.width * 72 / 25.4, height: plan.height * 72 / 25.4 })
}
