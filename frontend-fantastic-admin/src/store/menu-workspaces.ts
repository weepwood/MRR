import type { Menu } from '#/global'

// 只在菜单权限过滤之后聚合。顺序表示首选入口，不改变路由授权或页面生命周期。
export const workspaces = {
  scan: {
    title: '病案扫描统计',
    label: '病案扫描视图',
    views: [
      { value: '/statistics', label: '统计概览' },
      { value: '/records', label: '扫描页数据', searchAliases: ['记录管理'] },
      { value: '/statistics-archives', label: '病案数据', searchAliases: ['病案明细'] },
    ],
  },
  relations: {
    title: '病案工作台',
    label: '病案核对与数据关系',
    views: [
      { value: '/archive-workbench', label: '病案核对', menuRequires: 'record:read' },
      { value: '/data-relations', label: '关系总览', searchAliases: ['关系总览', '数据关系工作台'] },
    ],
  },
  monitoring: {
    title: '系统与数据库监控',
    label: '监控工作区',
    views: [
      { value: '/monitoring', label: '系统与数据库' },
      { value: '/response-analysis', label: '接口响应分析', searchAliases: ['接口性能', '慢接口'] },
    ],
  },
  storage: {
    title: '文件浏览',
    label: '存储来源',
    views: [
      { value: '/oss-browser', label: 'OSS' },
      { value: '/nginx-browser', label: 'Nginx' },
    ],
  },
} as const

export function projectWorkspaceMenus(menus: Menu.recordMainRaw[], hasPermission: (permission: string) => boolean) {
  const workspaceEntry: Record<string, string> = {}
  const workspaceAliases: Record<string, readonly string[]> = {}
  const workspacePaths: Record<string, string[]> = {}

  function project(items: Menu.recordRaw[]) {
    for (const item of items) {
      if (item.children) { project(item.children) }
    }
    for (const workspace of Object.values(workspaces)) {
      // 病案核对比关系总览多需 record:read；旧书签可保留，导航和别名不可泄露入口。
      for (const view of workspace.views) {
        if (!('menuRequires' in view) || hasPermission(view.menuRequires)) { continue }
        const item = items.find(item => item.path === view.value)
        if (item) { item.meta = { ...item.meta, menu: false } }
      }
      const members = workspace.views.filter(view => items.some(item => item.path === view.value && item.meta?.menu !== false))
      const paths = members.map(view => view.value)
      const entry = paths[0]
      if (!entry) { continue }
      workspacePaths[entry] = paths
      for (const view of members) {
        workspaceEntry[view.value] = entry
        if ('searchAliases' in view) { workspaceAliases[view.value] = view.searchAliases }
      }
      // 仅修改本次过滤生成的菜单副本，保留隐藏成员供旧深链定位主导航。
      for (const item of items) {
        if (!item.path || workspaceEntry[item.path] !== entry) { continue }
        if (item.path === entry) {
          item.meta = { ...item.meta, title: entry === '/records' ? item.meta?.title ?? '扫描页数据' : workspace.title }
        }
        else {
          item.meta = { ...item.meta, menu: false }
        }
      }
    }
  }
  for (const group of menus) { project(group.children) }
  return { menus, workspaceEntry, workspacePaths, workspaceAliases }
}
