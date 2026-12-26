import { expect, it, vi } from 'vitest'
import { selectCases, uiPages, workspacePages } from '../../e2e/helpers/ui-page-catalog'
import router from './index'
import { asyncRoutes } from './routes'

vi.mock('./guards', () => ({ default: vi.fn() }))
vi.mock('./extensions', () => ({ default: vi.fn() }))

it('逐页审查覆盖静态入口、动态菜单、兼容入口与异常页', () => {
  const menu = asyncRoutes.flatMap(group => group.children.map(route => route.path))
  const declaredPaths = [...menu, ...router.getRoutes().map(route => route.path)]
  expect([...new Set(uiPages.map(page => page.path))].sort()).toEqual([...new Set(declaredPaths)].sort())
  expect(workspacePages.map(page => page.path).sort()).toEqual(['/', ...menu].sort())
})

it('审查场景有独立的安全文件名、可读标题和明确的跳转目标', () => {
  expect(new Set(uiPages.map(page => page.key)).size).toBe(uiPages.length)
  for (const page of uiPages) {
    expect(page.key).toMatch(/^[a-z][a-z0-9-]*$/)
    expect(page.heading.trim()).not.toBe('')
    if (page.entry) {
      expect(page.entry).toMatch(/^\/[a-z]/)
    }
    if (page.path.includes(':')) {
      expect(router.resolve(page.entry!).matched.at(-1)?.path).toBe(page.path)
    }
    if (page.destination) {
      expect(uiPages.map(item => item.path)).toContain(page.destination.split(/[?#]/)[0])
    }
  }
})

it('局部复核禁止静默跳过未知项、重复场景或把输入作为任意地址', () => {
  expect(selectCases(uiPages, 'home, users').map(item => item.key)).toEqual(['home', 'users'])
  for (const input of ['', 'home,', 'home,unknown', 'users,users', '../settings', 'https://invalid.example']) {
    expect(() => selectCases(uiPages, input)).toThrow('审查范围')
  }
})
