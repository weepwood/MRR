import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import AuditImagesPage from '../audit-images/index.vue'
import LogsPage from '../logs/index.vue'

const api = vi.hoisted(() => ({ searchSystemLogs: vi.fn(), getOperationWatch: vi.fn(), searchImageAuditLogs: vi.fn(), getImageAuditAnalytics: vi.fn(), getLogById: vi.fn(), exportImageAuditLogs: vi.fn() }))
vi.mock('@/api/modules/logs', () => api)
// MrrUserSearchSelect 依赖用户检索接口；真实模块会经由 api/index → user store →
// route store → router/routes.ts；本用例仅测试日志页面，mock 隔离用户检索与路由初始化。
vi.mock('@/api/modules/user', () => ({ default: { getUsers: vi.fn().mockResolvedValue({ data: { list: [], total: 0 } }) } }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => ({ token: 'demo-token', isSessionVerified: true, profile: { roleCode: 'OPERATOR' }, permissions: ['log:read'] }) }))
// 访问日志页的运行错误跳转需要 useRouter；path 与真实路由一致，
// 避免页面的「仅在本页时跟随 query」守卫把用例挡掉。
vi.mock('vue-router', () => ({ useRoute: () => ({ path: '/logs', query: {} }), useRouter: () => ({ push: vi.fn() }) }))
const stubs = {
  'AppError': { props: ['message'], template: '<p class="list-error">{{ message }}</p>' },
  'AppLoading': true,
  'AppEmpty': true,
  'AuditAnalytics': true,
  'MrrTableActions': true,
  'MrrFilterActionButton': true,
  'el-button': { template: '<button><slot /></button>' },
  'el-card': { template: '<section><slot name="header" /><slot /></section>' },
  'el-form': { template: '<form><slot /></form>' },
  'el-form-item': { template: '<div><slot /></div>' },
  'el-input': { props: ['modelValue'], emits: ['update:modelValue'], template: `<input :value="modelValue" @input="$emit('update:modelValue', $event.target.value)">` },
  'el-date-picker': true,
  'el-select': true,
  'el-option': true,
  'el-table': { props: ['data'], template: '<div class="rows">{{ (data || []).map(row => row.id).join(",") }}</div>' },
  'el-table-column': true,
  'el-pagination': true,
  'el-dialog': true,
  'el-icon': true,
  'el-tag': true,
  'el-alert': true,
  'el-descriptions': true,
  'el-descriptions-item': true,
}
const wrappers: ReturnType<typeof mount>[] = []
beforeEach(() => {
  vi.resetAllMocks()
  api.getOperationWatch.mockResolvedValue({ data: { count: 0, startTime: '2026-12-01 10:00:00', endTime: '2026-12-01 10:09:59', hasMore: false } })
  api.searchSystemLogs.mockResolvedValue({ data: { list: [{ id: 2 }], total: 1 } })
  api.searchImageAuditLogs.mockResolvedValue({ data: { list: [{ id: 2 }], total: 1 } })
  api.getImageAuditAnalytics.mockResolvedValue({ data: { totalAccesses: 2 } })
})
afterEach(() => wrappers.splice(0).forEach(wrapper => wrapper.unmount()))

for (const { name, component, request } of [
  { name: '系统日志', component: LogsPage, request: api.searchSystemLogs },
  { name: '影像审计', component: AuditImagesPage, request: api.searchImageAuditLogs },
]) {
  describe(name, () => {
    it('旧请求晚失败不会覆盖刷新成功后的列表或错误提示', async () => {
      let rejectOld!: (error: unknown) => void
      request.mockReturnValueOnce(new Promise((_, reject) => { rejectOld = reject }))
      const wrapper = mount(component, { global: { stubs } })
      wrappers.push(wrapper)
      if (component === LogsPage) {
        const keyword = wrapper.get('#logs-keyword')
        await keyword.setValue('request-id:0000000000000002')
        await keyword.trigger('keydown.enter')
        expect(request.mock.calls[1]?.[0]).toMatchObject({ keyword: 'request-id:0000000000000002' })
      }
      else {
        await wrapper.findAll('button').find(button => button.text() === '刷新')!.trigger('click')
      }
      await flushPromises()
      expect(request).toHaveBeenCalledTimes(2)
      rejectOld(new Error('synthetic obsolete error'))
      await flushPromises()
      expect(wrapper.find('.list-error').exists()).toBe(false)
      expect(wrapper.find('.rows').text()).toBe('2')
    })

    it.each([403, 500])('当前%s异步错误仍显示在页面，不变成伪空结果', async (status) => {
      request.mockRejectedValueOnce(Object.assign(new Error('synthetic current error'), { response: { status } }))
      const wrapper = mount(component, { global: { stubs } })
      wrappers.push(wrapper)
      await flushPromises()
      expect(wrapper.find('.list-error').text()).toContain('synthetic current error')
    })
  })
}
