import { getRawRequestErrorMessage, getRequestErrorMessage, getRequestErrorMessageAsync, getRequestErrorPayload, getRequestErrorStatus, resolveResponseMessage } from '../request-error-message'

describe('getRequestErrorMessage', () => {
  it('translates gateway errors to a user-friendly Chinese message', () => {
    expect(getRequestErrorMessage({ response: { status: 502 } })).toBe('服务暂时不可用，请稍后重试')
  })

  it('translates network errors to Chinese', () => {
    expect(getRequestErrorMessage({ message: 'Network Error' })).toBe('网络连接异常，请检查网络后重试')
  })

  it('keeps a Chinese server message', () => {
    expect(getRequestErrorMessage({ response: { data: { message: '病案不存在' } } })).toBe('病案不存在')
  })

  it('keeps the login credential error instead of replacing it with a generic server message', () => {
    expect(getRequestErrorMessage({
      response: {
        status: 400,
        data: { code: 400, message: '用户名或密码错误' },
      },
    })).toBe('用户名或密码错误')
  })
})

describe('getRequestErrorMessageAsync', () => {
  const serverMessage = '统计导出超过单次 100000 条上限，请缩小筛选范围'

  it('reads a JSON error payload received as a Blob', async () => {
    const response = {
      status: 413,
      data: new Blob([JSON.stringify({ code: 413, message: serverMessage })], { type: 'application/json' }),
    }
    expect(await getRequestErrorMessageAsync({ response })).toBe(serverMessage)
  })

  it('falls back to HTTP status if the Blob is not JSON', async () => {
    const response = { status: 413, data: new Blob(['<html>error</html>'], { type: 'text/html' }) }
    expect(await getRequestErrorMessageAsync({ response })).toBe('提交内容过大，请调整后重试')
  })

  it('does not parse malformed JSON or oversized responses', async () => {
    const invalid = { response: { status: 413, data: new Blob(['{'], { type: 'application/json' }) } }
    const oversized = {
      response: { status: 413, data: new Blob([' '.repeat(65 * 1024)], { type: 'application/json' }) },
    }
    expect(await getRequestErrorMessageAsync(invalid)).toBe('提交内容过大，请调整后重试')
    expect(await getRequestErrorMessageAsync(oversized)).toBe('提交内容过大，请调整后重试')
  })

  it('does not change the message of ordinary JSON errors', async () => {
    expect(await getRequestErrorMessageAsync({ response: { status: 409, data: { message: '记录数量发生变化' } } }))
      .toBe('记录数量发生变化')
  })
})

describe('请求错误辅助读取', () => {
  it('原始文案优先取响应体 message，其次 Error.message 或对象 message，最后回退默认提示', () => {
    expect(getRawRequestErrorMessage({ response: { data: { message: '服务端说明' } } })).toBe('服务端说明')
    expect(getRawRequestErrorMessage(new Error('网络异常'), '默认提示')).toBe('网络异常')
    expect(getRawRequestErrorMessage({ message: '对象消息' }, '默认提示')).toBe('对象消息')
    expect(getRawRequestErrorMessage({}, '默认提示')).toBe('默认提示')
  })

  it('仅读取响应状态码，业务载荷里的 status 不当作 HTTP 状态', () => {
    expect(getRequestErrorStatus({ response: { status: 401 } })).toBe(401)
    expect(getRequestErrorStatus({ status: 401 })).toBeUndefined()
    expect(getRequestErrorStatus(new Error('Network Error'))).toBeUndefined()
  })

  it('表单提示文案兼容 message / msg / error 与 data 包裹，未命中时回退默认提示', () => {
    expect(resolveResponseMessage({ message: '用户名或密码错误' }, '默认提示')).toBe('用户名或密码错误')
    expect(resolveResponseMessage({ msg: '注册信息不完整' }, '默认提示')).toBe('注册信息不完整')
    expect(resolveResponseMessage({ error: '账号已存在' }, '默认提示')).toBe('账号已存在')
    expect(resolveResponseMessage({ data: { message: '登录失败' } }, '默认提示')).toBe('登录失败')
    expect(resolveResponseMessage({ message: '' }, '默认提示')).toBe('默认提示')
    expect(resolveResponseMessage(undefined, '默认提示')).toBe('默认提示')
  })

  it('错误响应体载荷只取响应 data，非请求异常返回 undefined', () => {
    expect(getRequestErrorPayload({ response: { status: 400, data: { message: '用户名已存在' } } }))
      .toEqual({ message: '用户名已存在' })
    expect(getRequestErrorPayload(new Error('Network Error'))).toBeUndefined()
  })
})
