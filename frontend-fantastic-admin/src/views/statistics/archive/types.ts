import type { BAHImageData, BAHRecord } from '@/api/types'

export interface GalleryImage extends BAHImageData {
  imageUrl?: string
}

export type ViewMode = 'thumb' | 'list'

export interface TypeOption {
  value: number
  label: string
}

export interface TypeStatItem extends TypeOption {
  count: number
}

export interface PatientInfo extends BAHRecord {}

/** Current lookup observation, not a statement of medical identity or authorization. */
export type PatientReadState = 'idle' | 'linked' | 'legacy' | 'external' | 'unlinked' | 'review' | 'unavailable' | 'restricted'

/** 只描述当前任务的状态读取，不能用它判断后台是否已停止。 */
export interface ArchivePollIssue {
  id: string
  retryable: boolean
  checking?: boolean
}
