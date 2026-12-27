import type { OperationReport } from '@/api/modules/logs'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import UserOperationAudit from '../UserOperationAudit.vue'

const watchApi = vi.hoisted(() => vi.fn())
const api = vi.hoisted(() => vi.fn())
const session = vi.hoisted(() => ({ token: 'one', isSessionVerified: true, permissions: ['log:read'], profile: { roleCode: 'AUDITOR' } }))
vi.mock('@/api/modules/logs', () => ({ getUserOperations: api, getOperationWatch: watchApi }))
vi.mock('vue-router', () => ({ useRoute: () => ({ path: '/logs' }) }))
vi.mock('@/store/modules/user', async () => {
  const { reactive } = await import('vue')
  const store = reactive(session)
  return { useUserStore: () => store }
})

const fixture: OperationReport = {
  startTime: '2026-12-01 00:00:00',
  endTime: '2026-12-01 23:59:59',
  total: 1,
  analysis: {
    hours: Array.from({ length: 24 }, (_, h) => ({ value: String(h).padStart(2, '0'), count: h === 12 ? 1 : 0 })),
    days: [{ amount: 1, date: '2026-12-01', exports: 0, downloads: 0 }],
    changes: 0,
    downloads: 0,
    exports: 0,
  },
  alerts: { items: [], hasMore: false, rules: { queries: 30, downloads: 5, denied: 3 } },
  failed: 0,
  denied: 1,
  labels: { PATIENT_EDIT: '修改患者资料' },
  actions: [{ value: 'PATIENT_EDIT', count: 1 }],
  accounts: [{ value: 'audit-fixture', count: 1 }],
  rows: [{
    id: '9007199254740993',
    requestId: '0000000000abc123',
    action: 'PATIENT_EDIT',
    time: '2026-12-01T12:30:00.123456',
    username: 'audit-fixture',
    outcome: 'DENIED',
    status: '403',
    inferred: true,
    changes: [],
  }],
  hasMore: false,
}

function create() {
  return mount(UserOperationAudit, {
    global: {
      stubs: {
        'FaIcon': true,
        'MrrFilterDateRange': { name: 'RangeStub', emits: ['update:modelValue'], template: '<span />' },
        'MrrDialog': { props: ['modelValue'], template: '<section v-if="modelValue"><slot /></section>' },
        'el-button': { props: ['disabled'], template: '<button :disabled="disabled"><slot /></button>' },
        'el-input': { props: ['modelValue'], emits: ['update:modelValue'], template: '<input :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" />' },
        'el-select': true,
        'el-option': true,
        'AppLoading': true,
        'AppError': { props: ['message'], emits: ['retry'], template: '<p role="alert">{{ message }}<button @click="$emit(&quot;retry&quot;)">重试</button></p>' },
        'AppEmpty': { props: ['description'], template: '<p>{{ description }}</p>' },
        'MrrStatusTag': { props: ['label'], template: '<span>{{ label }}</span>' },
      },
    },
  })
}
let wrapper: ReturnType<typeof create>
async function show() {
  wrapper = create()
  await wrapper.get('button').trigger('click')
  await flushPromises()
}
describe('用户操作审计', () => {
  beforeEach(() => {
    watchApi.mockReset().mockResolvedValue({ data: { count: 0, hasMore: false, startTime: fixture.startTime, endTime: fixture.endTime } })
    api.mockReset().mockResolvedValue({ data: fixture })
    session.isSessionVerified = true
    session.token = 'one'
    session.permissions = ['log:read']
  })
  afterEach(() => { wrapper?.unmount(); vi.useRealTimers() })

  it('无日志权限没有入口，也不会发起查询', () => {
    session.permissions = []
    wrapper = create()
    expect(wrapper.find('button').exists()).toBe(false)
    expect(api).not.toHaveBeenCalled()
    expect(watchApi).not.toHaveBeenCalled()
  })

  it('使用精确账号和原时间段，点击请求号关闭审计并定位', async () => {
    await show()
    expect(wrapper.get('li').text()).toContain('访问被拒')
    expect(wrapper.get('li').text()).toContain('按历史接口识别')
    await wrapper.get('.account-name').trigger('click')
    await flushPromises()
    expect(api).toHaveBeenLastCalledWith(expect.objectContaining({
      username: 'audit-fixture',
      startTime: fixture.startTime,
      endTime: fixture.endTime,
    }), 'one', expect.any(AbortSignal))
    await wrapper.get('.request-link').trigger('click')
    expect(wrapper.emitted('locate')).toEqual([['0000000000abc123']])
    expect(wrapper.text()).not.toContain('audit-fixture')
  })

  it('草稿不混入翻页条件，撤权后原账号与原统计全部撤下', async () => {
    const { useUserStore } = await import('@/store/modules/user')
    await show()
    await wrapper.get('input').setValue('other')
    expect(wrapper.text()).toContain('上次查询结果')
    expect(wrapper.get('.account-name').attributes('disabled')).toBeDefined()
    expect(api).toHaveBeenCalledTimes(1)
    useUserStore().permissions.splice(0)
    await flushPromises()
    expect(wrapper.find('section').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('audit-fixture')
  })

  it('切换账号取消旧查询并忽略迟到回包', async () => {
    const { useUserStore } = await import('@/store/modules/user')
    let release!: (value: { data: OperationReport }) => void
    api.mockImplementationOnce(() => new Promise((resolve) => { release = resolve }))
    await show()
    const signal = api.mock.calls[0][2] as AbortSignal
    useUserStore().token = 'next'
    expect(signal.aborted).toBe(true)
    release({ data: fixture })
    await flushPromises()
    expect(wrapper.text()).not.toContain('audit-fixture')
  })

  it('拒绝响应清空已加载的账号和操作结果', async () => {
    await show()
    api.mockRejectedValueOnce({ response: { status: 403 } })
    await wrapper.get('.account-name').trigger('click')
    await flushPromises()
    expect(wrapper.get('[role=alert]').text()).toContain('无权')
    expect(wrapper.get('input').element.value).toBe('')
    expect(wrapper.text()).not.toContain('audit-fixture')
  })

  it('无效响应不能展示成零记录', async () => {
    api.mockResolvedValueOnce({ data: { ...fixture, rows: null } })
    await show()
    expect(wrapper.get('[role=alert]').text()).toContain('读取失败')
    expect(wrapper.text()).not.toContain('没有匹配')
  })

  it('选择超过七天时提示并保留上次结果，包含最后一秒的七天可查', async () => {
    await show()
    const dateField = wrapper.getComponent({ name: 'RangeStub' })
    dateField.vm.$emit('update:modelValue', ['2026-12-01 00:00:00', '2026-12-08 00:00:00'])
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(api).toHaveBeenCalledTimes(1)
    expect(wrapper.get('[role=alert]').text()).toContain('7 天')
    expect(wrapper.text()).toContain('上次查询结果')
    dateField.vm.$emit('update:modelValue', ['2026-12-01 00:00:00', '2026-12-07 23:59:59'])
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(api).toHaveBeenCalledTimes(2)
    expect(wrapper.find('[role=alert]').exists()).toBe(false)
  })

  it('翻页失败时重试同一个游标，避免把首页显示为第二页', async () => {
    api.mockResolvedValueOnce({ data: { ...fixture, hasMore: true } })
    await show()
    api.mockRejectedValueOnce(new Error('network'))
    await wrapper.get('.audit-paging button:last-child').trigger('click')
    await flushPromises()
    await wrapper.get('[role=alert] button').trigger('click')
    await flushPromises()
    expect(api).toHaveBeenLastCalledWith(expect.objectContaining({
      beforeId: fixture.rows[0].id,
      beforeTime: fixture.rows[0].time,
    }), 'one', expect.any(AbortSignal))
    expect(wrapper.text()).toContain('第 2 页')
  })

  it('监测只在有权限时运行，切换账号后丢弃上一账号迟到的预警', async () => {
    const { useUserStore } = await import('@/store/modules/user')
    let release!: (v: unknown) => void
    watchApi.mockImplementationOnce(() => new Promise((resolve) => { release = resolve }))
    await show()
    const signal = watchApi.mock.calls[0][1] as AbortSignal
    useUserStore().token = 'new'
    expect(signal.aborted).toBe(true)
    release({ data: { count: 7, startTime: fixture.startTime, endTime: fixture.endTime, hasMore: false } })
    await flushPromises()
    expect(wrapper.text()).not.toContain('7 组')
    expect(watchApi).toHaveBeenLastCalledWith('new', expect.any(AbortSignal))
  })

  it('每分钟检测，失败明确告知，恢复后可按预警时间窗口查看', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] })
    watchApi.mockRejectedValueOnce(new Error('offline')).mockResolvedValue({
      data: { count: 4, hasMore: false, startTime: fixture.startTime, endTime: fixture.endTime },
    })
    wrapper = create()
    await flushPromises()
    expect(wrapper.text()).toContain('预警检测暂不可用')
    await vi.advanceTimersByTimeAsync(60000)
    expect(watchApi).toHaveBeenCalledTimes(2)
    await wrapper.get('.watch-trigger').trigger('click')
    await flushPromises()
    expect(api).toHaveBeenCalledWith(expect.objectContaining({ startTime: fixture.startTime, endTime: fixture.endTime }), 'one', expect.any(AbortSignal))
    expect(wrapper.text()).toContain('5 分钟滚动窗口')
  })

  it('小时汇总与总量不符时拒绝展示不完整的趋势', async () => {
    api.mockResolvedValueOnce({ data: { ...fixture, total: 10 } })
    await show()
    expect(wrapper.get('[role=alert]').text()).toContain('读取失败')
  })
})
