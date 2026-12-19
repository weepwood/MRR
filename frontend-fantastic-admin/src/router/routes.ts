import type { RouteRecordRaw } from 'vue-router'
import type { Route } from '#/global'
import { useSettingsStore } from '@/store/modules/settings'

const publicStatusRoute: RouteRecordRaw = {
  path: '/status',
  name: 'publicStatus',
  component: () => import('@/views/status/index.vue'),
  meta: { title: '系统状态' },
}

const archiveStandaloneRoute: RouteRecordRaw = {
  path: '/archive',
  name: 'archive',
  component: () => import('@/views/statistics/archive.vue'),
  meta: { title: '影像档案袋', auth: ['record:read'], cache: false },
}

const externalArchiveRoute: RouteRecordRaw = {
  path: '/archive/external',
  name: 'externalArchive',
  component: () => import('@/views/statistics/external-archive.vue'),
  meta: { title: '外部影像档案袋', cache: false },
}

const archiveEmbeddedRoute: RouteRecordRaw = {
  path: '/archive/embed',
  name: 'archiveEmbedded',
  component: () => import('@/views/statistics/archive.vue'),
  meta: {
    title: '影像档案袋',
    icon: 'i-lucide:folder-open',
    auth: ['record:read'],
    cache: false,
  },
}

const archiveWorkbenchRoute: RouteRecordRaw = {
  path: '/archive-workbench',
  name: 'archiveWorkbench',
  component: () => import('@/views/data-relations/index.vue'),
  props: { archiveOnly: true },
  meta: {
    title: '病案工作台',
    icon: 'i-lucide:layout-dashboard',
    auth: ['system:read'],
    cache: false,
  },
}

const authenticationTestRoute: RouteRecordRaw = {
  path: '/auth-test',
  name: 'authenticationApiTest',
  component: () => import('@/views/auth-test/index.vue'),
  meta: {
    title: '认证与外部访问测试台',
    icon: 'i-lucide:key-round',
    auth: ['user:manage'],
    cache: false,
  },
}

const nginxBrowserRoute: RouteRecordRaw = {
  path: '/nginx-browser',
  name: 'nginxBrowser',
  component: () => import('@/views/nginx-browser/index.vue'),
  meta: {
    title: 'Nginx 文件浏览',
    icon: 'i-lucide:folder-open',
    auth: ['record:read'],
    cache: true,
  },
}

const uiComponentsRoute: RouteRecordRaw = {
  path: '/ui-components',
  name: 'uiComponents',
  component: () => import('@/views/ui-components/index.vue'),
  meta: { title: 'UI 组件', icon: 'i-lucide:component', cache: false },
}

const constantRoutes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/login.vue'),
    meta: { title: '登录' },
  },
  {
    path: '/idcard',
    name: 'idcardSearch',
    component: () => import('@/views/idcard/index.vue'),
    meta: { title: '病案查询' },
  },
  {
    path: '/idcard/:idCard',
    name: 'scanImg',
    component: () => import('@/views/idcard/index.vue'),
    meta: { title: '病案图像查询' },
  },
  publicStatusRoute,
  externalArchiveRoute,
  archiveStandaloneRoute,
  {
    path: '/:all(.*)*',
    name: 'notFound',
    component: () => import('@/views/[...all].vue'),
    meta: { title: '页面不存在' },
  },
]

const systemRoutes: RouteRecordRaw[] = [
  {
    path: '/',
    name: 'layout',
    component: () => import('@/layouts/index.vue'),
    meta: {
      title: () => useSettingsStore().settings.home.title,
      breadcrumb: false,
    },
    children: [
      {
        path: '',
        name: 'home',
        component: () => import('@/views/index.vue'),
        meta: {
          title: () => useSettingsStore().settings.home.title,
          icon: 'i-lucide:house',
          breadcrumb: false,
        },
      },
      {
        path: 'reload',
        name: 'reload',
        component: () => import('@/views/reload.vue'),
        meta: { title: '重新加载', breadcrumb: false },
      },
    ],
  },
]

const asyncRoutes: Route.recordMainRaw[] = [
  {
    meta: { title: '系统', icon: 'i-lucide:settings' },
    children: [
      {
        path: '/users',
        component: () => import('@/views/users/index.vue'),
        meta: {
          title: '用户管理',
          icon: 'i-lucide:user-round',
          auth: ['user:manage'],
          cache: true,
        },
      },
      {
        path: '/permissions',
        component: () => import('@/views/permissions/index.vue'),
        meta: {
          title: '权限管理',
          icon: 'i-lucide:shield-check',
          auth: ['role:read'],
          cache: true,
        },
      },
      {
        path: '/settings',
        component: () => import('@/views/settings/index.vue'),
        meta: {
          title: '系统设置',
          icon: 'i-lucide:sliders-horizontal',
          auth: ['system:read'],
          cache: true,
        },
      },
      {
        path: '/login-settings',
        redirect: '/settings?section=login-support',
        meta: {
          title: '登录页文案',
          auth: ['system:read'],
          menu: false,
          breadcrumb: false,
          activeMenu: '/settings',
          cache: false,
        },
      },
    ],
  },
  {
    meta: { title: '业务', icon: 'i-lucide:layout-grid' },
    children: [
      {
        path: '/records',
        component: () => import('@/views/records/index.vue'),
        // 只缓存筛选状态，见 useListFilterCache，不缓存组件实例
        meta: { title: '扫描页数据', icon: 'i-lucide:files', auth: ['record:read'], cache: false },
      },
      {
        path: '/patients',
        component: () => import('@/views/patients/index.vue'),
        // 只缓存筛选状态，见 useListFilterCache，不缓存组件实例
        meta: { title: '患者管理', icon: 'i-lucide:users-round', auth: ['record:read'], cache: false },
      },
      {
        path: '/statistics',
        component: () => import('@/views/statistics/index.vue'),
        // 只缓存筛选状态，见 useListFilterCache，不缓存组件实例
        meta: { title: '病案扫描统计', icon: 'i-lucide:chart-column', auth: ['statistics:read'], cache: false },
      },
      {
        path: '/statistics-archives',
        component: () => import('@/views/statistics/ArchiveData.vue'),
        meta: { title: '病案数据', icon: 'i-lucide:file-text', auth: ['statistics:read'], cache: false },
      },
      {
        path: '/statistics-detail',
        component: () => import('@/views/statistics-detail/index.vue'),
        meta: { title: '统计明细', icon: 'i-lucide:table-2', auth: ['statistics:read'], cache: true },
      },
      {
        path: '/records-statistics',
        redirect: '/statistics',
        meta: {
          title: '病案扫描统计',
          auth: ['statistics:read'],
          menu: false,
          breadcrumb: false,
          activeMenu: '/statistics',
          cache: false,
        },
      },
      {
        path: '/archive-boxes',
        component: () => import('@/views/archive-boxes/index.vue'),
        meta: { title: '档案装箱管理', icon: 'i-lucide:archive', auth: ['record:read'], cache: true },
      },
      {
        path: '/oss-browser',
        component: () => import('@/views/oss-browser/index.vue'),
        meta: { title: 'OSS 文件浏览', icon: 'i-lucide:folder-open', auth: ['record:manage'], cache: true },
      },
      nginxBrowserRoute,
      archiveEmbeddedRoute,
      {
        path: '/audit-images',
        component: () => import('@/views/audit-images/index.vue'),
        meta: { title: '病案图片访问审计', icon: 'i-lucide:eye', auth: ['log:read'], cache: true },
      },
    ],
  },
  {
    meta: { title: '数据治理', icon: 'i-lucide:network' },
    children: [
      archiveWorkbenchRoute,
      {
        path: '/data-relations',
        component: () => import('@/views/data-relations/index.vue'),
        meta: {
          title: '病案工作台',
          icon: 'i-lucide:workflow',
          auth: ['system:read'],
          cache: false,
        },
      },
      {
        path: '/database-browse',
        component: () => import('@/views/database-browse/index.vue'),
        meta: {
          title: '数据表浏览',
          icon: 'i-lucide:table-2',
          auth: ['system:db:browse'],
          // 表格里是脱敏后的数据行，离开页面即丢弃，不做 KeepAlive 缓存。
          cache: false,
        },
      },
      {
        path: '/data-exchange',
        component: () => import('@/views/data-exchange/index.vue'),
        meta: { title: '数据导入导出', icon: 'i-lucide:arrow-left-right', auth: ['record:read', 'statistics:read'], cache: true },
      },
      {
        path: '/ocr-batches',
        component: () => import('@/views/ocr-batches/index.vue'),
        meta: { title: '历史影像识别', icon: 'i-lucide:scan-text', auth: ['ocr:batch-run'] },
      },
      {
        path: '/oss-migration',
        component: () => import('@/views/oss-migration/index.vue'),
        meta: { title: 'OSS 迁移管理', icon: 'i-lucide:cloud-upload', auth: ['record:read'], cache: true },
      },
    ],
  },
  {
    meta: { title: '运维', icon: 'i-lucide:wrench' },
    children: [
      {
        path: '/operations-center',
        component: () => import('@/views/operations-center/index.vue'),
        meta: {
          title: '运维诊断中心',
          icon: 'i-lucide:clipboard-check',
          auth: ['system:read'],
          cache: true,
        },
      },
      {
        path: '/logs',
        component: () => import('@/views/logs/index.vue'),
        meta: { title: '日志管理', icon: 'i-lucide:file-search', auth: ['log:read'], cache: true },
      },
      {
        path: '/runtime-errors',
        component: () => import('@/views/runtime-errors/index.vue'),
        meta: {
          title: '运行错误中心',
          icon: 'i-lucide:bug',
          auth: ['system:error:read'],
          cache: true,
        },
      },
      {
        path: '/monitoring',
        component: () => import('@/views/monitoring-dashboard/index.vue'),
        meta: { title: '系统与数据库监控', icon: 'i-lucide:activity', auth: ['system:read'], cache: true },
      },
      {
        path: '/response-analysis',
        redirect: to => ({ path: '/monitoring', query: to.query, hash: '#response-analysis' }),
        meta: {
          title: '接口响应分析',
          icon: 'i-lucide:gauge',
          auth: ['system:read'],
          cache: false,
        },
      },
      authenticationTestRoute,
    ],
  },
  {
    meta: { title: '帮助', icon: 'i-lucide:circle-question-mark' },
    children: [
      {
        path: '/help',
        component: () => import('@/views/help/index.vue'),
        meta: { title: '帮助与文档', icon: 'i-lucide:book-open', cache: true },
      },
      uiComponentsRoute,
    ],
  },
]

export {
  asyncRoutes,
  constantRoutes,
  systemRoutes,
}
