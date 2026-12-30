import { beforeEach, expect, it, vi } from 'vitest'
import useTabbar from '../useTabbar'

const route = { path: '/b' }
const router = { close: vi.fn(), push: vi.fn() }
const warning = vi.hoisted(() => vi.fn())
const store = {
  list: [] as { tabId: string, fullPath: string }[],
  remove: vi.fn(),
  removeOtherSide: vi.fn(),
  removeLeftSide: vi.fn(),
  removeRightSide: vi.fn(),
}
vi.mock('vue-router', () => ({ useRoute: () => route, useRouter: () => router }))
vi.mock('@/store/modules/tabbar', () => ({ useTabbarStore: () => store }))
vi.mock('@/utils/notification', () => ({ notify: { warning } }))

beforeEach(() => {
  vi.clearAllMocks()
  route.path = '/b'
  store.list = ['/a', '/b', '/c'].map(tabId => ({ tabId, fullPath: `${tabId}?page=2` }))
})

it('returns to the nearest sibling with its query and removes an inactive tab without navigating', () => {
  const tabs = useTabbar()
  expect(tabs.getId()).toBe('/b')
  tabs.closeById()
  expect(router.close).toHaveBeenCalledWith('/a?page=2')
  route.path = '/a'
  tabs.closeById()
  expect(router.close).toHaveBeenLastCalledWith('/b?page=2')
  tabs.closeById('/c')
  expect(store.remove).toHaveBeenCalledWith('/c')
  expect(router.close).toHaveBeenCalledTimes(2)
})

it('refuses missing and last tabs and warns only on an explicit close', () => {
  const tabs = useTabbar()
  store.list = store.list.slice(1, 2)
  expect(tabs.checkClose()).toBe(false)
  expect(tabs.checkCloseOtherSide()).toBe(false)
  expect(tabs.checkClose('/gone')).toBe(false)
  expect(warning).not.toHaveBeenCalled()
  tabs.closeById('/gone')
  tabs.closeById()
  expect(warning.mock.calls).toEqual([['关闭的标签页不存在'], ['当前只有一个标签页，不可关闭']])
  expect(store.remove).not.toHaveBeenCalled()
  expect(router.close).not.toHaveBeenCalled()
})

it('keeps selection when closing siblings and jumps before removing the active page', () => {
  const tabs = useTabbar()
  expect(tabs.checkCloseLeftSide('/a')).toBe(false)
  expect(tabs.checkCloseRightSide('/c')).toBe(false)
  expect(tabs.checkCloseLeftSide()).toBe(true)
  expect(tabs.checkCloseRightSide()).toBe(true)
  expect(tabs.checkCloseOtherSide()).toBe(true)
  tabs.closeLeftSide()
  tabs.closeRightSide()
  tabs.closeOtherSide()
  expect(router.push).not.toHaveBeenCalled()
  tabs.closeLeftSide('/c')
  tabs.closeRightSide('/a')
  tabs.closeOtherSide('/c')
  expect(router.push.mock.calls).toEqual([['/c?page=2'], ['/a?page=2'], ['/c?page=2']])
  expect(store.removeLeftSide.mock.calls).toEqual([['/b'], ['/c']])
  expect(store.removeRightSide.mock.calls).toEqual([['/b'], ['/a']])
  expect(store.removeOtherSide.mock.calls).toEqual([['/b'], ['/c']])
  expect(router.push.mock.invocationCallOrder[0]).toBeLessThan(store.removeLeftSide.mock.invocationCallOrder[1])
})
