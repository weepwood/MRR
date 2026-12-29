import type { PatientSearchRecord } from '@/api/modules/search'

type AdmissionFields = Pick<PatientSearchRecord, 'admissionTime' | 'admissiontime' | 'ruyuan'>

// 兼容普通查档、身份证目录和外部调阅。只使用同一条记录返回的字段。
export function admissionTimeText(record?: AdmissionFields) {
  const time = record?.admissionTime?.trim() || record?.admissiontime?.trim()
  const date = record?.ruyuan?.trim()
  if (date && time && /^\d{1,2}:\d{2}/.test(time) && /^\d{4}[-/]\d{1,2}[-/]\d{1,2}$/.test(date)) {
    return `${date} ${time}`
  }
  return time || date || ''
}

// 不交给 Date 转换，避免工作站时区改变入院日期，或为仅有日期的记录补上午夜。
export function splitAdmissionTime(value: string) {
  const parts = /^(\d{4}[-/]\d{1,2}[-/]\d{1,2})(?:[T\s]+(\d{1,2}:\d{2}.*))?$/.exec(value)
  if (!parts) { return { date: value, detail: '' } }
  const date = parts[1]!.replaceAll('/', '-')
  return { date, detail: parts[2] ? `${date} ${parts[2]}` : '' }
}
