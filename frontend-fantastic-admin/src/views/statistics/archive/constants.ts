import type { TypeOption, TypeStatItem } from './types'
import {
  getMedicalRecordTypeLabel,
  MEDICAL_RECORD_TYPES,
} from '@/constants/medical-record-types'
import { ARCHIVE_IMAGE_VERSIONS_STORAGE_KEY, archiveStorageAvailable } from '@/utils/archive-local-state'

export const TYPE_OPTIONS: TypeOption[] = MEDICAL_RECORD_TYPES.map(item => ({ ...item }))

export const TYPE_OPTION_MAP = new Map<number, TypeOption>(
  TYPE_OPTIONS.map(item => [item.value, item]),
)

export const MIN_BAH_LENGTH = 1
export const LARGE_ARCHIVE_THRESHOLD = 100

// 缩略图和主预览使用同一查询状态，不把失败或筛选无结果描述成病案没有影像。
export const ARCHIVE_EMPTY_COPY = {
  idle: { preview: '暂无可预览影像', thumbnails: '等待查询' },
  loading: { preview: '正在查询影像', thumbnails: '正在查询…' },
  empty: { preview: '未查询到影像', thumbnails: '暂无缩略图' },
  filtered: { preview: '当前类型暂无影像', thumbnails: '当前类型暂无缩略图' },
  error: { preview: '查询未完成', thumbnails: '查询未完成，未加载缩略图' },
} as const

export type ArchiveEmptyKind = keyof typeof ARCHIVE_EMPTY_COPY

export function getTypeLabel(type?: number | string | null, showCode = false): string {
  const label = type ? getMedicalRecordTypeLabel(type) : '未分类'
  return showCode ? label : label.replace(/^\d{2}-/, '')
}

export function normalizeText(value: unknown): string {
  const text = String(value ?? '').trim()
  return text && text.toUpperCase() !== 'NULL' ? text : '-'
}

export function formatDate(value: string | undefined): string {
  if (!value) {
    return '-'
  }
  return String(value).replace(/\//g, '-')
}

export function buildTypeStats(images: { btype?: number | null }[], showCode = false): TypeStatItem[] {
  const counts = new Map<number, number>()
  for (const item of images) {
    const type = Number(item.btype || 0)
    counts.set(type, (counts.get(type) || 0) + 1)
  }
  return TYPE_OPTIONS.map(item => ({ ...item, label: getTypeLabel(item.value, showCode), count: counts.get(item.value) || 0 }))
}

/**
 * img_url 由后端按照系统 imageSource 设置生成；ossUrl 仅作为旧响应兼容兜底。
 */
export function resolveImageUrl(
  item: { ossUrl?: string, img_url?: string },
  cacheBuster?: number,
  apiBaseUrl?: string,
): string {
  const url = item.img_url || item.ossUrl || ''
  const resolvedUrl = apiBaseUrl && url.startsWith('/api/')
    ? `${apiBaseUrl.replace(/\/$/, '')}${url}`
    : url
  // Inline and object URLs identify local bytes, not HTTP resources.
  if (!resolvedUrl || !cacheBuster || /^(?:data|blob):/i.test(resolvedUrl)) {
    return resolvedUrl
  }
  return `${resolvedUrl}${resolvedUrl.includes('?') ? '&' : '?'}_=${cacheBuster}`
}

function imageVersionKey(bah: string, sjh: string): string {
  return `${bah || 'none'}:${sjh || 'none'}`
}

function readImageVersions(): Record<string, number> {
  try {
    if (!archiveStorageAvailable(localStorage)) { return {} }
    const raw = localStorage.getItem(ARCHIVE_IMAGE_VERSIONS_STORAGE_KEY)
    const parsed = raw ? JSON.parse(raw) : {}
    if (!parsed || typeof parsed !== 'object') {
      return {}
    }
    const versions: Record<string, number> = {}
    Object.entries(parsed).forEach(([key, value]) => {
      const version = Number(value)
      if (Number.isSafeInteger(version) && version > 0) {
        versions[key] = version
      }
    })
    return versions
  }
  catch {
    return {}
  }
}

export function readArchiveImageVersion(bah: string, sjh: string): number | undefined {
  return readImageVersions()[imageVersionKey(bah, sjh)]
}

export function writeArchiveImageVersion(bah: string, sjh: string, version: number): void {
  try {
    if (!archiveStorageAvailable(localStorage)) { return }
    localStorage.setItem(ARCHIVE_IMAGE_VERSIONS_STORAGE_KEY, JSON.stringify({
      ...readImageVersions(),
      [imageVersionKey(bah, sjh)]: version,
    }))
  }
  catch {
    // 本地存储不可用时，当前页面仍会使用新图片版本。
  }
}
