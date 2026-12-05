import type { PrintSettings } from './print-document'

export const PRINT_MARGIN_PRESETS = [0, 2, 5, 10, 20] as const
export function marginPresetValue(margins: PrintSettings['margins']) {
  return PRINT_MARGIN_PRESETS.find(value => Object.values(margins).every(side => side === value))
}
export function movePrintItem<T>(items: readonly T[], from: number, to: number): T[] {
  const next = [...items]
  if (!Number.isInteger(from) || !Number.isInteger(to) || from < 0 || to < 0 || from >= next.length || to >= next.length || from === to) { return next }
  next.splice(to, 0, next.splice(from, 1)[0])
  return next
}
export function resolvePrintFilename(value: string) {
  const name = value.trim().replace(/\.pdf$/i, '')
  if (!name || name.length > 192 || new TextEncoder().encode(name).length > 240 || /[. ]$/.test(name) || /^(?:CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])(?:\.|$)/i.test(name) || Array.from(value).some(char => char.charCodeAt(0) < 32 || char.charCodeAt(0) === 127 || '<>:"/\\|?*'.includes(char))) {
    throw new Error('请输入有效文件名，不含路径、特殊字符或系统保留名称')
  }
  return name
}
