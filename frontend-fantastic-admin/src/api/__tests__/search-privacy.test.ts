import { expect, it, vi } from 'vitest'
import * as search from '../modules/search'

const requests = vi.hoisted(() => ({ postRequest: vi.fn(), getRequest: vi.fn() }))
vi.mock('../index', () => requests)

it('身份证搜索仅提交请求体，不再导出旧加密 GET 包装', () => {
  search.getBAHByIdCard('SYN-ID')
  search.getArchiveCasesByIdCard('SYN-ID')
  expect(requests.postRequest.mock.calls).toEqual([
    ['/api/v1/search/getBAHByID', { idCard: 'SYN-ID' }, { signal: undefined }],
    ['/api/v1/search/archive-cases', { idCard: 'SYN-ID' }, { signal: undefined }],
  ])
  expect(requests.getRequest).not.toHaveBeenCalled()
  expect(search).not.toHaveProperty('getBAHByEncryptID')
})
