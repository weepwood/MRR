import { createPinia, setActivePinia } from 'pinia'
import { beforeEach, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import { useMenuStore } from '../menu'

interface Route {
  path: string
  meta?: { auth?: string, title?: string, menu?: boolean, defaultOpened?: boolean }
  children?: Route[]
}
const config = reactive({
  settings: {
    menu: { mode: 'multiple', externalLinks: [] as { id: string, title: string, url: string }[] },
    home: { fullPath: '/home' },
  },
})
const routes = reactive({ routesRaw: [] as { meta: { title: string }, children: Route[] }[] })
const allowed = reactive(new Set<string>())
vi.mock('@/store/modules/route', () => ({ useRouteStore: () => routes }))
vi.mock('@/store/modules/settings', () => ({ useSettingsStore: () => config }))
vi.mock('@/utils/composables/useAuth', () => ({
  default: () => ({ auth: (key: string) => !key || allowed.has(key) }),
}))

beforeEach(() => {
  setActivePinia(createPinia())
  config.settings.menu = { mode: 'multiple', externalLinks: [] }
  routes.routesRaw = []
  allowed.clear()
})

it('removes inaccessible branches without mutating the router and restores access on permission changes', () => {
  routes.routesRaw = [
    { meta: { title: '空' }, children: [] },
    { meta: { title: '核对' }, children: [
      { path: '/review', meta: { defaultOpened: true }, children: [
        { path: 'hidden', meta: { menu: false } },
        { path: 'visible', meta: { defaultOpened: true }, children: [{ path: 'detail' }] },
      ] },
    ] },
    { meta: { title: '管理' }, children: [{ path: '/admin', meta: { auth: 'manage' } }] },
  ]
  const menu = useMenuStore()
  expect(menu.allMenus.map(m => m.meta?.title)).toEqual(['核对'])
  expect(menu.defaultOpenedPaths).toEqual(['/review', '/review/visible'])
  expect(menu.sidebarMenusFirstDeepestPath).toBe('/review/visible/detail')
  expect(menu.sidebarMenusHasOnlyMenu).toBe(true)
  allowed.add('manage')
  expect(menu.allMenus).toHaveLength(2)
  menu.setActived('/admin/tools')
  expect(menu.actived).toBe(1)
  expect(menu.sidebarMenusFirstDeepestPath).toBe('/admin')
  menu.setActived('/review/visible/detail')
  expect(menu.actived).toBe(0)
  menu.setActived('/administrator')
  expect(menu.actived).toBe(0)
  menu.setActived(1)
  expect(menu.actived).toBe(1)
  menu.setActived(0)
  allowed.delete('manage')
  expect(menu.allMenus).toHaveLength(1)
  expect(routes.routesRaw[2].children[0].path).toBe('/admin')
})

it('groups only permitted workspace routes while preserving deep links for allowed siblings', () => {
  routes.routesRaw = [{ meta: { title: '统计' }, children: [
    { path: '/statistics', meta: { title: '概览' } },
    { path: '/records', meta: { title: '列表', auth: 'record:read' } },
  ] }]
  const menu = useMenuStore()
  expect(menu.hasWorkspaceSwitch('/statistics')).toBe(false)
  expect(menu.workspaceEntry['/records']).toBeUndefined()
  allowed.add('record:read')
  expect(menu.hasWorkspaceSwitch('/records')).toBe(true)
  expect(menu.workspacePaths['/statistics']).toEqual(['/statistics', '/records'])
  expect(menu.workspaceAliases['/records']).toContain('记录管理')
  expect(menu.sidebarMenus[1].meta?.menu).toBe(false)
  expect(routes.routesRaw[0].children[1].meta?.menu).toBeUndefined()
  allowed.clear()
  expect(menu.hasWorkspaceSwitch('/records')).toBe(false)
})

it('keeps a home fallback and accepts only safe, titled external links in single mode', () => {
  const menu = useMenuStore()
  expect(menu.sidebarMenus).toEqual([])
  expect(menu.sidebarMenusFirstDeepestPath).toBe('/home')
  config.settings.menu.externalLinks = [
    { id: 'a/b', title: '  说明  ', url: 'docs.example.invalid' },
    { id: 'blank', title: '   ', url: 'https://example.invalid' },
    { id: 'unsafe', title: '本地', url: 'file:///private' },
  ]
  expect(menu.allMenus).toEqual([])
  config.settings.menu.mode = 'single'
  expect(menu.sidebarMenus).toHaveLength(1)
  expect(menu.sidebarMenus[0].children).toHaveLength(1)
  expect(menu.sidebarMenus[0].children?.[0]).toMatchObject({
    path: '/__external/a%2Fb',
    meta: { title: '说明', link: 'https://docs.example.invalid/' },
  })
  routes.routesRaw = [{ meta: { title: '文档' }, children: [{ path: '/guide' }] }]
  expect(menu.allMenus).toHaveLength(1)
  expect(menu.sidebarMenusHasOnlyMenu).toBe(false)
  config.settings.menu.externalLinks = []
  expect(menu.sidebarMenus).toHaveLength(1)
})
