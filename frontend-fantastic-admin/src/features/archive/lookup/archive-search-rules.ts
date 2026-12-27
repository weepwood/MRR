import { describeIdCardInput, ID_CARD_PATTERN } from '@/utils/identifier-input'

export const ARCHIVE_SEARCH_RULES = '病案号或上架号填写其一即可；病案号大于等于 10000000 时须同时填写上架号。填写身份证号时优先按身份证查询，并列出该患者的全部病案。'

export function getArchiveIdCardError(normalized: string) {
  return ID_CARD_PATTERN.test(normalized) ? '' : describeIdCardInput(normalized).message || '请输入正确的 15 位或 18 位身份证号'
}
