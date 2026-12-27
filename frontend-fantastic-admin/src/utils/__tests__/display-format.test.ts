import { describe, expect, it } from 'vitest'
import { formatDateTime, formatDurationSeconds, formatFileSize, formatNumber, formatObservedCount, isRedactedLogText } from '../display-format'

describe('日志正文占位符识别', () => {
  it('识别后端历史占位符，避免被当成渲染失败', () => {
    expect(isRedactedLogText('[MESSAGE OMITTED]')).toBe(true)
    expect(isRedactedLogText('  [LEGACY MESSAGE OMITTED]  ')).toBe(true)
    expect(isRedactedLogText('[ERROR MESSAGE OMITTED]')).toBe(true)
  })

  it('真实正文、空值与缺失值都不算占位符', () => {
    expect(isRedactedLogText('Tomcat initialized with port 18045 (http)')).toBe(false)
    expect(isRedactedLogText('查询病案失败 bah=[REDACTED]')).toBe(false)
    expect(isRedactedLogText('')).toBe(false)
    expect(isRedactedLogText(null)).toBe(false)
    expect(isRedactedLogText(undefined)).toBe(false)
    expect(isRedactedLogText(123)).toBe(false)
  })
})

describe('跨页面指标展示', () => {
  it('登记计数只展示已返回的非负安全整数，缺测不能补零', () => {
    expect(formatObservedCount(0)).toBe('0')
    expect(formatObservedCount(1234567)).toBe('1,234,567')
    for (const value of [NaN, Infinity, null, undefined, '0', -1, 1.2, Number.MAX_SAFE_INTEGER + 1]) {
      expect(formatObservedCount(value)).toBe('未知')
    }
  })
  it('区分零值、缺测及无效日期', () => {
    expect(formatDateTime('invalid-value')).toBe('—')
    expect(formatFileSize(0)).toBe('0 B')
    expect(formatDurationSeconds(0)).toBe('0 秒')
    for (const value of [null, undefined, -1, Number.NaN, Infinity]) {
      expect(formatFileSize(value)).toBe('—')
      expect(formatDurationSeconds(value)).toBe('暂无数据')
    }
  })
  it('容量按 1024 进位并保持有效精度', () => {
    expect(formatFileSize(1023)).toBe('1023 B')
    expect(formatFileSize(1024)).toBe('1.00 KB')
    expect(formatFileSize(1024 ** 5)).toBe('1.00 PB')
    expect(formatFileSize(12 * 1024 ** 3)).toBe('12.0 GB')
  })
  it('保留不足一分钟的时长，长时段至多显示两个单位', () => {
    expect(formatDurationSeconds(59.9)).toBe('59 秒')
    expect(formatDurationSeconds(60)).toBe('1 分钟')
    expect(formatDurationSeconds(90061)).toBe('1 天 1 小时')
    expect(formatDurationSeconds(86460)).toBe('1 天 1 分钟')
  })
  it('数字按千分位展示，缺失按 0 处理并限制小数位', () => {
    expect(formatNumber(0)).toBe('0')
    expect(formatNumber(1234567)).toBe('1,234,567')
    expect(formatNumber(1234.56)).toBe('1,235')
    expect(formatNumber(12.345, 2)).toBe('12.35')
    expect(formatNumber(null)).toBe('0')
    expect(formatNumber(undefined)).toBe('0')
  })
})
