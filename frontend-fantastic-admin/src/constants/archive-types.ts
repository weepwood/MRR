/**
 * 病案（档案袋）级别的类型。
 *
 * 数据来自 `mr_statistics.type` / `mr_archive.archive_type`：导入时随病案登记的
 * 档案类型，例如「住院病案」；源数据没给类型时后端落「未扫描」。这是一个自由文本
 * 字段，不是 `mr_scan.btype` 的影像/页面类型字典（01-病案首页、02-病程录…）。
 *
 * 两者容易混淆：一份病案里有很多页，每页（每张影像）有自己的 btype，但整份病案
 * 只有一个档案类型。统计、病案明细只应使用本文件的概念。
 */
export const UNSCANNED_ARCHIVE_TYPE = '未扫描'

export function isMissingArchiveType(value?: string | null): boolean {
  const text = String(value ?? '').trim()
  return !text || text === UNSCANNED_ARCHIVE_TYPE
}

/**
 * 病案类型列表的确定性排序。
 *
 * 后端 `byType` 按分组插入顺序返回，不稳定，直接渲染会让下拉框、图例每次刷新都换位置。
 * 有值的类型按名称排序，「未扫描」是没有类型时的兜底值，统一压到最后。
 */
export function compareArchiveTypeLabels(a: string, b: string): number {
  const leftMissing = isMissingArchiveType(a)
  const rightMissing = isMissingArchiveType(b)
  if (leftMissing !== rightMissing) {
    return leftMissing ? 1 : -1
  }
  return String(a ?? '').trim().localeCompare(String(b ?? '').trim(), 'zh-Hans-CN')
}
