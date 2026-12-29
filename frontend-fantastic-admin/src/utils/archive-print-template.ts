export type PrintTemplateId = 'single' | 'double'
export type LocalPrintLayout = PrintTemplateId | 'four'
export interface ArchivePrintSettings {
  archivePrintTemplate: PrintTemplateId
  archivePrintSingleOrientation: 'portrait' | 'landscape'
  archivePrintSingleMargin: number
  archivePrintSingleAutoRotate: boolean
  archivePrintSinglePageNumbers: boolean
  archivePrintDoubleOrientation: 'portrait' | 'landscape'
  archivePrintDoubleMargin: number
  archivePrintDoubleAutoRotate: boolean
  archivePrintDoublePageNumbers: boolean
}

export const defaultPrintTemplates: Readonly<ArchivePrintSettings> = {
  archivePrintTemplate: 'single',
  archivePrintSingleOrientation: 'portrait',
  archivePrintSingleMargin: 2,
  archivePrintSingleAutoRotate: true,
  archivePrintSinglePageNumbers: false,
  archivePrintDoubleOrientation: 'landscape',
  archivePrintDoubleMargin: 2,
  archivePrintDoubleAutoRotate: true,
  archivePrintDoublePageNumbers: false,
}

export const printTemplates = [
  { id: 'single', title: 'A4 单图', perPage: 1, orientation: 'archivePrintSingleOrientation', margin: 'archivePrintSingleMargin', rotate: 'archivePrintSingleAutoRotate', pages: 'archivePrintSinglePageNumbers' },
  { id: 'double', title: 'A4 双图', perPage: 2, orientation: 'archivePrintDoubleOrientation', margin: 'archivePrintDoubleMargin', rotate: 'archivePrintDoubleAutoRotate', pages: 'archivePrintDoublePageNumbers' },
] as const

export function parsePrintTemplates(source: Record<string, unknown>): ArchivePrintSettings {
  const result = { ...defaultPrintTemplates }
  if (source.archivePrintTemplate === 'double') { result.archivePrintTemplate = 'double' }
  for (const fields of printTemplates) {
    const orientation = source[fields.orientation]
    if (orientation === 'portrait' || orientation === 'landscape') { result[fields.orientation] = orientation }
    const margin = source[fields.margin]
    if ((typeof margin === 'number' || typeof margin === 'string') && /^(?:\d|[1-4]\d|50)$/.test(String(margin))) { result[fields.margin] = Number(margin) }
    for (const key of [fields.rotate, fields.pages]) {
      if (source[key] === true || source[key] === 'true') { result[key] = true }
      if (source[key] === false || source[key] === 'false') { result[key] = false }
    }
  }
  return result
}

/** 只复制纸面参数，增强、患者信息、页脚和水印由原打印流程管理。 */
export function printTemplateLayout(settings: ArchivePrintSettings, id: PrintTemplateId = settings.archivePrintTemplate) {
  const fields = id === 'double' ? printTemplates[1] : printTemplates[0]
  const margin = settings[fields.margin]
  return {
    paper: 'A4' as const,
    perPage: fields.perPage,
    orientation: settings[fields.orientation],
    margins: { top: margin, bottom: margin, left: margin, right: margin },
    autoRotate: settings[fields.rotate],
    pageNumbers: settings[fields.pages],
  }
}

// 模板示意和实际打印共用分格算法，保留浏览器分页时的舍入余量。
export function printGrid(width: number, height: number, settings: {
  perPage: number
  margins: { top: number, bottom: number, left: number, right: number }
  pageNumbers: boolean
  header?: boolean
  footer?: string
}) {
  const { margins } = settings
  const columns = settings.perPage === 4 || (settings.perPage === 2 && width > height) ? 2 : 1
  const rows = settings.perPage / columns
  const headerHeight = settings.header ? 7 : 0
  const footerHeight = settings.pageNumbers || settings.footer ? 7 : 0
  const gap = 3
  const contentWidth = width - margins.left - margins.right
  const contentHeight = height - 0.6 - margins.top - margins.bottom - headerHeight - footerHeight
  const cellWidth = (contentWidth - gap * (columns - 1)) / columns
  const cellHeight = (contentHeight - gap * (rows - 1)) / rows
  return { columns, rows, headerHeight, footerHeight, gap, contentWidth, contentHeight, cellWidth, cellHeight }
}

export function includePrintOriginals(keys: Set<string>, target: string | undefined) {
  const switching = keys.has('archivePrintTemplate')
  for (const fields of printTemplates) {
    const layout = [fields.orientation, fields.margin, fields.rotate, fields.pages]
    if ((switching && target === fields.id) || layout.some(key => keys.has(key))) {
      keys.add('archivePrintTemplate')
      layout.forEach(key => keys.add(key))
    }
  }
}
