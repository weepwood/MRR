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
  storage: {
    title: '文件浏览',
    label: '存储来源',
    views: [
      { value: '/oss-browser', label: 'OSS' },
      { value: '/nginx-browser', label: 'Nginx' },
    ],
  },
} as const

export function projectWorkspaceMenus(menus: Menu.recordMainRaw[]) {
  const workspaceEntry: Record<string, string> = {}
  const workspacePaths: Record<string, string[]> = {}

  function project(items: Menu.recordRaw[]) {
    for (const item of items) {
      if (item.children) { project(item.children) }
    }
    for (const workspace of Object.values(workspaces)) {
      const paths = workspace.views.map(view => view.value)
        .filter(path => items.some(item => item.path === path && item.meta?.menu !== false))
      const entry = paths[0]
      if (!entry) { continue }
      workspacePaths[entry] = paths
      for (const path of paths) { workspaceEntry[path] = entry }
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
  return { menus, workspaceEntry, workspacePaths }
}
