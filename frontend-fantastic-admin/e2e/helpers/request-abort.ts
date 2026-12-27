import type { Request } from '@playwright/test'
import { expect } from '@playwright/test'

// 只接受当前引擎的主动取消信号，断网、连接失败和没有发出请求都不能代替取消。
const cancellations = {
  chromium: 'net::ERR_ABORTED',
  firefox: 'NS_BINDING_ABORTED',
  webkit: 'cancelled',
}

export function expectRequestAborted(request: Request, engine: keyof typeof cancellations) {
  expect(request.failure()?.errorText).toBe(cancellations[engine])
}
