import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import Page from '../index.vue'

const state = reactive({ token: 'same', sessionEpoch: 0, read: true })
const route = reactive({ name: 'scanImg', fullPath: '/idcard/000000000000000', params: { idCard: '000000000000000' }, query: {}, hash: '' })
const replace = vi.fn()
vi.mock('@/store/modules/user', () => ({ useUserStore: () => state }))
vi.mock('@/utils/session', () => ({ hasPermission: (key: string) => key === 'search:read' || state.read }))
vi.mock('vue-router', () => ({ useRoute: () => route, useRouter: () => ({ replace }) }))
vi.mock('../../scan-img/index.vue', () => ({ __esModule: true, default: { template: '<button @click="$emit(\'denied\')">拒绝</button>' } }))

function mountPage() {
  return mount(Page, { global: { stubs: { ElInput: true, ElButton: true, MrrFilterActionButton: true } } })
}

beforeEach(() => {
  state.read = true
  route.name = 'scanImg'
  route.fullPath = '/idcard/000000000000000'
  replace.mockReset().mockImplementation(() => {
    route.name = 'idcardSearch'
    route.fullPath = '/idcard'
  })
})

it('缺少读图权限时仅清理深链，恢复权限也不能重放旧号码', async () => {
  state.read = false
  const page = mountPage()
  await flushPromises()
  expect(replace).toHaveBeenCalledOnce()
  state.read = true
  await flushPromises()
  expect(page.find('.query-results').exists()).toBe(false)
  page.unmount()
})

it('同令牌会话变化后丢弃清理地址期间等待的旧查询', async () => {
  let release!: () => void
  replace.mockImplementationOnce(() => new Promise<void>((resolve) => { release = resolve }))
  const page = mountPage()
  state.sessionEpoch++
  route.name = 'idcardSearch'
  route.fullPath = '/idcard'
  release()
  await flushPromises()
  expect(page.find('.query-results').exists()).toBe(false)
  page.unmount()
})

it('子页面拒绝后回到空查询表单', async () => {
  const page = mountPage()
  await flushPromises()
  await page.get('button').trigger('click')
  expect(page.find('.query-results').exists()).toBe(false)
  expect(page.text()).toContain('访问权限已失效')
  page.unmount()
})

it('清理旧地址失败时禁止从含号码的页面继续提交', async () => {
  replace.mockRejectedValueOnce(new Error('navigation failed'))
  const page = mountPage()
  await flushPromises()
  const vm = page.vm as any
  vm.idCard = '0'.repeat(15)
  vm.handleSearch()
  await flushPromises()
  expect(page.find('.query-results').exists()).toBe(false)
  expect(page.text()).toContain('无法清理')
  page.unmount()
})

it('页面进入浏览器历史缓存前清空结果和输入', async () => {
  const page = mountPage()
  await flushPromises()
  expect(page.find('.query-results').exists()).toBe(true)
  window.dispatchEvent(new Event('pagehide'))
  await flushPromises()
  expect(page.find('.query-results').exists()).toBe(false)
  expect((page.vm as any).idCard).toBe('')
  page.unmount()
})

it('地址替换尚未完成时离开页面，迟到的成功不能恢复查询', async () => {
  let release!: () => void
  replace.mockImplementationOnce(() => new Promise<void>((resolve) => { release = resolve }))
  const page = mountPage()
  window.dispatchEvent(new Event('pagehide'))
  route.name = 'idcardSearch'
  route.fullPath = '/idcard'
  release()
  await flushPromises()
  expect(page.find('.query-results').exists()).toBe(false)
  page.unmount()
})

it('路由返回导航失败时提示重新打开，不能引导在原地址输入号码', async () => {
  replace.mockResolvedValueOnce(new Error('cancelled'))
  const page = mountPage()
  await flushPromises()
  expect(page.text()).toContain('无法清理旧查询链接')
  expect(page.find('.query-results').exists()).toBe(false)
  page.unmount()
})
