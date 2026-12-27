# 前端工程规范

> 本文档定义 MRR 前端项目的编码规范、架构约定和最佳实践。
> 与 `DESIGN.md`（视觉设计语言）和 [项目规则](../AGENTS.md)配合使用。

---

## 1. 技术栈总览

| 层次 | 技术 | 版本 | 用途 |
|------|------|------|------|
| 框架 | Vue 3 | ^3.5 | Composition API + `<script setup>` |
| 语言 | TypeScript | ^5.9 | 类型安全 |
| 构建 | Vite | ^8.0 | HMR + 构建 |
| UI 组件 | Element Plus | ^2.13 | 表单/表格/弹窗/布局 |
| UI 框架 | Fantastic Admin (Fa*) | - | 内置 41 个业务组件 |
| CSS | UnoCSS (Wind3) | ^66.6 | 原子化 CSS |
| 状态管理 | Pinia | ^3.0 | 全局状态 |
| 路由 | Vue Router | ^5.0 | SPA 路由 |
| HTTP | Axios | ^1.14 | API 请求 |
| 表单验证 | VeeValidate + Zod | ^4.15 / ^4.3 | 声明式校验 |
| 图标 | Lucide Vue + Iconify | - | 统一图标 |
| 包管理 | pnpm | ^10.33 | 依赖管理 |
| 代码生成 | Plop | ^4.0 | 模板化创建 |
| Lint | ESLint (Antfu) | ^10.1 | 代码检查 |
| Style | Stylelint | ^17.6 | 样式检查 |

---

## 2. 项目结构

遵循 [ADR-0012](../docs/adr/0012-frontend-feature-boundaries.md)。跨页业务组件按文件导入，由页面负责装配。不要从其他页面私有目录借用实现。公共控件保留在 components 或 ui，业务模块不得互相导入或反向依赖页面、路由实现和布局。

在仓库根运行 `python3 scripts/check_architecture_boundaries.py`。检查覆盖相对路径、@/、字面量动态导入和转出。移除旧引用时同步缩减 [逐文件清单](../quality/frontend-page-imports.json)，不要用目录通配符放行。动态拼接和自动导入仍需代码审查。

```
src/
├── api/                      # API 层
│   ├── index.ts              # Axios 实例 + 拦截器
│   ├── types.ts              # 所有 API 类型定义
│   └── modules/              # 按领域划分的 API 模块
├── assets/                   # 静态资源
│   ├── icons/                # SVG 图标
│   ├── images/               # 图片
│   └── styles/               # 全局样式
│       ├── globals.css       # CSS 变量 / 全局样式
│       ├── nprogress.css
│       └── resources/        # SCSS 变量与工具函数
├── components/               # 业务组件
│   ├── AccountButton/        # 用户头像/下拉组件
│   │   ├── index.vue
│   │   └── profile.vue
│   ├── AccountForm/          # 登录/注册/密码表单
│   └── shared/               # 共享业务组件
├── features/                 # 跨页业务组件及其私有实现
├── layouts/                  # 布局组件
│   ├── index.vue             # 主布局
│   └── components/
│       ├── Header/           # 顶部导航
│       ├── MainSidebar/      # 一级侧栏
│       ├── SubSidebar/       # 二级侧栏
│       ├── Topbar/           # 工具栏 + 面包屑 + 标签栏
│       └── ...
├── menu/                     # 菜单配置
├── mock/                     # Mock 数据 (开发环境)
├── router/
│   ├── index.ts              # 路由实例
│   ├── routes.ts             # 路由定义
│   ├── guards.ts             # 导航守卫
│   └── extensions.ts         # 路由扩展 (标签栏集成)
├── settings/                 # 应用配置
├── store/
│   └── modules/              # Pinia 状态模块
├── types/                    # TypeScript 类型声明
├── ui/
│   ├── components/           # Fa* 组件库 (41 个)
│   ├── provider/             # UI 提供者 (ElementPlus 安装)
│   └── shadcn/               # shadcn-vue 组件
├── utils/
│   ├── composables/          # 组合式函数
│   └── ...
└── views/                    # 页面组件 (默认由 router/routes.ts 静态注册)
    ├── index.vue             # 首页/仪表盘
    ├── login.vue             # 登录页
    ├── records/index.vue     # 扫描记录管理
    ├── statistics/index.vue  # 统计分析
    ├── users/index.vue       # 用户管理
    └── ...
```

### 2.1 目录约定

| 目录 | 职责 | 约束 |
|------|------|------|
| `api/modules/` | 每个后端领域一个文件 | 文件名与后端 API 对应，如 `records.ts` → `/api/v1/scan/*` |
| `views/` | 每个路由一个目录 | 由 `router/routes.ts` 显式注册，目录名 kebab-case；旧路由模式配置兼容归一为 frontend |
| `components/` | 业务复用组件 | 每个组件一个目录，`index.vue` 为入口 |
| `ui/components/` | Fa* 通用 UI 组件 | 遵循框架组件设计规范 |
| `store/modules/` | 每个领域一个 Store | 组合式 API (`defineStore('name', () => {})`) |

---

## 3. Vue 3 编码约定

### 3.1 SFC 结构

每个 `.vue` 文件严格遵循以下区块顺序：

```vue
<route lang="yaml">
meta:
  title: 页面标题
  icon: icon-name
  constant: false
  auth: ['permission:code']
</route>

<script setup lang="ts">
defineOptions({ name: 'PageName' })

// 1. 类型导入 (from @/api/types 或 @/types)
import type { ScanRecord } from '@/api/types'

// 2. 组件导入 (局部组件)
import DetailDialog from './components/DetailDialog.vue'

// 3. Vue/Router/Pinia 组合式 API
import { ref, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { useUserStore } from '@/store/modules/user'

// 4. API 模块导入
import { getRecords, deleteRecord } from '@/api/modules/records'

// 5. 响应式状态
const loading = ref(false)
const tableData = ref<ScanRecord[]>([])

// 6. 计算属性
const totalPages = computed(() => Math.ceil(total.value / pageSize.value))

// 7. 函数定义 (按生命周期顺序)
async function loadData() { /* ... */ }
function handleSearch() { /* ... */ }
function handleCreate() { /* ... */ }
function handleEdit(row: ScanRecord) { /* ... */ }
function handleDelete(id: number) { /* ... */ }

// 8. 生命周期
onMounted(() => { loadData() })

// 9. 侦听器
watch(searchText, () => { loadData() })
</script>

<template>
  <!-- 模板 -->
</template>

<style scoped>
/* 作用域样式 */
</style>
```

### 3.2 命名规范

| 类别 | 规范 | 示例 |
|------|------|------|
| 组件名 | PascalCase | `RecordsPage`, `DetailDialog` |
| 目录名 | kebab-case | `archive-boxes/`, `oss-migration/` |
| 变量 | camelCase | `tableData`, `searchText` |
| 常量 | UPPER_SNAKE | `BATCH_SIZE`, `MAX_FILE_SIZE` |
| 函数 | camelCase 动词前缀 | `loadData`, `handleSearch`, `formatDate` |
| 事件 | kebab-case | `@row-click`, `@update:model-value` |
| Props | camelCase | `pageSize`, `showDetail` |
| 类型 | PascalCase | `ScanRecord`, `LoginResponse` |
| Pinia Store | useXxxStore | `useUserStore`, `useSettingsStore` |
| API 函数 | 动词 + 资源 | `getRecords`, `deleteRecord`, `updateUser` |

### 3.3 `<script setup>` 约定

```vue
<script setup lang="ts">
// ✅ 正确: defineOptions 放在最前
defineOptions({ name: 'RecordsPage' })

// ✅ 正确: 使用 type-only 导入
import type { ScanRecord } from '@/api/types'

// ✅ 正确: defineProps / defineEmits 紧随导入之后
const props = defineProps<{ recordId: number }>()
const emit = defineEmits<{ close: []; saved: [id: number] }>()

// ❌ 避免: 在 setup 中使用选项式 API
// export default { methods: { ... } }

// ❌ 避免: 非必要的 this 引用
</script>
```

---

## 4. API 层规范

### 4.1 模块文件结构

每个 `api/modules/*.ts` 文件遵循统一模式——使用类型安全封装函数：

```typescript
import type { PaginatedResult, ScanRecord, ScanRequest } from '../types'
import api, { deleteRequest, getRequest, postRequest, putRequest } from '../index'

/** GET /api/v1/scan/page — 分页获取扫描记录 */
export function getScanList(params: { page: number, size: number }) {
  return getRequest<PaginatedResult<ScanRecord>>('/api/v1/scan/page', { params })
}

/** POST /api/v1/scan — 创建新的扫描记录 */
export function createScan(data: ScanRequest) {
  return postRequest<ScanRecord>('/api/v1/scan', data)
}

/** PUT /api/v1/scan/{id} — 更新扫描记录 */
export function updateScan(id: string | number, data: Partial<ScanRequest>) {
  return putRequest<ScanRecord>(`/api/v1/scan/${id}`, data)
}

/** DELETE /api/v1/scan/{id} — 删除扫描记录 */
export function deleteScan(id: string | number) {
  return deleteRequest(`/api/v1/scan/${id}`)
}

/** POST /api/v1/scan/batch-download — blob 下载（原始 api，响应不拆包） */
export function batchDownloadRecords(ids: (string | number)[]) {
  return api.post('/api/v1/scan/batch-download', { ids }, { responseType: 'blob' })
}
```

### 4.2 响应约定

Axios 拦截器会尝试识别响应中的业务码（`code` / `status`），**仅在命中错误条件时** reject 或触发跳转；其余情况把 `response.data` 整体**原样返回，不做拆包**，返回类型为 `ApiResult<T>`。业务数据在 `res.data`，`meta.requestId` 等同级字段可直接读取。

- **`getRequest<T>`/`postRequest<T>`/`putRequest<T>`/`deleteRequest<T>`**：返回 `Promise<ApiResult<T>>`，调用方用 `res.data` 取业务数据
- **`api.get`/`api.post` (raw)**：用于 blob 二进制下载（`responseType: 'blob'`）。Blob 解析不出业务码，因未命中错误条件而原样返回；需要读取响应头时使用 `getRawRequest`（`src/api/raw-response.ts`）
- 命中 `code` 非 2xx、`status === 0`、401 或密码强制修改时，由拦截器统一 reject / 登出 / 跳转；`status === 1` 与 `UP/DOWN/WARNING/UNKNOWN` 状态串按原样放行。调用方只负责 `try/catch`

```typescript
// ✅ 标准 JSON API：类型安全封装返回完整 ApiResult
const res = await getRequest<MyData>('/api/v1/resource')
console.log(res.data)             // MyData | undefined
console.log(res.meta?.requestId)  // 可用于诊断

// ✅ Blob 下载：用原始 api.get（避免业务码解析影响二进制）
const blob = await api.get<Blob>('/api/v1/export', { responseType: 'blob' })

// ✅ Auth 端点：用 postRequest + skipGlobalError
postRequest<LoginResponse>('/api/v1/auth/login', payload, { skipGlobalError: true })
```

### 4.3 错误处理

```typescript
// API 层: 不捕获异常，让调用方处理
export function getScanList(params: { page: number, size: number }) {
  return getRequest<PaginatedResult<ScanRecord>>('/api/v1/scan/page', { params })
}

// 视图层: try/catch/finally
async function loadData() {
  loading.value = true
  try {
    const res = await getScanList({ page: page.value, size: pageSize.value })
    tableData.value = res.data?.list ?? []
    total.value = res.data?.total ?? 0
  }
  catch (err: unknown) {
    const msg = err instanceof Error ? err.message : '加载失败'
    ElMessage.error(msg)
  }
  finally {
    loading.value = false
  }
}
```

### 4.4 skipGlobalError 配置

Axios 实例请求配置支持 `skipGlobalError: true`，跳过全局 toast 错误提示：

```typescript
interface AxiosRequestConfig {
  retry?: boolean         // 启用重试 (最大 3 次)
  retryCount?: number     // 当前重试次数 (内部使用)
  skipGlobalError?: boolean  // 跳过全局错误提示 (auth 端点使用)
}
```

### 4.5 401 防抖

并发 401 响应时通过 `isLoggingOut` 标志防止多次登出重定向。

---

## 5. Pinia Store 规范

### 5.1 Store 定义模式

```typescript
// store/modules/user.ts
import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import { login as apiLogin } from '@/api/modules/auth'

export const useUserStore = defineStore('user', () => {
  // 1. State (使用 ref)
  const token = ref(localStorage.getItem('token') || '')
  const profile = ref<AuthUser | null>(null)

  // 2. Getters (使用 computed)
  const isLoggedIn = computed(() => !!token.value)
  const roleCode = computed(() => profile.value?.roleCode ?? '')

  // 3. Actions (普通函数)
  async function login(username: string, password: string) {
    const res = await apiLogin({ username, password })
    token.value = res.token
    profile.value = res.user
    localStorage.setItem('token', res.token)
  }

  function logout() {
    token.value = ''
    profile.value = null
    localStorage.removeItem('token')
  }

  return { token, profile, isLoggedIn, roleCode, login, logout }
})
```

### 5.2 Store 职责划分

| Store | 职责 | 持久化 |
|-------|------|--------|
| `user` | 认证状态、用户信息、权限 | localStorage |
| `settings` | 主题/布局/偏好设置 | localStorage |
| `menu` | 菜单树生成与过滤 | 无 |
| `route` | 路由表生成 | 无 |
| `tabbar` | 标签栏状态 | 无 |
| `keepAlive` | 页面缓存管理 | 无 |

### 5.3 跨 Store 访问

```typescript
// store/modules/xxx.ts
import { useUserStore } from './user'

export const useSomeStore = defineStore('some', () => {
  const userStore = useUserStore()

  function canAccess(permission: string) {
    return userStore.permissions.includes(permission)
  }

  return { canAccess }
})
```

---

## 6. 路由规范

### 6.1 路由定义 (`router/routes.ts`)

当前唯一受支持的注册方式为显式 `frontend` 路由表 `router/routes.ts`。历史 filesystem/backend 配置兼容归一为 frontend，守卫通过 `router.addRoute('layout', childRoute)` 动态注册已审核业务路由。以下代码为节选，完整定义见 `router/routes.ts`。

```typescript
// 常量路由 (无需登录)
export const constantRoutes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/login.vue'),
    meta: { title: '登录' },
  },
]

// 系统路由 (始终存在)：layout 容器 + 子路由，component 使用动态 import 懒加载
export const systemRoutes: RouteRecordRaw[] = [
  {
    path: '/',
    name: 'layout',
    component: () => import('@/layouts/index.vue'),
    meta: { breadcrumb: false },
    children: [
      {
        path: '',
        name: 'home',
        component: () => import('@/views/index.vue'),
        meta: { icon: 'i-lucide:house' },
      },
    ],
  },
]

// 异步路由 (登录并按权限生成后注册到 'layout')
export const asyncRoutes: Route.recordMainRaw[] = [
  {
    meta: { title: '系统', icon: 'i-lucide:settings' },
    children: [
      {
        path: '/users',
        component: () => import('@/views/users/index.vue'),
        meta: { title: '用户管理', icon: 'i-lucide:user-round', auth: ['user:manage'], cache: true },
      },
    ],
  },
]
```

### 6.2 路由元信息约定

```typescript
meta: {
  title?: string | (() => string) // 页面标题
  icon?: string         // 菜单图标
  auth?: string | string[] // 所需权限；数组满足任一即可访问，未声明表示登录即可访问
  menu?: boolean        // 是否在菜单中显示
  breadcrumb?: boolean  // 是否显示面包屑
  cache?: boolean | string | string[] // 页面缓存 (配合 keepAlive)
  noCache?: string | string[] // 不缓存的组件名
  activeMenu?: string   // 高亮菜单项
  link?: string         // 外链
}
```

### 6.3 导航守卫

`router/guards.ts` 中 `setupGuards` 的注册顺序：

1. **`setupRoutes`** — 外部调阅上下文 / 会话验证 → 按 `routeBaseOn` 生成并注册路由
2. **`setupRedirectAuthChildrenRoute`** — 为父路由挑选首个有权限的子路由
3. **`setupProgress`** — NProgress 加载条 (延迟 200ms)
4. **`setupTitle`** — 动态文档标题 (`afterEach`)
5. **`setupKeepAlive`** — 页面缓存管理 (`afterEach`)
6. **`setupOther`** — 滚动到顶部 (`afterEach`)

---

## 7. 组件设计规范

### 7.1 组件分类

| 层级 | 目录 | 说明 | 示例 |
|------|------|------|------|
| **Ui** | `ui/components/` | 通用 UI 原子组件 (Fa*) | `FaIcon`, `FaKbd`, `FaPinInput` |
| **Shadcn** | `ui/shadcn/` | shadcn-vue 组件 | `Button`, `Dialog`, `Table` |
| **业务** | `components/` | 领域相关复用组件 | `AccountForm/LoginForm.vue` |
| **页面** | `views/` | 路由页面组件 | `records/index.vue` |
| **布局** | `layouts/` | 页面布局组件 | `index.vue`, `Header/` |

### 7.2 组件 Props 规范

```vue
<script setup lang="ts">
// ✅ 正确: 使用 interface 定义 props, 带 JSDoc
interface Props {
  /** 加载状态 */
  loading?: boolean
  /** 数据列表 */
  data: ScanRecord[]
  /** 分页信息 */
  pagination: { page: number; size: number; total: number }
}

const props = withDefaults(defineProps<Props>(), {
  loading: false,
})

// ✅ 正确: 复杂类型使用 type-only import
import type { ScanRecord } from '@/api/types'
</script>
```

### 7.3 Emits 规范

```vue
<script setup lang="ts">
// ✅ 正确: 使用类型化 emits
const emit = defineEmits<{
  close: []
  saved: [id: number]
  'update:model-value': [value: string]
}>()

// ❌ 避免: 字符串 emits (无类型安全)
// defineEmits(['close', 'saved'])
</script>
```

### 7.4 权限表达

仓库**没有** `v-auth` 自定义指令。统一使用 `useAuth()`（`src/utils/composables/useAuth.ts`）返回的 `auth()` / `authAll()`，配合 `v-if` 或 `:disabled` 控制按钮与操作入口：

```vue
<script setup lang="ts">
const { auth, authAll } = useAuth()
const canDelete = computed(() => auth('record:delete'))
const canManage = computed(() => auth(['record:manage', 'user:manage']))
const canBatch = computed(() => authAll(['record:read', 'record:download']))
</script>

<template>
  <el-button v-if="canDelete" @click="handleDelete">删除</el-button>
  <el-button v-if="canManage">管理</el-button>
  <el-button v-if="canBatch">批量下载</el-button>
</template>
```

判定规则：会话未验证（`isSessionVerified`）一律拒绝；`ADMIN` 角色直通；`settings.app.enablePermission` 关闭时放行；其余按 `src/utils/permission.ts` 的权限继承表判定。`auth()` 传数组为「满足任一」，`authAll()` 要求全部满足。

页面级拦截在 `src/App.vue`：`isAuth` 先经 `canRenderArchiveRoute(...)` 放行外部调阅 / 遗留档案路由，否则执行 `route.matched.every(item => auth(item.meta.auth ?? ''))`，不满足时渲染 `FaNotAllowed`；菜单过滤在 `store/modules/menu.ts`。无调用的历史 FaAuth 包装已删除；权限仍由现有路由守卫与业务权限判断负责。

前端只负责可见性，**后端是唯一授权边界**；`auth()` 的结果不得作为跳过服务端鉴权的依据。

---

## 8. 样式规范

### 8.1 CSS 方案优先级

```
UnoCSS 原子类 (首选) → scoped CSS → 全局 CSS
```

### 8.2 UnoCSS 约定

```vue
<template>
  <!-- ✅ 正确: 使用 UnoCSS 原子类 -->
  <div class="flex items-center gap-2 p-4 bg-white rounded-lg shadow-sm">
    <span class="text-sm text-gray-500">总数:</span>
    <span class="text-lg font-semibold text-primary">{{ total }}</span>
  </div>

  <!-- ✅ 正确: 使用 UnoCSS 变体 -->
  <div class="hover:bg-gray-50 dark:bg-gray-800">
    <!-- 内容 -->
  </div>
</template>
```

### 8.3 scoped CSS 约定

```vue
<style scoped>
/* ✅ 正确: 使用 .page-shell 作为根容器类名, BEM 命名 */
.page-shell {
  .page-header {
    margin-bottom: 16px;
  }
  .search-form {
    display: flex;
    gap: 12px;
  }
}

/* ✅ 正确: CSS 变量通过 v-bind 连接响应式状态 */
.text-highlight {
  color: v-bind('themeColor');
}
</style>
```

### 8.4 页面布局模式

普通分页使用 [useCrudList](src/composables/useCrudList.ts)。将 `fetchApi` 第二个参数中的 `signal` 透传给现有 API，若回调内需要写入额外状态，先检查 `isCurrent()`。静默刷新只使用已提交的扁平条件快照（标量或标量数组），有请求在途或页面停用时跳过。轮询计时仍由 `useVisibleInterval` 管理。

同页有多块可独立重试的只读数据时，参照[统计概览](src/views/statistics/index.vue)和[统计明细](src/views/statistics/ArchiveData.vue)，每块分别创建 [useLatestQuery](src/composables/useLatestQuery.ts) 实例。仅在必须同时成功时共用一次 `run` 和同一个信号。调用方提供权限判断，会话或权限变化时同步 `cancel()` 并清除数据和错误。组件销毁自动取消。此机制不处理保存、删除、导出或外部票据。

真实总数列表可参考[接口日志](src/views/logs/index.vue)。把筛选、结果和分页放在同一个 [MrrDataTablePanel](src/components/MrrDataTablePanel/index.vue) 内。[TablePagination](src/components/MrrDataTablePanel/TablePagination.vue) 从面板读取加载状态，页码和每页条数交给 [useCrudList](src/composables/useCrudList.ts) 管理。以下模板片段省略页面特有的列和错误提示。

```vue
<template>
  <MrrPageShell>
    <MrrDataTablePanel title="查询结果" :loading="loading" :result-key="resultVersion">
      <template #filters>
        <MrrFilterActionButton action="search" :busy="loading" :pending="loading" @click="handleSearch">
          查询
        </MrrFilterActionButton>
      </template>
      <el-table :data="list">
        <el-table-column prop="filename" label="文件名" />
      </el-table>
      <template #pagination>
        <TablePagination :page="pageNum" :size="pageSize" :total="total" @size-change="handleSizeChange" @page-change="handlePageChange" />
      </template>
    </MrrDataTablePanel>
  </MrrPageShell>
</template>
```

游标查询使用 [MrrCursorPagination](src/components/MrrCursorPagination/index.vue)，仅允许跳转到已有游标的页面。特殊每页条数和业务规则保留各自适配。

管理端日期、容量和时长使用 [display-format](src/utils/display-format.ts)。时长传秒，毫秒先换算。缺失值不补零。迁移阶段指标的 MiB、吞吐率及专用日期格式保留原单位和精度。

---

## 9. 状态管理数据流

```
用户操作 → View (Vue SFC)
              │
              ▼
          API Module (api/modules/*.ts)
              │
              ▼
          Axios Instance (api/index.ts)
              │ 请求拦截器 → 注入 Token
              │ 响应拦截器 → 识别业务码，未命中错误则原样返回
              ▼
          后端 API
              │
              ▼
          API Module ← 返回 ApiResult<T>
              │
              ▼
          View / Store
              │
              ▼
          更新响应式状态 → UI 更新
```

### 9.1 本地 vs 全局状态决策

| 状态类型 | 存放位置 | 示例 |
|----------|----------|------|
| 组件内部 UI 状态 | 组件的 `ref` | 弹窗显隐、表单加载中 |
| 跨组件/路由共享 | Pinia Store | 用户信息、菜单 |
| 服务端数据 | API 模块 | 扫描记录、统计 |
| URL 参数 | `useRoute().query` | 分页页码、搜索条件 |

```typescript
// ✅ 正确: 列表页数据使用局部 ref, 不放入 Store
const tableData = ref<ScanRecord[]>([])

// ✅ 正确: 全局认证信息放入 Store
const userStore = useUserStore()
const token = computed(() => userStore.token)
```

---

## 10. 表单验证规范

### 10.1 使用 VeeValidate + Zod

```vue
<script setup lang="ts">
import { useForm } from 'vee-validate'
import { toTypedSchema } from '@vee-validate/zod'
import { z } from 'zod'

const validationSchema = toTypedSchema(z.object({
  username: z.string().min(1, '用户名不能为空'),
  password: z.string().min(6, '密码至少 6 位'),
}))

const { defineField, errors, handleSubmit } = useForm({
  validationSchema,
})

const [username, usernameAttrs] = defineField('username')
const [password, passwordAttrs] = defineField('password')

const onSubmit = handleSubmit(async (values) => {
  await login(values.username, values.password)
})
</script>

<template>
  <form @submit="onSubmit">
    <el-form-item label="用户名" :error="errors.username">
      <el-input v-model="username" v-bind="usernameAttrs" />
    </el-form-item>
    <el-form-item label="密码" :error="errors.password">
      <el-input v-model="password" type="password" v-bind="passwordAttrs" />
    </el-form-item>
    <el-button type="primary" native-type="submit">登录</el-button>
  </form>
</template>
```

---

## 11. 错误处理规范

```typescript
// API 层: 使用类型安全封装, 不吞异常
export function getRecords() {
  return getRequest<PaginatedResult<ScanRecord>>('/api/v1/scan/page')
}

// 视图层: 统一 try/catch 模式
async function loadData() {
  loading.value = true
  try {
    const res = await getRecords()
    tableData.value = res.data?.list ?? []
    total.value = res.data?.total ?? 0
  } catch (e: any) {
    ElMessage.error(e?.message || '加载失败')
  } finally {
    loading.value = false
  }
}

// 视图层: 写入操作需用户确认
async function handleDelete(id: number) {
  try {
    await actionDialog.confirm('确定删除这条记录吗？', '删除记录', { type: 'warning', confirmButtonText: '删除' })
  } catch {
    return
  }
  await deleteRecord(id)
  ElMessage.success('删除成功')
  await loadData()
}
```

从 `@/ui/components/ActionDialog` 导入 `actionDialog`。确认后继续请求，关闭或取消时 Promise 拒绝。

---

## 12. 性能规范

### 12.1 代码分割

```typescript
// ✅ 正确: 路由懒加载 (router/routes.ts 中的动态 import；filesystem 模式由插件生成)

// ✅ 正确: 组件异步加载
const DetailDialog = defineAsyncComponent(() =>
  import('./components/DetailDialog.vue')
)

// ❌ 避免: 非必要的大组件同步导入
```

### 12.2 响应式性能

```vue
<script setup lang="ts">
// ✅ 正确: 大列表使用 shallowRef
import { shallowRef } from 'vue'
const tableData = shallowRef<ScanRecord[]>([])

// ✅ 正确: 计算属性缓存
const displayData = computed(() =>
  tableData.value.filter(item => item.status === 'active')
)

// ❌ 避免: 模板中复杂计算
// <div>{{ list.filter(x => x.active).map(x => x.name).join(',') }}</div>
</script>
```

### 12.3 缓存策略

```typescript
// ✅ 正确: 请求缓存 (antd/缓存工具)
// ✅ 正确: keep-alive 页面缓存 (已由路由守卫自动处理)
// ✅ 正确: 计算属性而非方法调用
```

---

## 13. 图标使用规范

```vue
<template>
  <!-- ✅ 正确: 使用 Lucide 图标 (按需导入, Tree-shaking) -->
  <FaIcon name="i-lucide:search" />

  <!-- ✅ 正确: 使用 Element Plus 图标 -->
  <el-icon><Search /></el-icon>

  <!-- ❌ 避免: 直接引入整个 Iconify 集合 -->
</template>

<script setup lang="ts">
// ✅ 正确: 按需导入 Lucide 图标
import { Search, Edit, Delete } from 'lucide-vue-next'
</script>
```

---

## 14. 国际化约定

虽然当前版本仅支持中文，但编码时遵循 i18n 友好原则：

```vue
<template>
  <!-- ✅ 正确: UI 文案使用 Element Plus 内置国际化 -->
  <el-table :empty-text="'暂无数据'" />

  <!-- ✅ 正确: 业务文案后续接入 i18n 时易迁移 -->
  <span>{{ '扫描记录' }}</span>
</template>
```

---

## 15. 环境变量规范

| 变量 | 环境 | 默认值 | 说明 |
|------|------|--------|------|
| `VITE_APP_TITLE` | 全部 | MRR 管理系统 | 应用标题 |
| `VITE_APP_API_BASEURL` | dev | `http://localhost:18045` | 后端 API 地址 |
| `VITE_APP_API_BASEURL` | prod | `/` | 生产环境同域或反向代理 |
| `VITE_BUILD_MOCK` | test | true | 测试环境启用 Mock |
| `VITE_BUILD_COMPRESS` | prod | gzip,brotli | 构建压缩 |
| `VITE_BUILD_SOURCEMAP` | test/prod | false | Source Map |

> 生产构建的 modern polyfill 由 `vite/plugins.ts` 固定开启（`modernPolyfills: true`），`scripts/verify-chrome86-build.mjs` 会校验产物中的 polyfill 内容。`.env.production` 中遗留的 `VITE_BUILD_MODERN_POLYFILLS` 声明没有任何代码读取点，**不生效也请勿依赖**；关闭 polyfill 会破坏 Chrome 86 基线。

---

## 16. 提交规范

遵循 Conventional Commits，由 `.commitlintrc.js` 和 `cz-git` 强制执行：

```
<type>(<scope>): <description>

类型: feat | fix | docs | style | refactor | perf | test | chore | ci
范围:   component | api | store | router | style | build | deps
```

示例：
```
feat(records): 添加批量导出功能
fix(api): 修复 Token 刷新时 401 循环
style(theme): 调整表格行高亮颜色
```

---

## 17. 测试策略

| 测试类型 | 工具 | 覆盖范围 |
|----------|------|----------|
| 单元测试 | Vitest | Store、Utils、API 模块 |
| 组件测试 | Vitest + Vue Test Utils | Fa* 组件、业务组件 |
| E2E | Playwright | 核心用户流程 |

```typescript
// store 单元测试示例
describe('useUserStore', () => {
  it('login 后应保存 token', async () => {
    const store = useUserStore()
    await store.login('admin', '123456')
    expect(store.token).toBeTruthy()
    expect(store.isLoggedIn).toBe(true)
  })
})
```

---

## 18. 开发工作流

1. 按[项目规则](../AGENTS.md)核对工作区。本机日常开发继续使用 `integration/local-development`，保留用户的预览进程和未提交改动。
2. 在根目录用 `python3 scripts/engineering_preflight.py --scope frontend` 检查环境。需要安装依赖时在前端目录运行 `pnpm install --frozen-lockfile`。
3. 使用合成数据和独立端口。按改动运行定向 Vitest、类型检查或 Playwright，浏览器用例通过 `MRR_E2E_PORT` 指定空闲测试端口，避开用户预览。
4. 自审差异和测试后按任务中文提交，授权后再按[贡献指南](../CONTRIBUTING.md)推送和创建 PR。

### 本地优先验证 Chrome

日常使用以 Chrome 为主。先按改动挑选最相关的 Vitest 或 Chromium 用例，串行运行。主机繁忙时仅保留必要检查，复用同一版已有的测试结果。Firefox 和 WebKit 留给明确的兼容问题或候选验证，现有 CI 和发布检查不变。

例如只检查导航分组的键盘操作，先确认 19612 空闲，再在前端目录运行以下命令。它只在独立 Mock 端口运行匹配标题的 Chromium 用例，使用一个工作进程。加上 `--list` 可先核对用例清单。

```sh
MRR_E2E_PORT=19612 MRR_E2E_REUSE_SERVER=false pnpm exec playwright test --project=chromium --workers=1 --no-deps e2e/navigation-keyboard.spec.ts -g "导航可以用 Tab 切换分组"
```

`--workers=1` 限制并行度。单独指定测试文件仍会执行 [warmup.setup.ts](e2e/warmup.setup.ts) 的多路由预热。当前 Mock 项目仅依赖这项预热，本地小范围检查可用 `--no-deps` 跳过它。若 Vite 冷启动触发“系统启动较慢”，保留首次失败记录，移除 `--no-deps` 后按相同范围复查。修改启动流程、路由预热、CI 或发布验收时保留完整依赖。

Playwright 自带的 Chromium 不能证明医院 Chrome 86、Windows 字体或 HIS 嵌入的兼容性。复测超时需保留首轮结果和原断言，记录重现步骤与单独复测结果。

### 本地逐页与筛选栏复核

需要跨页检查共享样式时，在前端目录使用已安装的 Playwright Chromium 和仓库合成认证。此矩阵使用三个工作进程，按场景键限定范围。只有需要全站证据时才运行以下完整示例。两条命令各自启动本地 Mock，要求空闲端口，不复用现有进程，也禁止使用日常预览端口 9138。脚本默认选用 19621 和经典配色。为每轮和每种矩阵指定新的绝对目录。

```sh
evidence=$(mktemp -d)
MRR_E2E_PORT=19621 MRR_UI_MATRIX_EVIDENCE="$evidence/pages" MRR_UI_MATRIX_PALETTES=mrr,gr8r node scripts/ui-page-matrix.mjs
MRR_E2E_PORT=19622 MRR_UI_MATRIX_EVIDENCE="$evidence/filters" MRR_UI_MATRIX_PALETTES=mrr,gr8r node scripts/ui-filter-matrix.mjs
```

- [场景清单](e2e/helpers/ui-page-catalog.ts)对应注册路径，含兼容跳转、匿名页、空结果和受限状态。新增入口同步补齐标题和跳转目标，运行 `pnpm exec vitest run src/router/ui-page-catalog.test.ts`。
- 逐页宽度为 1440、1100、760、390、375 和 320px，浅色使用卡片页头，深色使用简洁页头。还可设置 `MRR_UI_MATRIX_ROUTES=home,users` 选取指定场景。传场景键，禁止传 URL。空项、未知键和重复键会使命令失败。
- [筛选场景](e2e/helpers/ui-matrix-scenarios.ts)另含业务子页与导出数据集。宽度为 1920、1440、375 和 320px。使用本矩阵自己的场景键，例如 `MRR_UI_MATRIX_ROUTES=users,data-exchange-scan`。
- 查看退出码、测试摘要和 `matrix.json`，失败时保留已完成的测量供排查。逐条验证筛选栏截图和实测高度一致，允许上下边界取整差 2px。分段选项与输入提示对照实际文字与容器的宽度，识别不足 1px 引发的截断。截图用于人工核对，表格与页签可在内部滚动。禁止接入生产数据或上传现场截图。

### 独立候选跨浏览器矩阵

需要完整候选检查时，先确认端口空闲，再安装缺少的引擎并执行。

```sh
pnpm exec playwright install chromium firefox webkit
MRR_E2E_PORT=19613 CI=true pnpm exec playwright test --config=playwright.cross-browser.config.ts
```

也可指定 `--project=chromium-matrix`、`--project=firefox`、`--project=webkit`，或手动触发 frontend-mock 工作流并设置 `cross_browser=true`。工作流只运行 Firefox、WebKit 与共享预热，JUnit 和失败诊断在 GitHub 保留一天。三个引擎共用 [工作区入口](e2e/helpers/ui-page-catalog.ts)，当前 30 项，明暗两种模式，宽度 1440 和 390px。Firefox 和 WebKit 另运行[配置中列出的业务与交互用例](playwright.cross-browser.config.ts)。只用合成认证和 Mock 数据。默认不重试，禁止 focused tests。报告目录 `test-results-cross-browser` 和 `playwright-cross-browser-report` 不纳入源码。医院现场、真实旧版浏览器及生产数据另行验收。

## 19. 参考资源

| 文档 | 位置 |
|------|------|
| 设计语言 | `DESIGN.md` |
| 工程规范 (本文) | `ENGINEERING.md` |
| 组件库文档 | `src/ui/components/` 各组件 README |
| shadcn-vue | `https://www.shadcn-vue.com/` |
| Element Plus | `https://element-plus.org/` |
| UnoCSS | `https://unocss.dev/` |
| Vite | `https://vite.dev/` |
| 开发与审查 | [项目治理](../docs/engineering/ai-assisted-development-governance.md) |
