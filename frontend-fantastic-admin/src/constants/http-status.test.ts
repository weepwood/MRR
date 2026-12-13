import { describe, expect, it } from 'vitest'
import { httpStatusTone } from './http-status'

describe('hTTP 传输结果颜色', () => {
  it('2xx/3xx、4xx、5xx 与无有效响应保持独立分类', () => {
    for (const code of [200, '204', 299, 301, '304', 399]) { expect(httpStatusTone(code)).toBe('success') }
    for (const code of [400, 401, '403', 404, 499]) { expect(httpStatusTone(code)).toBe('warning') }
    for (const code of [500, '503', 599]) { expect(httpStatusTone(code)).toBe('danger') }
    for (const code of [undefined, null, '', '-', 0, 99, 100, 199, 600, '500x', 200.5, Infinity]) { expect(httpStatusTone(code)).toBe('neutral') }
  })
})
