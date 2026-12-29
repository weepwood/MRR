// Reserve room for the longest current label (术后病程录 / 04-术后病程录),
// not the active page's label. Both the trigger and layout allocator use this.
export function categoryWidths(showTypeCode = false) {
  return showTypeCode ? { trigger: 128, menu: 132 } : { trigger: 108, menu: 112 }
}

export const TOOLBAR_ITEMS = [
  { id: 'selection', label: '选中影像', horizontal: 32, vertical: 32 },
  { id: 'zoom', label: '缩放', horizontal: 68, vertical: 68 },
  { id: 'fit', label: '适应窗口 / 原始尺寸', horizontal: 32, vertical: 32 },
  { id: 'category', label: '影像分类', horizontal: categoryWidths().trigger, vertical: 32 },
  { id: 'printPage', label: '打印本页（单页）', horizontal: 32, vertical: 32 },
  { id: 'rotate', label: '旋转影像', horizontal: 68, vertical: 68 },
  { id: 'magnifier', label: '放大镜', horizontal: 32, vertical: 32 },
  { id: 'enhance', label: '图像增强', horizontal: 32, vertical: 32 },
  { id: 'mode', label: '普通 / 长图阅读', horizontal: 32, vertical: 32 },
] as const
export type ToolbarItemId = typeof TOOLBAR_ITEMS[number]['id']
const printLayout: ToolbarItemId[] = ['selection', 'zoom', 'fit', 'printPage', 'category']
function prefersPrint(items: ToolbarItemId[]) {
  return items.length === printLayout.length && items.every((id, index) => id === printLayout[index])
}
export const TOOLBAR_PRESETS: { name: string, items: ToolbarItemId[], external?: boolean }[] = [
  { name: '查阅打印', items: printLayout },
  { name: '标准阅读', external: true, items: ['selection', 'zoom', 'fit', 'category', 'printPage'] },
  { name: '极简阅读', items: ['selection'] },
  { name: '影像整理', items: ['selection', 'category', 'rotate'] },
  { name: '专业阅读', external: true, items: ['zoom', 'fit', 'rotate', 'magnifier', 'enhance', 'mode'] },
]
export function normalizeToolbarItems(value: unknown): ToolbarItemId[] {
  if (!Array.isArray(value)) { return [...TOOLBAR_PRESETS[0].items] }
  const valid = new Set<string>(TOOLBAR_ITEMS.map(item => item.id))
  return [...new Set(value.filter((id): id is ToolbarItemId => typeof id === 'string' && valid.has(id)))]
}
/**
 * Space reserved by the shell, mandatory navigation and utility controls.
 * The external drag handle consumes no layout space. Keep dimensions in sync
 * with the 32px control, 4px group gap and 8px shell inset in viewer CSS.
 */
export function toolbarSpace(host: { width: number, height: number }, direction: 'horizontal' | 'vertical', pageWidth: number, inline: boolean, items: ToolbarItemId[]) {
  const inset = host.width <= 720 ? 16 : 32
  const mandatory = direction === 'vertical'
    ? 166 + (inline ? 72 : 0)
    : 122 + pageWidth + (inline ? 84 : 0)
  const space = (direction === 'vertical' ? host.height : host.width) - inset - mandatory
  // 窄屏先将只读的缩放比例（44px + 间距）移到更多，为勾选和打印各留 32px + 间距。
  const reserved = prefersPrint(items) ? 72 : 0
  const scaleInMenu = inline && direction === 'horizontal' && space < reserved
  // 仅补足预留位，避免容器变窄时反而多展开一组工具。
  const available = scaleInMenu ? Math.min(reserved, space + 48) : space
  return { available: Math.max(0, available), scaleInMenu }
}

export function toolbarItemSize(id: ToolbarItemId, direction: 'horizontal' | 'vertical', showTypeCode = false) {
  return id === 'category' && direction === 'horizontal'
    ? categoryWidths(showTypeCode).trigger
    : TOOLBAR_ITEMS.find(tool => tool.id === id)![direction]
}

// 仅查阅打印预设为打印留位。自定义布局按原顺序整组收起，翻页和加载状态不参与分配。
export function splitToolbarItems(items: ToolbarItemId[], direction: 'horizontal' | 'vertical', available: number, gap = 4, showTypeCode = false) {
  const pinned: ToolbarItemId[] = []
  const preferPrint = prefersPrint(items)
  const printCost = toolbarItemSize('printPage', direction) + gap
  let remaining = Math.max(0, available)
  for (const id of items) {
    const cost = toolbarItemSize(id, direction, showTypeCode) + gap
    if (preferPrint && (id === 'zoom' || id === 'fit') && remaining < cost + printCost) { continue }
    if (remaining < cost) { break }
    pinned.push(id)
    remaining -= cost
  }
  const overflow = TOOLBAR_ITEMS.map(item => item.id).filter(id => !pinned.includes(id))
  if (preferPrint && overflow.includes('printPage')) {
    overflow.splice(overflow.indexOf('printPage'), 1)
    overflow.unshift('printPage')
  }
  return { pinned, overflow }
}
export function reorderToolbarItems(items: ToolbarItemId[], from: number, to: number) {
  if (from < 0 || to < 0 || from >= items.length || to >= items.length) { return [...items] }
  const result = [...items]
  result.splice(to, 0, result.splice(from, 1)[0])
  return result
}
