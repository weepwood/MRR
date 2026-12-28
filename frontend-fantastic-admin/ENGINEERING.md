# 前端工程规范

> 本文档定义 MRR 前端项目的编码规范、架构约定和最佳实践。
> 与 `DESIGN.md`（视觉设计语言）和 [项目规则](../AGENTS.md)配合使用。

---

## 1. 工具链

按 [package.json](package.json) 和[锁文件](pnpm-lock.yaml)确定版本。安装前可在仓库根运行 `python3 scripts/engineering_preflight.py --scope frontend`。

## 2. 项目结构

遵循 [ADR-0012](../docs/adr/0012-frontend-feature-boundaries.md)。跨页业务组件按文件导入，由页面负责装配。不要从其他页面私有目录借用实现。公共控件保留在 components 或 ui，业务模块不得互相导入或反向依赖页面、路由实现和布局。

在仓库根运行 `python3 scripts/check_architecture_boundaries.py`。检查覆盖相对路径、@/、字面量动态导入和转出。移除旧引用时同步缩减 [逐文件清单](../quality/frontend-page-imports.json)，不要用目录通配符放行。动态拼接和自动导入仍需代码审查。

目录以 [src](src/) 为准。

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

使用 Vue 3、TypeScript 和 `<script setup>`，块顺序与格式由 [ESLint](eslint.config.js) 检查。

### 命名规范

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

类型引用用 `import type`。组件输入和事件放在 `defineProps` 与 `defineEmits`，按当前模块的类型约定声明。

## 4. API 层规范

页面使用 [API 模块](src/api/modules/)，通过[统一客户端](src/api/index.ts)处理会话。错误类型判断可单独引入 `isAxiosError`。

### 响应约定

Axios 拦截器会尝试识别响应中的业务码（`code` / `status`），**仅在命中错误条件时** reject 或触发跳转；其余情况把 `response.data` 整体**原样返回，不做拆包**，返回类型为 `ApiResult<T>`。业务数据在 `res.data`，`meta.requestId` 等同级字段可直接读取。

- **`getRequest<T>`/`postRequest<T>`/`putRequest<T>`/`deleteRequest<T>`**：返回 `Promise<ApiResult<T>>`，调用方用 `res.data` 取业务数据
- **`api.get`/`api.post` (raw)**：用于 blob 二进制下载（`responseType: 'blob'`）。Blob 解析不出业务码，因未命中错误条件而原样返回；需要读取响应头时使用 `getRawRequest`（`src/api/raw-response.ts`）
- 命中 `code` 非 2xx、`status === 0`、401 或密码强制修改时，由拦截器统一 reject / 登出 / 跳转；`status === 1` 与 `UP/DOWN/WARNING/UNKNOWN` 状态串按原样放行。调用方只负责 `try/catch`

错误与 401 并发处理以[统一客户端](src/api/index.ts)、[重试判断](src/utils/request-retry.ts)和[接口测试](src/api/__tests__/)为准。自行展示业务错误时评估 `skipGlobalError`，避免重复提示。

## 5. Pinia Store 规范

沿用[组合式 Store](src/store/modules/)，同时访问多个 Store 时避免在初始化阶段相互取值。会话生命周期以[用户模块](src/store/modules/user.ts)为准。页面不要另存凭据或从缓存推断登录。

## 6. 路由规范

[路由表](src/router/routes.ts)显式注册前端路由，历史配置归一到 frontend。同步维护[守卫](src/router/guards.ts)、[菜单](src/store/modules/menu.ts)和[页面清单测试](src/router/ui-page-catalog.test.ts)。核对首次进入、重载和直接打开链接时的拒绝与跳转行为。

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

可见性用 [useAuth](src/utils/composables/useAuth.ts)，传入非空权限数组时 `auth` 检查任一，`authAll` 检查全部。空数组不会拒绝访问。核对[页面渲染](src/App.vue)、[权限继承](src/utils/permission.ts)和服务端实际授权。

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

只在跨组件或跨路由共享时使用 Store。

| 状态类型 | 存放位置 | 示例 |
|----------|----------|------|
| 组件内部 UI 状态 | 组件的 `ref` | 弹窗显隐、表单加载中 |
| 跨组件/路由共享 | Pinia Store | 用户信息、菜单 |
| 服务端数据 | API 模块 | 扫描记录、统计 |
| URL 参数 | `useRoute().query` | 分页页码、搜索条件 |

## 10. 表单验证规范

账号表单参照 [EditPasswordForm](src/components/AccountForm/EditPasswordForm.vue) 和 [toAccountSchema](src/components/AccountForm/account-schema.ts)。这个适配器只覆盖显式初值的扁平标量字段，详见[契约测试](src/components/AccountForm/account-schema.test.ts)。

## 11. 错误处理规范

错误提示参照[全局去重测试](src/api/__tests__/global-error-toast.test.ts)。破坏性操作通过 [actionDialog](src/ui/components/ActionDialog/index.ts) 确认，取消或关闭后不得继续请求。确认后若数据已变更，刷新并重新确认，不能自动重放旧决定。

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

区分页面状态复用与 HTTP 缓存。医疗影像和下载响应按[架构边界](../ARCHITECTURE.md)处理，不用放宽缓存策略换取计时改善。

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

按统一中文术语表达状态，组件库文案与业务提示分开维护。

## 15. 环境变量规范

构建参数按实际读取点核对。生产 modern polyfill 由 [Vite 插件](vite/plugins.ts)固定开启，环境文件中旧的同名开关不生效。用[兼容性检查](scripts/verify-chrome86-build.mjs)验证构建产物。

## 16. 提交规范

提交类型以 [commitlint 配置](.commitlintrc.js)为准，中文说明目的。

## 17. 测试策略

按[验证索引](../docs/README.md#按改动选择验证)选层级。状态竞争用可控时序，布局和原生事件在浏览器验证，真实接口交付在隔离联调验证。只有输入、失败条件、观察结果和运行环境都等价时，才合并重复断言。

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
