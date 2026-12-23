import type { ArchiveBoxStatus } from '@/api/modules/archive-boxes'

interface StatusOption {
  value: ArchiveBoxStatus
  label: string
  tone: 'success' | 'danger' | 'warning' | 'neutral' | 'info'
}

export const statusOptions: StatusOption[] = [
  { value: 'NORMAL', label: '正常', tone: 'success' },
  { value: 'MISSING', label: '缺失', tone: 'danger' },
  { value: 'MISPLACED', label: '存放在其他箱子', tone: 'warning' },
  { value: 'CONFLICT', label: '箱号冲突', tone: 'info' },
  { value: 'OTHER', label: '其他异常', tone: 'neutral' },
]
