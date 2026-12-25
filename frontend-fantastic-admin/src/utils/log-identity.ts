import type { LogRecord } from '@/api/types'

// 分区之间可能复用 ID。旧行没有请求号时也不能接受另一次请求的详情。
export function sameLogIdentity(row: LogRecord, detail: LogRecord) {
  return row.id != null && String(detail.id) === String(row.id)
    && (detail.requestId ?? '') === (row.requestId ?? '')
    && detail.accessTime === row.accessTime
}
