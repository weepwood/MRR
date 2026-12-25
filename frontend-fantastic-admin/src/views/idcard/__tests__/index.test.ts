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
