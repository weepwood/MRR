import { expect, it } from 'vitest'
import { asyncRoutes } from '@/router/routes'
import { projectWorkspaceMenus, workspaces } from './menu-workspaces'

it('工作区成员对应唯一同组路由，保留路由本身的授权要求', () => {
  const permissions: Record<string, string> = {
    '/records': 'record:read',
    '/statistics': 'statistics:read',
    '/statistics-archives': 'statistics:read',
    '/archive-workbench': 'system:read',
    '/data-relations': 'system:read',
    '/monitoring': 'system:read',
    '/response-analysis': 'system:read',
    '/oss-browser': 'record:manage',
    '/nginx-browser': 'record:read',
  }
  const paths: string[] = []
  for (const workspace of Object.values(workspaces)) {
    const groups = new Set()
    for (const view of workspace.views) {
      const matches = asyncRoutes.flatMap(group => group.children.filter(route => route.path === view.value)
        .map(route => ({ group, route })))
      expect(matches, view.value).toHaveLength(1)
      expect(matches[0].route.meta?.auth).toEqual([permissions[view.value]])
      groups.add(matches[0].group)
      paths.push(view.value)
    }
    expect(groups.size).toBe(1)
  }
  expect(paths.sort()).toEqual(Object.keys(permissions).sort())
})

it.each([
  { read: false, paths: ['/data-relations'] },
  { read: true, paths: ['/archive-workbench', '/data-relations'] },
])('病案核对导航附加权限与旧链接分开，record:read=$read', ({ read, paths }) => {
  const items = [{ path: '/data-relations' }, { path: '/archive-workbench' }]
  const result = projectWorkspaceMenus([{ children: items }], permission => read && permission === 'record:read')
  expect(result.workspacePaths).toEqual({ [paths[0]]: paths })
  expect(result.menus[0].children.filter(item => item.meta?.menu !== false).map(item => item.path)).toEqual([paths[0]])
  expect(result.workspaceAliases).toEqual({ '/data-relations': ['关系总览', '数据关系工作台'] })
})

it('别名只来自当前已过滤的成员，撤权后重新投影不能保留旧别名', () => {
  const project = (paths: string[]) => projectWorkspaceMenus([{ children: paths.map(path => ({ path })) }], () => true)
  const full = project(['/statistics-archives', '/records', '/statistics'])
  expect(full.workspacePaths['/statistics']).toEqual(['/statistics', '/records', '/statistics-archives'])
  expect(full.workspaceAliases).toEqual({ '/records': ['记录管理'], '/statistics-archives': ['病案明细'] })
  const limited = project(['/records'])
  expect(limited.workspaceAliases).toEqual({ '/records': ['记录管理'] })
  expect(limited.workspaceEntry).toEqual({ '/records': '/records' })
  expect(project([]).workspaceAliases).toEqual({})
})
