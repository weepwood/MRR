import { defineFakeRoute } from 'vite-plugin-fake-server/client'
import { demoError } from '../mock-support/response'

const disabled = () => demoError(503, '静态演示不执行真实认证、账号管理或医疗数据写入')
export default defineFakeRoute([
  { url: '/api/v1/search/archive-history', method: 'POST', response: disabled },
  { url: '/api/v1/search/archive-cases', method: 'POST', response: disabled },
  { url: '/api/v1/search/archive-cases', response: disabled },
])
