import type { GalleryImage } from '../types'
import type { PrintEnhancement } from './print-enhancement'
import type { LocalPrintLayout } from '@/utils/archive-print-template'
import { ARCHIVE_PRINT_MAX_IMAGES } from '@/utils/archive-export-budget'
import { defaultPrintTemplates, parsePrintTemplates, printGrid, printTemplateLayout } from '@/utils/archive-print-template'
import { getTypeLabel } from '../constants'
import { defaultEnhancement, validateEnhancement } from './print-enhancement'

export const PRINT_PAPERS = { A4: [210, 297], A3: [297, 420], A5: [148, 210], Letter: [215.9, 279.4] } as const
export interface PrintSettings {
  enhancement: PrintEnhancement
  pdfEncoding: 'lossless' | 'jpeg'
  paper: keyof typeof PRINT_PAPERS
  orientation: 'portrait' | 'landscape'
  margins: { top: number, bottom: number, left: number, right: number }
  perPage: 1 | 2 | 4
  autoRotate: boolean
  align: 'center' | 'top'
  pageNumbers: boolean
  originalPages: boolean
  header: boolean
  footer: string
  borderEnabled: boolean
  borderWidth: number
  showSystemWatermark: boolean
  watermarkText: string
  watermarkLayout: 'center' | 'tile'
  watermarkOpacity: number
  watermarkSize: number
  watermarkAngle: number
}

export function defaultPrintSettings(): PrintSettings {
  return {
    enhancement: defaultEnhancement(),
    pdfEncoding: 'lossless',
    paper: 'A4',
    orientation: 'portrait',
    margins: { top: 2, bottom: 2, left: 2, right: 2 },
    perPage: 1,
    autoRotate: true,
    align: 'center',
    pageNumbers: false,
    originalPages: false,
    header: false,
    footer: '',
    borderEnabled: true,
    borderWidth: 0.2,
    showSystemWatermark: false,
    watermarkText: '',
    watermarkLayout: 'center',
    watermarkOpacity: 14,
    watermarkSize: 22,
    watermarkAngle: -30,
  }
}

export function initialPrintLayout(local?: LocalPrintLayout, raw?: Record<string, string>) {
  const templates = local ? defaultPrintTemplates : parsePrintTemplates(raw ?? {})
  const id = local ?? templates.archivePrintTemplate
  const layout = printTemplateLayout(templates, id === 'four' ? 'single' : id)
  const perPage: PrintSettings['perPage'] = id === 'four' ? 4 : layout.perPage
  const prefix = id === 'double' ? 'archivePrintDouble' : 'archivePrintSingle'
  const configured = raw && Object.keys(defaultPrintTemplates).some(key => (key.startsWith(prefix) || key === 'archivePrintTemplate') && raw[key] !== undefined)
  const source = local ? '本机' : configured ? '全院' : '内置'
  const label = id === 'four' ? '四图' : id === 'double' ? '双图' : '单图'
  return { layout: { ...layout, perPage } as const, label: `${source} A4 ${label}` }
}

export type InitialPrintLayout = ReturnType<typeof initialPrintLayout>

function escape(value: unknown) {
  return String(value ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&#39;')
}

function finiteInRange(value: number, min: number, max: number) {
  return Number.isFinite(value) && value >= min && value <= max
}

export function createPrintPlan(images: readonly GalleryImage[], settings: PrintSettings, securityMark = '', securityOpacity = 14, filename = '影像打印') {
  if (!images.length || images.length > ARCHIVE_PRINT_MAX_IMAGES) {
    throw new Error(`请选择 1–${ARCHIVE_PRINT_MAX_IMAGES} 张影像，超出上限请分批打印`)
  }
  if (!Object.keys(PRINT_PAPERS).includes(settings.paper) || !['portrait', 'landscape'].includes(settings.orientation)
    || !['lossless', 'jpeg'].includes(settings.pdfEncoding) || ![1, 2, 4].includes(settings.perPage) || !['center', 'top'].includes(settings.align)
    || !['center', 'tile'].includes(settings.watermarkLayout)
    || ![settings.autoRotate, settings.pageNumbers, settings.originalPages, settings.header, settings.borderEnabled, settings.showSystemWatermark].every(value => typeof value === 'boolean')
    || typeof settings.footer !== 'string' || typeof settings.watermarkText !== 'string') {
    throw new Error('打印参数无效')
  }
  validateEnhancement(settings.enhancement)
  const [short, long] = PRINT_PAPERS[settings.paper]
  const [width, height] = settings.orientation === 'portrait' ? [short, long] : [long, short]
  const margins = { ...settings.margins }
  if (!(['top', 'bottom', 'left', 'right'] as const).every(key => finiteInRange(margins[key], 0, 50))
    || !finiteInRange(settings.borderWidth, 0, 10)
    || !finiteInRange(settings.watermarkOpacity, 5, 35) || !finiteInRange(settings.watermarkSize, 12, 40)
    || !finiteInRange(settings.watermarkAngle, -60, 60) || !finiteInRange(securityOpacity, 5, 35)) {
    throw new Error('打印参数超出允许范围')
  }
  const caseKey = (image: GalleryImage) => JSON.stringify([image.bah || '', image.sjh || ''])
  if (images.some(image => caseKey(image) !== caseKey(images[0]))) {
    throw new Error('不能混合打印不同病案的影像')
  }
  const copy = images.map((image) => {
    const src = String(image.imageUrl || '').trim()
    if (!src || !/^(?:https?:\/\/|\/[^/]|blob:|data:image\/(?:png|jpeg|webp|svg\+xml)[;,])/i.test(src)) {
      throw new Error('部分影像缺少有效访问地址，请刷新后重试')
    }
    return { ...image, imageUrl: src }
  })
  const { columns, rows, headerHeight, footerHeight, gap, cellWidth, cellHeight } = printGrid(width, height, settings)
  const borderWidth = settings.borderEnabled ? settings.borderWidth : 0
  const imageBoxHeight = cellHeight - (settings.originalPages ? 5 : 0)
  const imageWidth = cellWidth - borderWidth * 2
  const imageHeight = imageBoxHeight - borderWidth * 2
  if (!Number.isFinite(imageWidth) || !Number.isFinite(imageHeight) || imageWidth < 20 || imageHeight < 20) {
    throw new Error('当前边距或排版使影像区域过小')
  }
  const sheets: GalleryImage[][] = []
  for (let i = 0; i < copy.length; i += settings.perPage) {
    sheets.push(copy.slice(i, i + settings.perPage))
  }
  return {
    settings: { ...settings, margins, enhancement: { ...settings.enhancement } },
    images: copy,
    sheets,
    width,
    height,
    columns,
    rows,
    gap,
    cellWidth,
    cellHeight,
    borderWidth,
    imageWidth,
    imageHeight,
    imageBoxHeight,
    headerHeight,
    footerHeight,
    securityMark,
    securityOpacity,
    filename,
  }
}

export type PrintPlan = ReturnType<typeof createPrintPlan>

export function buildPrintDocument(plan: PrintPlan, previewIndex?: number) {
  const { settings: s, width, height, cellWidth, cellHeight, imageWidth, imageHeight, imageBoxHeight, borderWidth, securityMark } = plan
  const watermark = (text: string, required: boolean) => {
    if (!text) { return '' }
    const tile = required || s.watermarkLayout === 'tile'
    const count = tile ? 9 : 1
    return `<div class="print-watermark ${tile ? 'tile' : ''}" style="opacity:${(required ? plan.securityOpacity : s.watermarkOpacity) / 100};font-size:${required ? 12 : s.watermarkSize}pt">${Array.from({ length: count }, () => `<span style="transform:rotate(${required ? -25 : s.watermarkAngle}deg)">${escape(text.slice(0, 120))}</span>`).join('')}</div>`
  }
  const pages = plan.sheets.map((sheet, index) => `<section class="print-page" data-sheet="${index}">
    ${s.header ? `<header>住院病案 · ${escape(sheet[0].bah || '')}</header>` : ''}
    <div class="print-grid">${sheet.map(image => `<div class="print-cell">
      <div class="print-image-box"><img src="${escape(image.imageUrl)}" alt="P${escape(image.pages ?? '-')}" /></div>
      ${s.originalPages ? `<div class="source-page">P${escape(image.pages ?? '-')} · ${escape(getTypeLabel(image.btype))}</div>` : ''}
    </div>`).join('')}</div>
    ${plan.footerHeight ? `<footer><span>${escape(s.footer.slice(0, 80))}</span><span>${s.pageNumbers ? `${index + 1} / ${plan.sheets.length}` : ''}</span></footer>` : ''}
    ${watermark(s.showSystemWatermark ? securityMark : '', true)}${watermark(s.watermarkText, false)}
  </section>`).join('')
  return `<!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="referrer" content="no-referrer"><title>${escape(plan.filename)}</title><style>
    @page { size: ${width}mm ${height}mm; margin: 0; }
    * { box-sizing: border-box; margin: 0; padding: 0; }
    html,body { background:white; color:#111827; font-family:Arial,"Microsoft YaHei",sans-serif; }
    .print-page { position:relative; width:${width}mm; height:${height - 0.6}mm; padding:${s.margins.top}mm ${s.margins.right}mm ${s.margins.bottom}mm ${s.margins.left}mm; overflow:hidden; break-after:page; page-break-after:always; break-inside: avoid; page-break-inside:avoid; }
    .print-page:last-child { break-after:auto; page-break-after:auto; }
    header,footer { height:7mm; font-size:9pt; display:flex; align-items:center; overflow:hidden; white-space:nowrap; }
    footer > :first-child { flex:1; min-width:0; overflow:hidden; text-overflow:ellipsis; }
    footer > :last-child:not(:empty) { flex:0 0 20mm; text-align:right; }
    .print-grid { display:grid; grid-template-columns:repeat(${plan.columns},${cellWidth}mm); grid-template-rows:repeat(${plan.rows},${cellHeight}mm); gap:${plan.gap}mm; }
    .print-cell { width:${cellWidth}mm; height:${cellHeight}mm; overflow:hidden; }
    .print-image-box { position:relative; width:${cellWidth}mm; height:${imageBoxHeight}mm; border:${borderWidth}mm solid #111827; overflow:hidden; }
    .print-image-box img { position:absolute; left:50%; top:50%; width:${imageWidth}mm; height:${imageHeight}mm; transform:translate(-50%,-50%); object-fit:contain; object-position:${s.align === 'top' ? 'center top' : 'center'}; }
    .print-image-box img.rotate-landscape { width:${imageHeight}mm; height:${imageWidth}mm; transform:translate(-50%,-50%) rotate(-90deg); object-position:center; }
    .source-page { height:5mm; font-size:8pt; line-height:5mm; text-align:center; overflow:hidden; }
    .print-watermark { position:absolute; inset:0; display:flex; align-items:center; justify-content:center; color:#222; pointer-events:none; overflow:hidden; }
    .print-watermark.tile { display:grid; grid-template-columns:repeat(3,1fr); grid-template-rows:repeat(3,1fr); }
    .print-watermark span { text-align:center; overflow-wrap:anywhere; }
  </style>${previewIndex !== undefined ? `<style id="preview-sheet-style">@media screen { .print-page:not([data-sheet="${Math.max(0, Math.min(plan.sheets.length - 1, Math.trunc(previewIndex)))}"]) { display:none; } }</style>` : ''}</head><body>${pages}</body></html>`
}

export function preparePrintImages(doc: Document, plan: PrintPlan) {
  for (const image of Array.from(doc.images)) {
    const landscapeSlot = plan.imageWidth > plan.imageHeight
    const rotate = plan.settings.autoRotate && image.naturalWidth !== image.naturalHeight
      && (image.naturalWidth > image.naturalHeight) !== landscapeSlot
    image.classList.toggle('rotate-landscape', rotate)
  }
}
