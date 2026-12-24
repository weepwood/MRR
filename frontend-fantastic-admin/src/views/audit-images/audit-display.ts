export const actionOptions = [
  { label: '查询病案图片列表', value: 'LIST' },
  { label: '变更影像类型请求', value: 'TYPE_CHANGE' },
  { label: '查看病案图片', value: 'VIEW_IMAGE' },
  { label: '查看 OSS 病案图片', value: 'VIEW_OSS_IMAGE' },
  { label: '下载病案压缩包', value: 'DOWNLOAD' },
]

export function actionLabel(value?: string) {
  return actionOptions.find(item => item.value === value)?.label || value || '-'
}

// 脱敏摘要可能与旧目标格式混合，不能按冒号拆成病案号、上架号。
export function protectedTarget(value: string) {
  return /hmac:|\[REDACTED\]/i.test(value)
}

export function targetLabel(value: string) {
  if (!protectedTarget(value)) { return value }
  const digest = value.match(/hmac:v\d+:([a-f0-9]{8,})/i)?.[1]
  return digest ? `脱敏目标 · ${digest.slice(0, 8)}` : '已脱敏'
}
