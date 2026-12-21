import { expect, test } from '@playwright/test'

test('演示环境公开配置由模拟服务提供，现场探测与文档会话保持关闭', async ({ request }) => {
  const base = '/proxy/api/v1'
  const login = await request.get(`${base}/public/config/login-page`)
  expect(await login.json()).toMatchObject({
    code: 200,
    data: { loginEnvironmentLabel: '静态演示环境', systemAdminContactVisible: false },
  })
  const docs = await request.get(`${base}/public/config/documentation`)
  expect((await docs.json()).data).toEqual({
    documentationUserGuideUrl: '',
    documentationDeveloperUrl: '',
    documentationOperationsUrl: '',
  })
  const environment = await request.get(`${base}/public/config/client-environment`)
  expect((await environment.json()).code).toBe(503)
  const session = await request.post(`${base}/documentation/session`)
  expect((await session.json()).code).toBe(503)
})
