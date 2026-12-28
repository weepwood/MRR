import type { EffectiveSystemSettings } from '@/utils/system-settings'
import { isAllowedDocumentationUrl } from '@/utils/system-settings'

function splitDeveloperSources(value: string): string[] {
  return value
    .split(/[,;\r\n]+/)
    .map(item => item.trim())
    .filter(Boolean)
}

function isValidDeveloperSourceShape(value: string): boolean {
  const parts = value.split('/')
  if (parts.length > 2 || !/^[0-9a-f:.]+$/i.test(parts[0] || '')) { return false }
  const address = parts[0] || ''
  if (!address.includes('.') && !address.includes(':')) { return false }
  if (parts.length === 1) { return true }

  const prefix = Number(parts[1])
  const maxPrefix = address.includes(':') ? 128 : 32
  return Number.isInteger(prefix) && prefix >= 0 && prefix <= maxPrefix
}

function isValidEmailAddress(value: string): boolean {
  const email = value.trim()
  if (!email || /\s/.test(email)) { return false }

  const atIndex = email.indexOf('@')
  if (atIndex <= 0 || atIndex !== email.lastIndexOf('@')) { return false }

  const domain = email.slice(atIndex + 1)
  if (!domain || domain.startsWith('.') || domain.endsWith('.')) { return false }

  const labels = domain.split('.')
  return labels.length >= 2 && labels.every(label => label.length > 0)
}

export function missingPublicContact(value: EffectiveSystemSettings) {
  return value.systemAdminContactEnabled && value.systemAdminPublicVisible
    && !value.systemAdminPhone.trim() && !value.systemAdminEmail.trim()
}

export function settingsValidationError(value: EffectiveSystemSettings): string | undefined {
  if (!value.systemName.trim() || !value.systemShortName.trim() || !value.systemEnglishName.trim()) {
    return '系统名称、简称和英文名称不能为空'
  }
  if (value.systemAdminEmail.trim() && !isValidEmailAddress(value.systemAdminEmail)) {
    return '系统管理员邮箱格式不正确'
  }
  if (missingPublicContact(value)) {
    return '公开管理员信息时至少填写联系电话或联系邮箱'
  }

  const documentationLinks = [
    ['用户使用手册', value.documentationUserGuideUrl],
    ['开发文档', value.documentationDeveloperUrl],
    ['运维指南', value.documentationOperationsUrl],
  ] as const
  const invalidDocumentationLink = documentationLinks.find(([, url]) => !isAllowedDocumentationUrl(url))
  if (invalidDocumentationLink) {
    return `${invalidDocumentationLink[0]}链接仅允许 HTTP(S) 地址或以 / 开头的站内路径`
  }

  if (!Number.isInteger(value.archiveIpMaxChanges) || value.archiveIpMaxChanges < 0 || value.archiveIpMaxChanges > 20) {
    return '每日 IP 切换次数必须是 0 到 20 之间的整数'
  }

  if ([value.archivePrintSingleMargin, value.archivePrintDoubleMargin].some(margin => !Number.isInteger(margin) || margin < 0 || margin > 50)) {
    return '打印模板页边距必须是 0 到 50 之间的整数'
  }

  const developerSources = splitDeveloperSources(value.developerModeAllowedSources)
  if (value.developerModeEnabled && developerSources.length === 0) {
    return '启用开发者模式前，至少配置一个允许访问的 IP 或网段'
  }
  const invalidSource = developerSources.find(item => !isValidDeveloperSourceShape(item))
  if (invalidSource) {
    return `可信来源格式不正确：${invalidSource}`
  }
}
