import type { RouteRecordRaw } from 'vue-router'
import type { Menu, Route } from '#/global'
import { cloneDeep } from 'es-toolkit'
import { resolveRoutePath } from '@/utils'
import { normalizeExternalLinkUrl } from '@/utils/external-links'
import { projectWorkspaceMenus } from '../menu-workspaces'

export const useMenuStore = defineStore(
  // 唯一ID
  'menu',
  () => {
    const settingsStore = useSettingsStore()
    const routeStore = useRouteStore()
    const auth = useAuth()

    const actived = ref(0)

    // 将原始路由转换成导航菜单
    function convertRouteToMenu(routes: Route.recordMainRaw[]): Menu.recordMainRaw[] {
      const returnMenus: Menu.recordMainRaw[] = []
      routes.forEach((item) => {
        if (item.children.length > 0) {
          if (settingsStore.settings.menu.mode === 'single') {
            returnMenus.length === 0 && returnMenus.push({
              meta: {},
              children: [],
            })
            returnMenus[0].children.push({
              meta: {
                title: item?.meta?.title,
                icon: item?.meta?.icon,
                auth: item?.meta?.auth,
              },
              children: convertRouteToMenuRecursive(item.children),
            })
          }
          else {
            const menuItem: Menu.recordMainRaw = {
              meta: {
                title: item?.meta?.title,
                icon: item?.meta?.icon,
                auth: item?.meta?.auth,
              },
              children: [],
            }
            menuItem.children = convertRouteToMenuRecursive(item.children)
            returnMenus.push(menuItem)
          }
        }
      })
      return returnMenus
    }
    function convertRouteToMenuRecursive(routes: RouteRecordRaw[], basePath = ''): Menu.recordRaw[] {
      const returnMenus: Menu.recordRaw[] = []
      routes.forEach((item) => {
        const menuItem: Menu.recordRaw = {
          path: resolveRoutePath(basePath, item.path),
          meta: {
            title: item?.meta?.title,
            icon: item?.meta?.icon,
            defaultOpened: item?.meta?.defaultOpened,
            auth: item?.meta?.auth,
            menu: item?.meta?.menu,
            link: item?.meta?.link,
          },
        }
        if (item.children) {
          menuItem.children = convertRouteToMenuRecursive(item.children, menuItem.path)
        }
        returnMenus.push(menuItem)
      })
      return returnMenus
    }

    function createExternalLinkMenus(): Menu.recordRaw[] {
      return settingsStore.settings.menu.externalLinks.flatMap((link) => {
        const title = link.title.trim()
        const url = normalizeExternalLinkUrl(link.url)
        if (!title || !url) {
          return []
        }
        return [{
          path: `/__external/${encodeURIComponent(link.id)}`,
          meta: {
            title,
            icon: link.icon || 'i-lucide:external-link',
            link: url,
          },
        }]
      })
    }

    function appendExternalLinksGroup(menus: Menu.recordMainRaw[]): Menu.recordMainRaw[] {
      if (settingsStore.settings.menu.mode !== 'single') {
        return menus
      }

      const externalLinks = createExternalLinkMenus()
      if (externalLinks.length === 0) {
        return menus
      }

      if (menus.length === 0) {
        menus.push({ meta: {}, children: [] })
      }
      menus[0].children.push({
        path: '/__external',
        meta: {
          title: '其他',
          icon: 'i-lucide:link-2',
        },
        children: externalLinks,
      })
      return menus
    }

    // 完整导航数据
    const projection = computed(() => {
      let returnMenus = convertRouteToMenu(routeStore.routesRaw)
      returnMenus = appendExternalLinksGroup(returnMenus)
      returnMenus = filterAsyncMenus(returnMenus)
      return projectWorkspaceMenus(returnMenus, auth.auth)
    })
    const allMenus = computed(() => projection.value.menus)
    const workspaceEntry = computed(() => projection.value.workspaceEntry)
    const workspaceAliases = computed(() => projection.value.workspaceAliases)
    const workspacePaths = computed(() => projection.value.workspacePaths)
    function hasWorkspaceSwitch(path: string) {
      const entry = workspaceEntry.value[path]
      return !!entry && (workspacePaths.value[entry]?.length ?? 0) > 1
    }

    // 次导航数据
    const sidebarMenus = computed<Menu.recordMainRaw['children']>(() => {
      return allMenus.value.length > 0
        ? allMenus.value.length > 1
          ? allMenus.value[actived.value].children
          : allMenus.value[0].children
        : []
    })
    // 次导航第一层最深路径
    const sidebarMenusFirstDeepestPath = computed(() => {
      const first = sidebarMenus.value.find(item => item.meta?.menu !== false)
      return first ? getDeepestPath(first) : settingsStore.settings.home.fullPath
    })
    function getDeepestPath(menu: Menu.recordRaw, rootPath = '') {
      let retnPath = ''
      if (menu.children?.some(item => item.meta?.menu !== false)) {
        const item = menu.children.find(item => item.meta?.menu !== false)
        if (item) {
          retnPath = getDeepestPath(item, resolveRoutePath(rootPath, menu.path))
        }
        else {
          retnPath = getDeepestPath(menu.children[0], resolveRoutePath(rootPath, menu.path))
        }
      }
      else {
        retnPath = resolveRoutePath(rootPath, menu.path)
      }
      return retnPath
    }
    // 次导航是否有且只有一个可访问的菜单
    const sidebarMenusHasOnlyMenu = computed(() => {
      return isSidebarMenusHasOnlyMenu(sidebarMenus.value)
    })
    function isSidebarMenusHasOnlyMenu(menus: Menu.recordRaw[]) {
      let count = 0
      let isOnly = true
      menus.forEach((menu) => {
        if (menu.meta?.menu !== false) {
          count++
        }
        if (menu.children) {
          isOnly = isSidebarMenusHasOnlyMenu(menu.children)
        }
      })
      return count <= 1 && isOnly
    }
    // 默认展开的导航路径
    const defaultOpenedPaths = computed(() => {
      const defaultOpenedPaths: string[] = []
      allMenus.value.forEach((item) => {
        defaultOpenedPaths.push(...getDefaultOpenedPaths(item.children))
      })
      return defaultOpenedPaths
    })
    function getDefaultOpenedPaths(menus: Menu.recordRaw[], rootPath = '') {
      const defaultOpenedPaths: string[] = []
      menus.forEach((item) => {
        if (item.meta?.defaultOpened && item.children) {
          defaultOpenedPaths.push(resolveRoutePath(rootPath, item.path))
          const childrenDefaultOpenedPaths = getDefaultOpenedPaths(item.children, resolveRoutePath(rootPath, item.path))
          if (childrenDefaultOpenedPaths.length > 0) {
            defaultOpenedPaths.push(...childrenDefaultOpenedPaths)
          }
        }
      })
      return defaultOpenedPaths
    }

    // 根据权限过滤导航
    function filterAsyncMenus<T extends Menu.recordMainRaw[] | Menu.recordRaw[]>(menus: T): T {
      const res: Menu.recordRaw[] = []
      menus.forEach((menu) => {
        if (auth.auth(menu.meta?.auth ?? '')) {
          const tmpMenu = cloneDeep(menu)
          if (tmpMenu.children && tmpMenu.children.length > 0) {
            tmpMenu.children = filterAsyncMenus(tmpMenu.children) as Menu.recordRaw[]
            tmpMenu.children.length > 0 && res.push(tmpMenu)
          }
          else {
            delete tmpMenu.children
            res.push(tmpMenu)
          }
        }
      })
      return res as T
    }
    // 设置主导航
    function isPathInMenus(menus: Menu.recordRaw[], path: string) {
      let flag = false
      flag = menus.some((item) => {
        if (item.children) {
          return isPathInMenus(item.children, path)
        }
        return path.startsWith(`${item.path}/`) || path === item.path
      })
      return flag
    }
    function setActived(indexOrPath: number | string) {
      if (typeof indexOrPath === 'number') {
        // 如果是 number 类型，则认为是主导航的索引
        actived.value = indexOrPath
      }
      else {
        // 如果是 string 类型，则认为是路由，需要查找对应的主导航索引
        const findIndex = allMenus.value.findIndex(item => isPathInMenus(item.children, indexOrPath))
        if (findIndex >= 0) {
          actived.value = findIndex
        }
      }
    }

    return {
      actived,
      allMenus,
      workspaceEntry,
      workspacePaths,
      workspaceAliases,
      hasWorkspaceSwitch,
      sidebarMenus,
      sidebarMenusFirstDeepestPath,
      sidebarMenusHasOnlyMenu,
      defaultOpenedPaths,
      setActived,
    }
  },
)
