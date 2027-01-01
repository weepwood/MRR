# MRR 前端设计规范

本文是 MRR 管理端的视觉、交互、兼容与性能规范，配合 [工程规范](ENGINEERING.md) 和 [项目设计导航](../docs/design/README.md) 使用。旧 [Console 设计文档](CONSOLE-DESIGN.md) 只保留为兼容入口，不再定义数值。

- **事实来源**：数值以 [tokens.css](src/assets/styles/tokens.css)、主题文件和组件源码为准；本文写"用途、约束和原因"，不复制第二套数值。两者冲突时先核对源码与实际渲染，再修正本文或单独提变更。
- **状态说明**：本文同时包含"已实施规则"和"新增/改动页面的验收要求"。标注为"目标"或列在 [§8 迁移状态](#8-新旧页面统一) 中未完成的内容，不表示存量页面已经满足。
- **核对日期**：2026-11-22。本次修订的变更见文末[修订记录](#修订记录)。旧版英文章节锚点（`#layout`、`#components` 等）保留为兼容入口。

---

## 0. 速查：新增或改动页面必须满足的 12 条

1. 页面用 `MrrPageShell` + `MrrPageHeader` 组合，不再手写 `.page-shell` / `.page-header`（[§3](#3-布局)；业务页面已全部迁移）。
2. 列表用 `MrrDataTablePanel` + `MrrFilterBar embedded`；主行只放高频条件，其余收进 `advanced` 折叠槽；下拉、日期等**选中后占位文字会消失**的控件必须有常驻标签，同一筛选栏内标签位置只选一种（[§4.3](#43-筛选栏)）。
3. 卡片左右留白统一走 `--mrr-card-inset`，块间距走 `--mrr-page-gap`，不写 15/18/26px 这类网格外数值（[§2.5](#25-间距与卡片留白)）。
4. 颜色、阴影、圆角、层级、字号只引用令牌；页面里不出现裸十六进制色与 `z-index: 9999`（[§2](#2-设计令牌)；例外登记见 [§2.2.1](#221-内联样式与裸色值例外)）。
5. 过渡与动画只引用 `--mrr-motion-*` 与 `--mrr-ease-*`，只过渡 transform / opacity / 颜色类属性，不写 `transition: all`（[§2.9](#29-动效)）。
6. 装饰性位移、缩放写成 `transform: var(--mrr-motion-decor, <原值>)`；承载状态的变换不套变量（[§2.9](#29-动效)）。
7. 悬停、选中、焦点三种状态视觉上可区分；外环（3px 光晕）只属于选中态，焦点只用 `outline`（[§5.2](#52-悬停选中与焦点)）。
8. 空态、加载、失败用 `AppEmpty` / `AppLoading` / `AppError`，失败不伪装成空结果（[§5.1](#51-交互状态契约)）。
9. 复制用 `copyText()`，轮询用 `useVisibleInterval()`，不在页面再写一份（[§7](#7-性能)）。
10. Chrome 86 下核心表面、焦点、状态信号必须仍可辨认；不使用 `:has()`、`:is()`、容器查询作为唯一实现（[§6.1](#61-浏览器基线chrome-86)）。
11. 所有可点击元素可用键盘到达并有可访问名称；`div @click` 改为 `button` 或补 `role` + `tabindex` + 键盘事件（[§5.3](#53-键盘与可访问性)）。
12. 在明暗主题、暖色调色板、动效关闭、1440 / 1100 / 760 / 390px 四档宽度下自查一遍（[§10](#10-验证与维护)）。

---

<a id="overview"></a>

## 1. 设计原则

MRR 服务于医院内网的病案查询、影像调阅、数据管理和运维。界面首先让操作者辨认**当前对象、筛选条件、数据状态与可执行操作**。

- **工具而非展示**：中性工作区、主色操作、细边框实色表面、紧凑控件。不套用营销页的巨型标题、宣传卡片、渐变光斑或 CTA 布局。
- **状态由静态通道承载**：形状、文字、颜色、图标、位置。动效只表达"状态在变化"；关闭动效后截图仍能判断状态。
- **一致优先于局部最优**：同一角色只有一种实现。新页面复用共享组件；旧页面按 [§8](#8-新旧页面统一) 逐页迁移，不做全站机械替换。
- **降级可用**：Chrome 86、内网 HTTP、强制颜色模式下可以少装饰，不能少功能、少状态。
- **不泄露**：病案号、姓名、身份证、Token、内部路径不进入截图、日志、Issue、PR 或 Artifact；验证只用合成数据。

---

<a id="colors"></a>

## 2. 设计令牌

### 2.1 令牌来源与依赖

```
tokens.css（语义令牌，唯一数值源）
 ├─ themes/index.ts          shadcn HSL 首帧默认值（亮 / 暗）
 ├─ utils/theme-color.ts     运行时按用户主色推导 --color-primary / --primary / --el-color-primary-*
 ├─ utils/theme-palette.ts   暖色调色板（gr8r）整套覆盖，挂在 html[data-mrr-palette]
 ├─ browser-compatibility.css  Chrome 86 的 @supports not 变量级回退
 └─ element-plus-overrides.css  Element Plus 桥接（按需样式晚注入，选择器前置 body 提权）
```

- `tokens.css` 到 shadcn 变量是 1:1 桥接，不在桥接层二次取色，否则改主题不生效。
- 主色色阶只从一个十六进制输入推导（[theme-color.ts](src/utils/theme-color.ts)），在 OKLab/OKLCH 中混合。亮色下 `hover/active/deep` 依次压暗、`light-3..9` 向白混合；暗色下反过来，`light-3..9` 向经典深色卡面近似色 `#252C37` 混合。**切换明暗必须重新推导**。
- 经典深色页面、卡片、浮层的 HSL 明度依次为 14%、18%、21%。暖色深色对应 #252421、#2E2D2A、#363531。展厅局部预览保持相同层次。小字使用 `--mrr-tone-primary-ink`，深色表单错误使用 `--mrr-destructive`，在对应表面上保持至少 4.5:1。
- 预设主色同时满足：白字对比度 ≥ 4.5，OKLCH 亮度 0.52–0.60，两两 OKLab 色差 ≥ 0.12。
- `themes/index.ts` 的 `--primary` / `--ring` 是 JS 接管前的首帧值，必须与默认主色 `#2563EB` 一致（亮暗相同），否则首帧会闪色相。
- 新增令牌时：若可能被 Chrome 86 回退分支引用（如 `--mrr-border-strong`、导航色），必须写静态色值，不能写 `color-mix()`。`token-references.test.ts` 会拦截未定义的 `var(--mrr-*)`。

### 2.2 颜色与语义

| 语义 | 令牌 | 约束 |
| --- | --- | --- |
| 主操作与链接 | `--mrr-primary` / `--color-primary` | 默认 `#2563EB`，允许用户设置；页面不写死品牌色 |
| 工作区 / 卡面 / 浮层 | `--mrr-workspace-bg` / `--mrr-card` / `--mrr-popover` | 见 [§2.3](#23-表面层级) 的亮度递增约束 |
| 正文 / 次要文字 | `--mrr-foreground` / `--mrr-muted-foreground` | 次要文字在卡面和工作区上都需 ≥ 4.5:1 |
| 边界与分隔 | `--mrr-border` / `--mrr-border-strong` / `--mrr-shell-divider` | 强描边为静态色值，供回退分支引用 |
| 焦点 | `--mrr-ring` | 只用于 `outline`，见 [§5.2](#52-悬停选中与焦点) |
| 危险与语义状态 | `--mrr-destructive`、`--mrr-tone-*`、Element Plus 语义色 | 状态同时给出文字或图标；不改变既有业务配色含义 |
| 导航 | `--mrr-navigation-*`、`--mrr-navigation-rail-*` | 主导航窄栏自带灰底，悬停用 `rail-hover`（比底色深一档） |

**对比度基线（默认主题，实测）**

| 组合 | 亮色 | 暗色 |
| --- | --- | --- |
| 次要文字 / 卡面 | 5.34:1（`215.4 19% 44%`） | 7.8:1 |
| 次要文字 / 工作区 | 4.87:1 | — |
| 表单错误文字 `--destructive` / 卡面 | 4.75:1（`#D13C3C`） | 5.7:1（`0 80% 68%`） |
| 白字 / 主色按钮 | 5.17:1 | 5.17:1 |
| 占位符 / 顶栏提示 / 字数计数 / 提示条说明（一律 muted，不叠透明度） | ≥ 4.87:1 | ≥ 7.8:1 |
| 徽标类文字（如首页「置顶」） | 用前景色，不把主色字压在主色淡底上 | 同左 |
| 白字 / 兼容拦截浮层 `#c2410c`（hover `#9a3412`） | 5.18:1（7.31:1） | 静态浮层，无明暗 |

单页测量不能证明全站达标；新增配色需按同样方法复核明暗两套。业务配色复用语义色，不用随机色映射科室、分类或状态。基线组合由 [contrast-baseline.test.ts](src/assets/styles/contrast-baseline.test.ts) 锁定：占位符与提示文字不得在 muted 之上叠加透明度（muted × 0.78 在输入框上实测 1.8:1），顶栏图标按钮必须有可访问名称。

### 2.2.1 内联样式与裸色值例外

静态样式里的十六进制色值必须改用语义令牌；以下例外为有意保留，新增前先确认无法用令牌表达，并在本表登记：

| 位置 | 内容 | 保留原因 |
| --- | --- | --- |
| `@supports (color: color-mix(...))` 能力探测 | `#000` / `#fff` 作为语法占位 | 仅探测浏览器是否支持 `color-mix()`，不参与实际配色 |
| `views/statistics/archive/components/print/PrintImageCompare.vue`、`PrintStudio.vue` | 纸白、对比标签白字与半透明深色底、Canvas `fillStyle` | 打印与图像对比需要与主题无关的固定颜色，保证纸面与屏幕输出一致 |
| `views/ui-components/components/FeedbackExamples.vue` | 5 个演示色块 | 组件展厅的玻璃拟态示例，颜色本身是展示内容 |
| `views/ui-components/components/LocalThemePreview.vue` | 暗 / 亮分段轨道预览色 | 主题预览需要展示固定基准色，不随当前主题变化 |

内联 `:style` 仅用于运行时计算的几何、尺寸、进度或图表参数（如缩放位移、骨架序号、热力图色阶、预览页宽高）；静态样式写在 `<style scoped>` 中，不用内联样式覆盖设计令牌。当前绑定集中在影像阅读器（`views/statistics/archive`）、图表与布局壳层。

### 2.3 表面层级

| 表面 | 亮色 | 暗色 | 用途 |
| --- | --- | --- | --- |
| 工作区 | `#F1F5F9` | `#11141D` | 主内容区底，卡片坐在它上面 |
| 页面底 | `#F8FAFC` | 同工作区 | 导航、顶栏、标签栏 |
| 卡面 | `#FFFFFF` | `#181C26` | 页头、分区卡、指标卡、表格容器 |
| 浮层 | 同卡面 | `#1C212C` | 菜单、下拉、抽屉、对话框 |

三条约束（[surfaces.test.ts](src/assets/styles/surfaces.test.ts) 锁定）：**亮度只能递增**（页面底 ≤ 卡面 ≤ 浮层）；**卡面比工作区至少高 2 个亮度百分点**；**桥接 1:1**。亮色浮层与卡面同色，靠阴影与描边分层。

表面使用**实色**：页头、页头图标、指标卡、卡头不叠加渐变或网格底纹。低色深显示器和投屏上，3% 的渐变会出现色带，而且语义已经由图标与数值色承担。[glass-surface.css](src/assets/styles/components/glass-surface.css) 的模糊效果仅限既有入口（全屏看图），不扩展到业务表面。

<a id="typography"></a>

### 2.4 字体与字号

正文字体栈：`Inter, "HarmonyOS Sans SC", -apple-system, BlinkMacSystemFont, "Segoe UI", "Microsoft YaHei", sans-serif`。等宽统一用 `--mrr-font-mono`。它显式点名 Consolas，并在其后排中文字体；Windows 上通用 `monospace` 会落到新宋体。**页面不再手写等宽字体栈。**

字体从本地 `/fonts/` 加载，按 `unicode-range` 分两层：

- **界面子集**（约 130KB/字重）：覆盖界面常用字。`index.html` 预加载常规与中粗两档，避免首屏字体到达后整体重排。
- **完整字库**（约 4.3MB/字重）：只在出现子集外字符（如生僻姓名）时懒加载。后续可按 Google Fonts 方式切成约 100 个 unicode-range 分片，降低内网首次加载量（[§7](#7-性能) 待办）。

不引入外部字体 CDN。

| 层级 | 令牌 | 当前值 | 来源 |
| --- | --- | --- | --- |
| 页面标题 | `--mrr-font-size-title-compact` | 22px，600 | [page-header.css](src/assets/styles/components/page-header.css) |
| 页头说明 | `--mrr-font-size-sm` | 13px | 同上 |
| 分区标题 | `--mrr-font-size-lg` | 16px，650 | [MrrSectionCard](src/components/MrrSectionCard/index.vue) |
| 正文 / 表格 | `--mrr-font-size-md` / `-sm` | 14px / 13px | base.css、Element Plus 桥接 |
| 标签、说明、表头 | `--mrr-font-size-xs` | 12px | metric-card.css 等 |
| 指标主值 | `--mrr-font-size-metric` | 26px，600，等宽数字 | [metric-card.css](src/assets/styles/components/metric-card.css) |
| 对话框标题 | `--mrr-font-size-lg` | 16px，650 | [element-plus-overrides.css](src/assets/styles/element-plus-overrides.css) |
| 表头 | `--mrr-font-size-xs` | 12px，600，表格整体等宽数字 | 同上 |

新样式从字号令牌取值；存量页面随迁移逐步替换。说明文字围绕数据口径、时间范围或操作方法；关键提示不能只靠省略号截断。

**正文最小档是 12px（`--mrr-font-size-xs`）。** 已收口的文件由 [type-scale.test.ts](src/assets/styles/type-scale.test.ts) 锁定，收口一处就把文件加进清单。以下位置有意保留更小字号，不视为违规：登录页「客户端环境」浮层内的两列字段与品牌区徽标（登录外壳有像素级 E2E 约束）、计数徽标（菜单错误数、开发者模式、输入位数、类型计数、隐藏组件数）、缩略图遮罩上的页码与类型、系统设置里的登录页微缩预览、公共状态页分钟热力图的小时刻度。

### 2.5 间距与卡片留白

- 间距令牌按 4px 递进：`--mrr-space-1/2/3/4/5/6/8` = 4/8/12/16/20/24/32px。
- **块间距**：页面内纵向块之间用 `--mrr-page-gap`（16px）。由 `MrrPageShell` 或全局 `.page-shell` 提供，页面不再各写 16/18/20px。
- **卡片留白**：`--mrr-card-inset`（20px）/ `--mrr-card-inset-compact`（12px，≤760px）。页头卡、分区卡、表格面板（筛选区、工具条、表体、分页）、筛选栏、指标卡、旧页 `el-card` 共用这一条左右留白，纵向堆叠时标题、字段、表格外沿、分页落在**同一条竖线**上。
- **工作区留白**：`clamp(16px, 2vw, 24px)`，≤760px 为 16px。
- **允许保留的非网格值**（不要"顺手"改成令牌）：
  - **描边补偿**：输入框、选择器、文本域、分页尺寸选择的 `11px` / `9px` 横向内边距加上 1px 描边，正好让文字落在 12 / 10px 竖线上。
  - **由高度令牌决定的密度**：表格单元格 `padding-block: 6 / 7px`（行高由 `--mrr-table-header-height` 等决定）、次侧栏菜单项纵向 `6px`（配合 `min-height: 34px`；改成 8px 每项会高 4px）。
  - **文字级微距**：标签到控件（`el-form-item__label`、筛选栏网格标签 6px）、标题到说明（页头说明 8px、指标卡说明 6px）、分组眉题、状态点与文字基线对齐。
  - **按钮图标间距 6px**：由 Element Plus 公共按钮样式统一定义。
  - **功能性预留**：标签页关闭按钮的 `margin-right: 26px`（给绝对定位的关闭图标让位）。
  - **主题与受测区域**：暖色调色板 `warm-flat.css` 的密度值；登录页与登录表单、档案袋搜索栏的号码输入区（有逐帧 / 截断 E2E 约束）。

<a id="shapes"></a>

### 2.6 圆角与曲线

全局圆角只有一个来源 `--radius`，默认 0.75rem（12px，[settings.default.ts](src/settings.default.ts)），`tokens.css` 的回退值与之相同。

| 令牌 | 12px 基准时 | 用途 |
| --- | --- | --- |
| `--mrr-radius-sm` | 6px | 微型控件、普通状态标签 |
| `--mrr-radius-md` / `--mrr-control-radius` | 8px | 控件、菜单项、表格容器 |
| `--mrr-radius-lg` | 10px | 小型内嵌容器、页头图标 |
| `--mrr-radius-card` / `-dialog` | 12px | 页面级表面、对话框 |
| `--mrr-radius-xl` / `-2xl` | 14px / 18px | 内层分组 / 全页外壳 |
| `--mrr-radius-pill` | 999px | 胶囊与圆头按钮 |

实际公式与上下限见 tokens.css，不复制成新常量。

圆角嵌套、图标底座比例、内缩间距与视觉验收的专项候选见[圆角与嵌套几何设计规范](../docs/design/radius-geometry-standard.md)。该方案复用现有令牌；共享卡片与分段控件已实施，紧密嵌套按真实内缩派生内圆角，普通菜单按内缩与描边派生行圆角；独立图标底座保留语义圆角。详见专项实施记录。

**G2 连续圆角**（`app.radiusShape = squircle`，`corner-shape: squircle`）只改圆角内侧曲率，不改大小，Chrome/Edge 139+ 之外自动降级为圆弧。它只适用于圆角矩形。开关、滑块、正圆、胶囊，以及由正圆零件组成的复合控件，通过 `--mrr-corner: round` 连同子树退出。新增同类元素沿用 `*-dot` / `*avatar*` / `*swatch` / `*spinner` / `*-marker` 命名，或加 `data-corner="round"`。开关使用唯一 `.el-switch`，迁移期间滑块 `.el-slider/.fa-slider` 均需登记。详见 [corner-shape.css](src/assets/styles/components/corner-shape.css)。

<a id="elevation--depth"></a>

### 2.7 阴影

只用 `--mrr-shadow-xs/sm/md/lg` 与 `--mrr-shadow-dialog`，不在页面叠加新的阴影系统。只读卡片保持静止；可点击卡片悬停时可升一档阴影并描边加深，不靠位移暗示可点。

### 2.8 层级（z-index）

| 令牌 | 值 | 用途 |
| --- | --- | --- |
| `--mrr-z-sticky` | 1000 | 吸顶块、页内浮动工具条 |
| `--mrr-z-sidebar-mask` / `--mrr-z-sidebar` | 1009 / 1010 | 移动端侧栏遮罩 / 侧栏 |
| `--mrr-z-blocking` | 1900 | 页内阻断遮罩（下载、导出进度） |
| `--mrr-z-header` | 2000 | 顶部导航 |
| （Element Plus / Fa 弹层） | 2000 起递增 | 对话框、抽屉、消息、下拉 |
| `--mrr-z-progress` | 3000 | 路由进度条 |
| `--mrr-z-viewer` | 3000 | 全屏影像查看器；档案袋预览工具条 `+1`、工具条内下拉 `+2` |
| `--mrr-z-ocr-drawer` | 3100 | 档案袋 OCR 抽屉基座 |
| `--mrr-z-action-dialog` | 3200 | `ActionDialog` 确认 / 输入弹窗，须压住沉浸层 |
| `--mrr-z-message` | 3300 | `ElMessage` 提示条，须压住确认弹窗与全屏影像 |
| `--mrr-z-overlay-top` / `--mrr-z-watermark` | 4000 | 全屏看图说明条、跟随鼠标的图表提示 / 档案水印（`pointer-events: none`） |

阻断遮罩必须**低于**弹层基准，否则遮罩期间弹出的失败消息或确认框会被盖住（曾经的 `z-index: 9999` 就是这个问题）。

- **CSS** 只写 `var(--mrr-z-*)` 或 `calc(var(--mrr-z-*) + n)`。档案袋局部叠放（2010 / 2020 / 3001 / 3002）已改为相对值，数值不变。
- **必须传数字**的地方（Element Plus 的 `z-index` prop、`ElConfigProvider`、行内样式、命令式节点）用 [constants/z-index.ts](src/constants/z-index.ts) 的 `Z_INDEX`，不写裸数字；[z-index.test.ts](src/constants/__tests__/z-index.test.ts) 保证它与 `tokens.css` 逐项一致。
- 组件内部、只在自身层叠上下文里生效的小值（0–20，如缩略图角标、工具条叠放）可以保留字面量。Fa* 弹层组件默认值 2000 即弹层基准，不另设令牌。

<a id="动效边界"></a>

### 2.9 动效

时长按**语义**分档，曲线区分进出：

| 令牌 | 值 | 用途 |
| --- | --- | --- |
| `--mrr-motion-press` | 100ms | 仅几何属性：按压、悬停位移 |
| `--mrr-motion-feedback` | 120ms | 颜色、透明度、边框、阴影；颜色类不得更短 |
| `--mrr-motion-move` | 180ms | 位移、展开收起、内容入场、重排、**离场** |
| `--mrr-motion-overlay` | 220ms | 浮层入场（抽屉、对话框、菜单、移动端侧栏），上限 |
| `--mrr-motion-loop` / `-loop-soft` | 1s / 1.5s | spinner / shimmer |
| `--mrr-motion-stagger` | 30ms | 兄弟元素依次入场的间隔（页面区块、骨架行），最多叠 3 档 |
| `--mrr-motion-attention` | 900ms | 数据已更新的提示淡出（指标数值），只表达「刚变过」 |
| `--mrr-ease-out` | `cubic-bezier(0.22, 1, 0.36, 1)` | 入场、状态变化 |
| `--mrr-ease-switch` | `cubic-bezier(0.32, 0, 0.24, 1)` | 同一区域内的双向切换，缓起、加速、减速落位，避免越过目标再回弹 |
| `--mrr-ease-in` | `cubic-bezier(0.55, 0, 0.75, 0.2)` | 离场、收起 |

**双向切换**共用 `--mrr-ease-switch`。分段底板、页签、开关、侧栏宽度与主内容偏移、档案袋编号及影像工具栏用 move（180ms）。菜单分支与箭头、移动侧栏、明暗主题和登录与注册的整屏或大范围切换用 overlay（220ms）。普通悬停与文字颜色反馈保留 feedback（120ms）。导航旧标记即时隐藏，仅展开新标记。登录表单与底板同步，双侧 24px 柔边仅在横移时显示，紧凑控件保持文字清晰。

脚本驱动的切换用 [switchTiming](src/utils/motion-preference.ts) 读取元素的时长与曲线。关闭动效、系统减少动态效果或缺少所需动画 API 时直接应用最终状态。

**进出不对称**：入场用 overlay（或 move）+ ease-out，离场用 move + ease-in，比入场短一档。Element Plus 的 `--el-transition-duration` 已映射到 overlay，`-fast` 映射到 feedback，与自研抽屉同节奏。UnoCSS 过渡类用 [uno.config.ts](uno.config.ts) 里的令牌别名：`duration-mrr-press / -feedback / -move / -overlay`、`ease-mrr-out / -in`，直接读 `tokens.css`；`transition`、`transition-colors` 等工具类的默认时长与曲线也已指向 feedback + ease-out。`<Transition>` 的 `enterActiveClass` / `leaveActiveClass` 不写 `duration-300`、`ease-in-out` 这类字面量，也不用 `transition-all`。presetAnimations 的 `animate-duration-*` 仍读不到变量，用到时数值须与令牌一致。

**字面量**：样式里的 `transition` / `animation` 只写 `var(--mrr-motion-*)` 与 `var(--mrr-ease-*)`；`linear`、无限循环的 `ease-in-out`、关闭信号（0 与 ≤1ms）放行，其余例外登记在 motion.test.ts 的白名单并写明理由。

**布局属性过渡的唯一例外：应用壳层侧栏收起 / 展开。** 其余地方只过渡 `transform`、`opacity` 与颜色类属性；壳层侧栏允许对 `width`（侧栏容器、次侧栏、顶部固定块）、`margin-left`（主内容区）、`inset-inline-start`（次侧栏）、`top` / `padding-top`（顶栏显隐）做 move 档过渡。原因：
- 主内容区的可用宽度确实改变，页面必须按新宽度重排，`transform` 只能移动画面，替代不了这次重排；
- 标签栏 / 工具栏（`FaSmartFixedBlock`）与页面里的 `position: fixed` 浮层（档案袋设置与工具条、影像查询遮罩、热力图提示、存储浏览器最大化）都位于主内容区之内，给主内容区加 `transform` 会让它们在动画期间改为相对主内容区定位而跳位；
- 代价有界：约 180ms、十来次布局；图表尺寸跟随有 80ms 防抖，不会逐帧重绘。
关闭动效（`data-motion="off"`）与系统「减少动效」已由 motion.css 全局清零过渡，这里不另做处理。新增壳层元素若需随侧栏同步，沿用同一 move 档与 `--mrr-ease-switch`，不要引入第二种节奏。

**三条边界**（[motion.test.ts](src/assets/styles/motion.test.ts) 扫全仓）：

1. **状态只由静态通道承载**。`reduced` 与 `off` 的区别是"先降级装饰、状态保留到最后"。
2. **关闭动效只清 `transition` 与 `animation-duration`，禁止写全局 `transform: none`**。装饰性位移写成 `transform: var(--mrr-motion-decor, <原值>)`；成形或承载状态的变换（展开箭头的 `rotate(±45deg)`、"已切换"的 `rotate(180deg)`、叠层纸的错位）原样保留。判断口径：清零后截图还能不能读出当前状态。
3. **焦点用 `outline`，投影用 `box-shadow`，两者不兼任**。

**交互语义规则**

| 场景 | 应该 | 不应该 |
| --- | --- | --- |
| 选中确认 | 颜色、描边、字重过渡 | 0.96→1.02→1 弹跳，或超过最终尺寸的缩放 |
| 列表增删（标签页、小组件） | 宽度收拢 / FLIP 位移，方向与排列方向一致 | 离场设 `position: absolute` 跳位，或横向列表用纵向位移 |
| 遮罩 + 抽屉 | 同节奏淡出，`visibility` 延迟到淡出结束 | 遮罩 `visibility` 立即切换导致瞬间消失 |
| 层级导航（面包屑） | 只让新增层级轻量淡入 | key 带 index 导致整条重播 |
| 影像悬停 | 卡片描边与阴影反馈 | 缩放影像本身（文字重采样会发虚） |
| 吸顶隐藏 | 带方向阈值（≥6px） | 1–2px 惯性抖动也触发显隐 |
| 反馈性动画 | 点击后 ≤100ms 开始，总长 ≤ 350ms | 先等 300ms 再出效果 |

**共享组件内置的状态动效**（页面不需要再写）：

- `MrrPageShell` 的直接子区块入场：原位提亮（初始透明度 0.56），stagger 最多延迟 60ms，`fill-mode: backwards`，全程不改变 fixed 定位基准；含独立入场的容器用 `mrr-page-enter-skip` 避免双播；KeepAlive 重新激活时自动重播；嵌套壳层只播外层。
- `MrrStatusTag` 的「进行中」光圈：识别为运行中 / 处理中的状态自动开启（显式 `tone` 时用 `live` 控制）；状态仍由文字与语义色表达，强制颜色模式下隐藏。
- `MrrMetricCard` 的数值更新提示：首屏不播，`value` 变化后主色浅底从数字背后淡出一次。
- `MrrFilterBar` 的高级筛选展开 / 收起：临界阻尼弹簧（ω = 27）驱动高度，开合约 200ms，残余不足 1px 直接归位；面板的行间距与分区内边距都放在被裁剪的内容里，折叠完成切 `display: none` 不会因为丢掉一行 flex gap 而突跳。
- `AppLoading` 骨架：表头行 + 行 / 卡依次淡入，尺寸取 `--mrr-table-header-height` / `--mrr-table-row-height`，结果到达时不跳版。

动效默认开启，由设置写入 `data-motion`，`index.html` 首帧按本地缓存预置。系统 `prefers-reduced-motion` 缩短 CSS 动效；JS 空间动效（登录、主题切换、`scrollTo` / `scrollIntoView` 平滑滚动、WAAPI）必须先调用 `isMotionEnabled()`。关闭路径保留 1ms 的动画结束信号，以完成浮层生命周期。路由加载沿用顶部 2px 进度条，延迟 200ms 显示；主内容不做离场过渡。

---

<a id="layout"></a>

## 3. 布局

### 3.1 应用壳层

主侧栏 72px，次侧栏 232px（收起 64px），顶栏 / 标签栏 / 工具栏使用 `--g-*` 布局变量（[tokens.css](src/assets/styles/tokens.css)、[layouts/index.vue](src/layouts/index.vue)）。不同导航模式可以隐藏或组合侧栏。启用移动适配时，宽度 < 1024px 进入 mobile 模式。页面另有 1100 / 760 / 640 / 600px 局部断点，共享组件统一在 **760px** 收窄留白。

应用壳层提供唯一的 `main` 和首个键盘入口“跳至主内容”。跳转只移动焦点，不改地址。独立页自己提供主区域，嵌入工作区的页面沿用外层主区域。就绪状态只有一个可见的一级标题。移动侧栏打开后，点击与键盘操作都可以接续导航，Tab 在可见菜单内循环，关闭后恢复焦点。侧栏只释放自己取得的滚动锁。

### 3.2 页面壳层与有效宽度

| 宽度模式 | 最大宽度 | 场景 |
| --- | --- | --- |
| `fluid`（默认） | 2160px | 列表、统计、监控 |
| `standard` | 1440px | 详情、双栏 |
| `narrow` | 1120px | 独立表单（不用于后台业务页头） |

`MrrPageShell` 负责单列可收缩网格与块间距，所有业务页面共用，切换页面时内容宽度与节奏不跳变。布局按扣除侧栏、留白、滚动条后的实际宽度自适应，不按窗口宽度假设列数。嵌套使用时（如监控聚合页的外层壳 + 内嵌监控页）两层宽度上限相同，不会产生双重收窄。

工作区最小高度扣除页头、工具栏和标签栏各一次。短页不产生空滚动。超宽屏在侧栏之外居中，统计明细最多显示六列，展开的角色明细、长趋势和慢接口排行保留整行。监控、运维、导入和帮助页按实际可用空间并排呈现相关信息。收窄时沿原阅读顺序回到单列或双列，保持输入、选中项和焦点。

四项指标使用 `.mrr-metric-grid--four`。常规宽度按工作区可容纳的成对列数排列。适合窄屏的短指标组加 `.mrr-metric-grid--mobile-compact`，在 321 至 600px 排两列，320px 及以下单列。日期区间允许分行，保留完整日期。

### 3.3 页头

`MrrPageHeader` 统一渲染标题、说明、眉题和图标。`app.pageTitleStyle` 默认使用 card，支持两种模式。

- **card**：实色细边框卡片，按内容自然撑开，隐藏英文 eyebrow，说明 13px。
- **plain**：标题位于内容层级，显示 eyebrow，底部留白只有 4px，与下一块的距离交给壳层间距。

**唯一尺寸**：所有后台业务页使用 22px / 600 标题、13px 说明、8px 标题说明间距、32px 可选图标。card 模式上下 16px（≤760px 为12px），左右使用公共卡片 inset；取消固定最小高度及 size 参数。plain 保留无卡面和可选英文眉题，字号与 card 相同。业务页壳层统一 fluid（2160px 上限），设置和帮助页同样使用 MrrPageShell；内部可按内容另设宽度。状态、长说明或操作换行允许自然增高，不裁切。禁止页面单独覆盖页头几何。

页面标题使用 `<h1>`。辅助信息放 `#meta`，提示图标放 `#badge`，工作区切换放 `#workspace`，当前任务操作放 `#actions`。760px 及以下先展示工作区切换，再读标题和说明，最后展示可用操作。空插槽不留一行。页头图标采用实色浅底，避免渐变。版式统一维护在 [页头样式](src/assets/styles/components/page-header.css)，页面只处理业务内容。

`MrrSegmentedTabs` 使用原生横向滚动。边缘提示反映实际可滚方向，切换选中项后将它移入可见范围。没有切换选中项时，尺寸通知应保留用户正在浏览的位置。

分页条数和自动补全控件需要有可读名称。同一页多张表时标明表的用途。Element Plus 未透传到组合框时，复用 [控件名称指令](src/ui/provider/control-labels.ts)，保留组件自身已有名称。

### 3.4 页面蓝图

| 页面类型 | 信息顺序与组合 | 设计时必须确认 |
| --- | --- | --- |
| 查询列表 | 页头 → 可选摘要 → `MrrDataTablePanel`（filters / toolbar / 结果 / pagination）；参考 [用户管理](src/views/users/index.vue) | 条件何时提交、结果对应哪次条件、选择和分页何时失效、操作是否符合授权 |
| 游标大表 | 领域查询入口 + 当前批次 + 前后翻批；参考 [扫描记录](src/views/records/index.vue) | 不改成依赖全量总数的页码分页，不把本批数量当全库总数 |
| 分析与监控 | 页头 / 时间范围 → 有口径的摘要 → 图表 → 明细；参考 [扫描统计](src/views/statistics/index.vue) | 指标的范围、单位、分母、更新状态与失败语义；图表与数据同一筛选条件 |
| 关系工作台 / 详情 | 查询上下文 → 摘要与关联列表 → 当前对象详情；参考 [数据关系](src/views/data-relations/index.vue) | 切换对象时哪部分更新、旧预览如何失效；窄屏不丢失对象身份 |
| 配置表单 | 分组导航 → 当前值与说明 → 编辑 / 校验 → 提交结果；参考 [系统设置](src/views/settings/index.vue) | 生效范围、配置来源、未保存状态、失败后的值 |
| 影像档案袋 | 病案确认 → 分类与选页 → 缩略 / 主预览 → 按权限操作；参考 [档案袋](src/views/statistics/archive.vue) | 当前病案与页序、来源失败、选择范围、生成 / 下载状态与资源预算 |

病案号、上架号按原字符串呈现，保留前导零，不加千分位。窄屏重排先定义"识别对象 → 判断状态 → 执行操作"的阅读顺序。

**系统设置**沿用共享页头，标题层级与业务页对齐：页面 `h1`（22px）→ 分区 `h2`（16px / 650，40px 图标容器）→ 分组卡标题（14px / 650，与 `MrrSectionCard` 同档）→ 设置项标题（13px / 600）→ 说明（12px）。分组卡圆角用 `--mrr-radius-card`、内边距 `--mrr-card-inset`；分组标题样式只在 [UnifiedSettingsPage](src/views/settings/components/UnifiedSettingsPage.vue) 定义一次，各分区不再各写一份。左侧目录只显示图标和分类名；右侧逐组卡片自然滚动。保存入口与同步状态同处分区页头，随内容自然滚动，不悬浮遮挡表单。分区按实际面板宽度收纳操作；文档入口在宽面板按说明、地址、测试访问排列，窄面板顺序堆叠。目录规则与 OCR 规则独立保存，不与系统设置混用。服务器设置命令顺序为"重新加载 → 恢复默认 → 保存设置"。恢复默认和放弃修改只影响本组草稿，跨组恢复在更多菜单中单独确认。保存前列出全部受影响分区的差异，冲突时并列展示原值、服务器值和草稿。离开时如有未保存修改，提示"保存并离开 / 放弃修改 / 取消"。界面外观与顶部抽屉共用分组标签页；全站外观同步只推送白名单键，内容未变化时不重复写服务端。

### 3.5 换行、滚动与窄屏

- 页头文案、操作组、分区标题允许换行；用 `min-width: 0` 与 `minmax(0, 1fr)` 让内容可收缩，不靠裁切隐藏操作。
- 表格在自身区域横向滚动，页面主体不被表格撑开。
- 分页在窄屏分别安排总数 / 条数、页码导航与跳页；前后翻页与页码同组。
- 显式 `gap` 的操作组不叠加按钮左边距（`.el-button + .el-button { margin-left: 0 }`）。
- 日期弹层复用 [picker-options.ts](src/ui/provider/picker-options.ts)；抽屉与日期范围按实际容器约束宽度。

---

<a id="components"></a>

## 4. 组件

### 4.1 组件职责

| 组件 / 工具 | 职责 |
| --- | --- |
| [MrrPageShell](src/components/MrrPageShell/index.vue) / [MrrPageHeader](src/components/MrrPageHeader/index.vue) | 页面壳层与页头；见 [§3](#3-布局) |
| [MrrSectionCard](src/components/MrrSectionCard/index.vue) | 分区标题、说明、操作区与 bodyPadding；卡头浅底分隔 |
| [MrrDataTablePanel](src/components/MrrDataTablePanel/index.vue) | filters / toolbar / content / pagination；`count` 只在服务端给出可信总数时传；`loading` 显示刷新进度条，`result-key` 让新结果逐行淡入（见 §5.1） |
| [MrrFilterBar](src/components/MrrFilterBar/index.vue) | 筛选字段与 actions；`embedded` / `labelled` / `layout="grid"` |
| [MrrMetricCard](src/components/MrrMetricCard/index.vue) | label / value / note / icon / tone / valueTone / compactValue / extra |
| [MrrTableActions](src/components/MrrTableActions/index.vue) | 行内 / 更多操作；规则见 [TABLE_ACTIONS.md](TABLE_ACTIONS.md) |
| [MrrStatusTag](src/components/MrrStatusTag/index.vue) | 只读业务状态（文案 + 语义色）；`el-tag` 继续承载分类、计数、可关闭项 |
| [MrrStorageBrowser](src/components/MrrStorageBrowser/index.vue) | OSS / Nginx 只读浏览工作区 |
| [charts](src/components/charts/index.ts) / [useMrrChart](src/composables/useMrrChart.ts) | 图表卡与实例管理；页面不创建第二套实例、主题或尺寸轮询 |
| `AppLoading` / `AppEmpty` / `AppError` | 区域加载、无结果、失败重试 |
| [copyText](src/utils/copy-text.ts) | 复制 + 统一反馈；空串静默，失败给出 Ctrl+C 指引 |
| [useVisibleInterval](src/utils/composables/useVisibleInterval.ts) | 可见性感知的轮询；见 [§7](#7-性能) |
| `actionDialog` | 简短确认与单字段输入 |

### 4.2 按钮：单一实现与语义规格

基础按钮统一使用 Element Plus `el-button` / `el-button-group`，尺寸、状态与配色由公共令牌及 [element-plus-overrides.css](src/assets/styles/element-plus-overrides.css) 管理。布局和内建变体未覆盖的语义规格使用 [form-controls.css](src/assets/styles/components/form-controls.css) 的共享修饰类，不创建第二套按钮实现。

| 语义 | 唯一实现 |
| --- | --- |
| 主要 / 次要 | `type="primary"` / 无 type |
| 轻量 / 文字 | `text` / `link type="primary"` |
| 危险 | `type="danger"` |
| 辅助 | `text` + `mrr-button-secondary` |
| 紧凑 / 大型 | `size="small"` / `"large"` |
| 图标 | `mrr-button-square` 或工具栏共享规格；圆形入口用 `circle` |
| 拼接组 | `el-button-group` + `mrr-joined-buttons` |

使用 `native-type="submit"` 表达表单提交，不将视觉 type 当作原生 type。加载态保持配色并阻止操作，必要时显式 aria-busy；禁用态需清楚区分。守护测试：[button-consistency](src/assets/styles/button-consistency.test.ts)、[button-parity](e2e/button-parity.spec.ts)、[button-migration-visual](e2e/button-migration-visual.spec.ts)。

### 4.2.0 控件唯一实现（V1.2）

Element Plus 是同类基础业务控件的唯一目标，禁止新增重复 Fa 实现或调用；历史 Fa 按组件族迁移，保留有独特职责的 FaIcon、FaKbd 等及 MRR 组合组件。源码清单、迁移与验收见[控件唯一实现与源码使用清单](../docs/design/component-ownership.md)。开关、复选框、滑块、选择器、标签页、按钮/按钮组、输入/文本域、提示/气泡、对话框/抽屉、账户与右键菜单及工具栏已集成；本批头像、进度、分隔线迁移并删除无调用旧卡片、折叠、通知与上传预览链，最终以PR门禁为准。基础卡片使用ElCard，通知使用ElMessage（优先notify公共入口）。保留PIN、滚动区等专用组件及其必要依赖；不为形式统一改写病案查看器。

迁移与视觉重设计分离：默认保留现有页面几何、主题色、字号、字重、布局与交互状态。同环境基线截图/计算样式对照，几何偏差≤1 CSS px；对实际不一致先定位组件默认行为并在恰当归属处修复。测试与记录见归属清单，不宣称跨平台像素完全一致。

### 4.2.0.1 Element Plus 样式归属与级联

`element-plus-overrides.css` 是统一入口，按原声明次序加载 `element-plus/` 下八个职责模块：基础令牌及按钮、字段、轻量浮层及反馈、数据展示、表单几何及查看器、对话框及抽屉外壳、菜单、辅助控件。模块化不改变选择器优先级；不得为形式上的去重跨模块移动存在级联覆盖的规则。公共业务组件样式保持在 `components/`，暖色主题仍最后加载；主题优先修改语义令牌，而不是复制控件规则。新增通用控件状态应进入对应模块，避免在业务页面用更高权重重复覆盖。由 `element-plus-cascade.test.ts` 和已有样式测试锁定实际导入顺序。

公共临时通知由 ElMessage 渲染，新代码优先 `notify.success/warning/info/error`，默认 5000ms、重复分组、无关闭按钮；明确的常驻、关闭、偏移及不分组策略由调用方传参。已有直接 ElMessage 调用不强制改时长，不把持久任务结果或需确认的警告降为短暂提示。保持影像沉浸层上方的消息层级和请求错误去重合同。

本地残余控件审查见[归属审计](../docs/design/local-ui-ownership-audit.md)。原生文件输入、内容型交互按钮（缩略图、可选卡片、导航等）不按标签机械替换；普通行内命令采用 ElButton + `mrr-inline-action`，不得引入工具栏固定高度。图标优先使用 Lucide 语义，FaIcon 仍为统一资源入口（`mrr-icon`）；普通控件图标尺寸及按钮间距分别取 `--mrr-control-icon-size` / `--mrr-button-icon-gap`，不强制覆盖独立空态、指标及 EP 内建图标。

共享布局由对应公共组件或共享样式承担。设置滑块共用 `mrr-settings-slider-control`；局部字段单位宽度、复合字段及导航几何可以保留，需记录理由。服务端主题偏好优先级不因视觉测试修改；指定本地视觉状态的 Mock 用例须隔离共享 UI 配置，真实同步用例仍验证服务端行为。

单行只读编号使用 `ElInput readonly` 和 `mrr-readonly-field`，确保不支持 `:has()` 的浏览器也能显示只读底色。复制等字段内操作放入 `#suffix`，输入框统一绘制背景、边框和焦点反馈，避免外层重复描边。检查长编号在窄屏下是否挤压按钮，并用 Tab 验证焦点顺序。对照[展厅示例](src/views/ui-components/components/SpecialExamples.vue)和[档案袋查询反馈](src/views/statistics/archive/components/ArchiveQueryFailure.vue)。

复合字段内部的小型命令采用 ElButton text + `mrr-embedded-icon-action`，以 `--mrr-embedded-action-size` 和 `--mrr-embedded-action-icon-size` 明确局部尺寸，保留可访问名称和外层字段焦点。普通业务图标优先经 FaIcon 使用 Lucide 名称，不再新增相同含义的独立导入；Element Plus 原生加载与功能图标仍由组件自身管理。

兼容旧浏览器时，危险操作悬停文字、主次操作描边及当前选择状态必须具有独立回退；优先复用语义令牌，现代效果由 @supports 增强或在 @supports not 中明确降级。装饰性效果可降级，但不能导致边界或文字消失。

专用滚动区域统一使用 FaScrollArea 的 `viewport` / `scrollTo` 公开合同，不依赖内部 Reka 组件引用。遮罩跟随实际内容与视口尺寸；横向滚轮映射仅在存在可滚动距离时消费事件，保留原生横向手势、缩放和边界滚动。PIN 组件保持部分输入与外部字符串同步，完成事件仅表示底层完整输入；保留前导零，不将验证码转数字。返回顶部使用 ElButton，并保持键盘聚焦可见、离开后自动隐藏、卸载时清理计时器。

### 4.2.1 字段控件的统一视觉契约

- `--mrr-field-font-size`、`--mrr-field-padding-x(-sm/-lg)`、`--mrr-textarea-padding-y`、`--mrr-textarea-line-height`、`--mrr-textarea-min-height`、`--mrr-field-focus-bg`、`--mrr-field-shadow` 与既有输入高度/圆角/颜色令牌同源。Element Plus 在 element-plus-overrides.css 引用；主题仅改令牌，不重写同一字段选择器。默认文本域最小高度为未明确行数时的基准，显式 rows 尊重组件自身测量。
- 只读仍可聚焦/复制，不等于禁用；错误样式使用 `aria-invalid="true"` 与共享校验样式类或 ElFormItem 错误状态，错误说明需关联真实字段，不能只用红色。保持既有权限、提交和校验行为。
- 归属与实际视觉守护：[form-control-consistency](src/assets/styles/form-control-consistency.test.ts)、[form-control-parity](e2e/form-control-parity.spec.ts)，经典/暖色与明暗均验；现代浏览器证据不替代医院 Chrome86。

### 4.3 筛选栏

筛选输入框没有内容时不为清除按钮占位，填写后保留清除操作。日志与影像审计两页的关键字和用户字段分别追加 `mrr-filter-field--request` 和 `mrr-filter-field--username`，配合 `mrr-filter-field--datetime` 保留桌面操作区。输入提示按实际字体与可用区域核对，覆盖空值、填值和清除后的状态。Select 收起后的第一帧就应释放布局，尺寸变化不能影响下次展开。

日期区间使用 [MrrFilterDateRange](src/components/MrrFilterBar/FilterDateRange.vue)。纯日期常驻前缀由组件提供。精确到秒时传入 `with-time`，外层保留同名 `el-form-item` 标签，窄屏填值后分行展示。两端各有独立的原生标签和动态 ID，明确区分开始与结束。视口宽度不超过 760px 或高度不超过 480px 时，Tab 移入输入框不自动开面板，保留点击、Enter 与向下键打开，Esc 取消。窄屏年份快捷项排在双月日历上方，时间选择器的确认按钮应在面板内。文本和数字条件用 `label[for]` 关联实际输入框，点击标签应能定位。分段选项组使用 `.mrr-filter-field--option`，保留完整的选项名称。更换数量时检查最短和最长的组合，窄屏允许括号和计数整组另起一行。

- **字段标签说明"这是什么条件"，placeholder 只补充格式或示例**；标签关联到真实可聚焦的控件（`<label for>` 指向控件 id，Element Plus 会把 id 透传给内部 `input`）。
- **下拉、日期等"选中后占位文字就消失"的控件必须有常驻标签。** 只写 placeholder 等于让字段名随选中而消失，用户回头看不出这一格是哪个条件。搜索框例外：图标承担"这是搜索"的职责，placeholder 只写可搜的字段，不再重复"搜索"二字。
- **标签放在哪里，同一筛选栏内只能选一种**，三选一：
  - **框内前缀**（`<template #prefix>` + `.mrr-filter-prefix`）：字段能排成一行时首选，最省垂直空间。
  - **纵向标签**（`<MrrFilterBar labelled>`）：字段多、标签需要独立成行时用。
  - **横向标签**（`el-form-item label`）：仅存量页面沿用，新页面不再新增。
- **带常驻标签的字段要按最长选项取值。** 标签占掉了值的一部分空间，沿用默认 144px 或 `--code` 160px 常把选中值截成省略号；筛选条件被截断会让人判断错当前条件。宽度由页面按实测给定（flex），同时确认没有把查询按钮挤到第二行。
- **主行只放高频条件，其余收进 `advanced` 折叠槽。** 检索页主行 = 综合搜索或主编号 + 类型/状态 + 查询/重置 + 高级筛选；病案号、上架号、箱号是反查一份病案的三条主路径，属于主行编号，不因"精确"二字被收进折叠区；病人序号、扫描人员、兼容包含、日期范围、排序等低频条件才进折叠区。判据是"不填这项的人占多数吗"——填了就翻倍按钮行数的条件不该占主行。折叠区不清值、不提交。导出配置页例外：字段是导出范围而非检索条件，收起会让人看不到导出的是哪些数据。
- **折叠区与主行之间只留间距，不画分隔线。** 展开后它仍是同一张筛选卡里的第二排字段，一条横线会把它切成独立区块，视觉权重超过它实际承载的内容。间距只取一个 `--mrr-space-3`（12px，写在 `margin-top` 上）：和主行字段自己折行时的 row-gap、折叠区到卡片边界/表头的 12px 是同一个数，上下对称；两段间距叠成 24px 会把第二排推成"另一组字段"。
- **影像（页面）类型与病案（档案）类型是两套概念，不能互相代替。** 影像类型是 `mr_scan.btype`，取值 `0～15`（`00-暂未分类`、`01-病案首页`…`15-分娩记录`），描述的是"这一页是什么文书"，只用于记录管理、影像档案袋的分类浏览与类型修改。病案类型是 `mr_statistics.type` / `mr_archive.archive_type`，描述"这份病案本身是什么档案"（如 `住院病案`，源数据缺失时后端落 `未扫描`），用于统计与病案明细档案袋的筛选、标签。
- **影像类型列表按编号升序；病案类型列表按名称排序、`未扫描` 置尾。** 两套字典的排序依据不同：影像类型标签带「编号-名称」，按数字前缀；病案类型是自由文本，后端 `byType` 按分组插入顺序返回、不稳定，展示前统一过 `compareArchiveTypeLabels`（`src/constants/archive-types.ts`）。不要拿 `00-未分类` 的编号规则去排 `住院病案`。
- **`advancedCount` 只表示"填了几项"，不代表已提交。** 只有同时传 `appliedAdvancedCount` 才会显示"列表已应用 N 项"；没有已提交快照的页面（如 `useCrudList` 驱动的运行错误页）只传 `advancedCount`，不要伪造已提交语义。
- **命令按钮是一个整体，要么同排、要么整组换行。** 查询、重置、高级筛选与 `#business` 里的业务按钮（已选 N 条、批量下载、导出）由 `.mrr-filter-bar__commands` 包住，组内 `flex-wrap: nowrap`。主行放得下时业务组贴行尾（与查询分开是刻意的：一段是取数，一段是对勾选行动手）；放不下时整组落到第二行——查询在左、业务在右，两排都成句。不要让业务组独自掉到第二行、左半行留白：那半行空白读起来像界面丢了一块。容器宽度低于 560px 的纵向布局里两段可以各自成行。
- 沿用页面既有的显式查询或即时筛选，不为视觉优化增加自动提交。字段清空 ≠ 已重新查询；查询失败 ≠ 没有记录。工具条应显示当前生效的条件摘要，修改未提交时给出提示；**没有生效条件时整行连同下面那条分隔线一起不渲染**，不写"全部记录"这类占位——列表本来就是已提交的那一批，"没筛选"既没信息量又白白占掉一行（`records` 页的 `hasQueryContext`）。
- 复杂筛选使用共享 grid 布局，按实际字段容器宽度（760px / 480px）切换 3 / 2 / 1 列，保留旧浏览器媒体查询回退。高级条件使用 advanced 插槽，折叠不清值、不提交；已填写数量明确区别于已提交条件，默认展开以保留原工作流。窄屏操作区移到下方；筛选根容器实际内容宽度低于560px时，即使桌面窗口也启用纵向布局。

### 4.4 表格与行操作

| 信息类型 | 要求 |
| --- | --- |
| 编号 / 资源标识 | 保留原始编号；长值提供完整读取方式，不泄露内部路径 |
| 数量、比例、耗时 | 单位与精度按契约；用等宽数字 |
| 日期时间 | 复用现有格式化，时区歧义先确认 |
| 状态 | `MrrStatusTag` / 既有映射；未知状态不默认写成成功 |
| 行操作 | `MrrTableActions` + 原权限检查器；图标有名称，禁用原因可读 |
| 批量选择 | 区分本页、本批、已选与全量；确认范围与提交对象一致 |

列宽优先用 `min-width`，固定操作列通过 `useTableActionLayout` 计算宽度及可见按钮数量。选中行使用公共语义色，固定单元格与 hover 保持一致。行内提示浮层不拦截按钮的 Enter / Space 默认激活。行点击、复选、单行按钮、"更多操作"职责分离，点击按钮不会同时切换选中行。

**表格工具条（`#toolbar`）只放一件事**：这一批数据按什么条件查出来的。针对勾选行的批量操作放到筛选栏的 `#business` 槽（查询行末尾、靠右），与查询操作同一排，不再单独占表格上方的一行。

- 条件摘要恒为一行：只有条件强文本，多条件用「·」分隔，没有条件时值为「全部记录」。不要再加「已提交」这类前缀——列表本来就是已提交的那一批，前缀只是噪音；也不要再写成「已提交条件：病案号：00789508；类型：门诊」这种两层标签，或拆成两行。
- 匹配方式只在启用兼容包含（改变匹配语义、可能超时）时以警示色小标挂在同一行；默认的「精确编号」是噪音，不显示。
- 批次号与当前批条数由游标分页页脚（「本页 N 条」+ 页码）承担，工具条不重复；已选数量常显（与档案袋页一致），紧跟在批量按钮前面，两者一起放在 `#business` 槽、由该槽的 `margin-inline-start: auto` 靠右——不要因为空间富余就把它们挪到表格工具条或页头，那会与勾选框隔一层。业务动作在筛选栏内用 `type="primary" plain`（与数据交换页导出按钮一致），不跟「查询」抢实心主按钮。

- Select 浮层关闭须严格匹配控件展开状态；快速开合及窄屏重排后不得留有可见浮层。公共桥接不使用 Select 浮层缩放过渡，保留选项反馈、键盘及其他浮层动效。

游标列表（如授权数据表浏览）同样使用 MrrDataTablePanel 与 MrrFilterBar，但不以 ElPagination 的总页数替代后端游标。首屏没有结果时显示骨架；已有结果的再次查询用 loading / result-key，保留上次成功页码与行，提交成功才更新。未知总行数继续标为未统计；请求失败不得伪造空结果。游标适配器采用原生 ElPagination 的已知可达页数，支持真实可达页跳转及条数选择；不冒充完整总页数。

以一张结果表结尾的工作区可在主表上绑定 `useDesktopTableViewport`。壳层宽度至少 1024px、视口高度至少 680px，扣除页面其余内容及底部留白后能容纳当前主题的表头和五行标准数据时，长表在表体内滚动，表头和分页同时可见。可滚动表体支持 Tab 聚焦和键盘翻阅。短表保持自然高度，空间不足时恢复页面滚动。按实际提交的结果更新滚动位置，静默轮询使用 `useCrudList` 的 `resultVersion` 保留阅读位置。

### 4.5 指标卡

**按用途选择汇总位置**

- 用户、患者、档案装箱和统计明细页使用 [MrrSummaryDialog](src/components/MrrSummaryDialog/index.vue)。在 MrrPageHeader 的 `badge` 插槽放柱状图按钮，点击或按 Enter、空格打开。图标提供可访问名称，弹窗支持 Esc、关闭按钮和遮罩退出，关闭后焦点返回入口。
- 只读概览复用已授权的页面数据。弹窗打开时不发起查询、体检或写入操作。桌面两列，≤600px 单列。保留图标、名称、数值和必要的说明。刷新时标明正在更新，区分已观测的零值和未知值。
- 用户状态按本页统计，匹配账号总数独立显示。患者概览区分历史、年度和疑似分组。装箱概览区分全库与当前视图，统计明细区分全库、已提交筛选和当前页。
- 运维总览在有存储事件统计时提供入口。后台任务与全面体检仅在对应页签显示入口，体检须已有结果。维护状态、故障明细与处理建议保持可见。
- 扫描统计、运行监控、审计、关系诊断、迁移进度和可点击的错误组保留核心指标卡。数据缺失、零值、失败和过期快照遵守各自的业务语义。

后台独立指标卡使用 MrrMetricCard。桌面端保留 48px 图标与右侧两行文字的左右布局，主值使用 26px 等宽数字。普通指标仅保留两行信息。必要说明通过标题行右侧 MrrInfoTip（i 图标）展示，悬停、焦点、点击或触屏可用；主操作使用独立整卡按钮/锚点，与说明触发器互不嵌套。长标题或复杂数值仍可自然换行，不截断。icon 必传，不再提供无图标模式、重复 scope 徽标或独立 dense 字号/高度。相同口径在组级可见文字说明（如用户状态按当前页统计），不同口径写入标签或必要说明，不能把分页结果误作全库总数。网格变体只控制列数及间距，窄屏保留完整内容。 普通工作台的顶部摘要优先一排、最多四张核心指标；次级状态通过 i 信息提示或分区明细承载，不对重叠状态求和。独立诊断或分析指标不得为了减少卡片而删除必要维度。只读卡不做悬停位移；可点击指标保留原生按钮/链接与焦点、操作合同。独立公开服务状态页不是后台指标组件使用场景，本批保留专用摘要。

**同一屏不出现两个相同数值。** 页面级指标卡与卡片内摘要（`.mrr-stat-strip`）口径不同——前者常是全库总量，后者常是逐日聚合——数值相同或相近时并排出现会让人分不清哪个才是准的。摘要只放指标卡没有的信息（均值、峰值、占比）；确实需要并列两个口径时，把差异写进标签（如"全库总页数"与"统计日均页数"）。均值类指标的分母要写明（"统计日均"指有数据的统计日，不是日历天）。

### 4.6 对话框、抽屉与消息

WebKit 使用鼠标打开浮层时，焦点可能留在上一个控件。需要返回具体行按钮的操作在打开前同步调用 [focusOverlayTrigger](src/ui/provider/overlay-trigger.ts)，由 Element Plus 继续管理关闭和焦点恢复。在同一行有多个操作的场景里，逐一验证关闭后回到本次触发的按钮。

校验提示与标签同排时，如果字号不同，按行内垂直居中。个人设置使用 20px 行高，切换错误状态不得改变输入框或操作按钮位置。分别检查自带字体和慢速启动后的系统字体，避免按字体基线对齐时行高增加。

- 简短确认用 `actionDialog`；表单、预览或进度用页面内的 `el-dialog` 或 [MrrDialog](src/components/MrrDialog/index.vue)；保留列表上下文的详情用 [MrrDrawer](src/components/MrrDrawer/index.vue)。不叠加第二套遮罩、滚动锁或焦点管理。
- 标题说明对象和操作，主按钮用具体动词，确认内容交代对象、范围与结果。
- 关闭按钮、取消、Esc、遮罩点击、提交中关闭的行为要一致；有未保存内容时先确认丢弃策略。
- 打开后焦点进入合适控件，关闭后回到触发入口。窄屏保留关闭与提交入口，正文独立滚动。
- 成功反馈只对应已完成的动作；失败不先关表单再提示成功。

### 4.7 导航

- **主导航**使用原生按钮切换分组，用 `aria-pressed` 标明当前分组。未选中时透出导航表面，悬停使用对应的悬停色，选中时保留独立文字和底色。72px 窄栏的图标下方使用 `--mrr-font-size-xs`，现有四字分组在桌面和移动抽屉中均应完整显示。
- **次导航**：有子项用按钮 + `aria-expanded`，叶子用链接 + `aria-current="page"`；三种布局统一使用内侧 2px 焦点轮廓。子目录点击不播放涟漪。收起后悬停显示浮层，键盘激活进入首项，Esc 返回触发按钮。
- **移动侧栏**：关闭时移出 Tab 顺序；Esc 把焦点交还工具栏按钮；遮罩与抽屉同节奏。
- **标签栏**：标签可聚焦（Enter 切换），关闭按钮是带名称的 `<button>`，聚焦时可见；关闭 / 新开使用宽度过渡。Alt+←/→、Alt+1..9、Alt+W 快捷键保持不变。
- **面包屑**：稳定 key（路径 + 标题），跳转兄弟页时公共祖先不重播。
- **导航搜索**：只显示当前账号可见菜单，支持标题、URL、面包屑和连续拼音首字母、全拼和中拼混输（如 `yx`、`da`、`dangandai`、`档an袋` → 影像档案袋）。
  - 顶栏与展厅「对话框、抽屉与气泡」复用同一懒加载面板。展厅选择后仅回显标题，关闭后焦点回到预览按钮。搜索输入不写入历史。
  - 最大宽度 520px，灰底外壳包住独立输入卡和结果卡。桌面内缩和卡间距均为 10px，窄屏降至 8px。输入卡与选中底板同高 46px，结果卡直接显示列表，省略标题与快捷键底栏。右侧显示别名、路径或所属分组。计数、结果与键盘选择共用同一可见菜单列表。
  - 每行 48px，桌面默认展示 8 行，视口高度达到 800px、1000px 时分别展示 10、12 行。宽度低于 768px 时展示 6 行。短屏随可用高度收缩，过滤与空状态维持高度。上下键循环，PageUp / PageDown 按可见行数翻页，Esc 关闭。单个选中底板使用 180ms 双向切换曲线，关闭动效时直接定位。

### 4.8 图表与影像

- 图表提供标题、统计范围、单位与口径；图例颜色不是唯一说明。加载、空、失败用区域状态，不把未获取的数据画成 0。图表区通过 `aria-busy` 表达加载。
- 影像阅读复用档案袋组件与任务机制：失败时定位到当前页或安全的来源类别，不暴露内部地址；重试不切换病案；缩略图与主预览按既有并发与清理机制加载，不同步拉取整案原图。
- 档案袋的病案号、上架号只去首尾空白，保留前导零。分类确认绑定发起时的影像与类型；目标已切换则取消写入。
- 每文件 128MiB 的导出预算与单次打印 50 张上限见 [预算模块](src/utils/archive-export-budget.ts)，属于待真实终端验收的限制，不是内存安全保证。

---

## 5. 交互与状态

<a id="交互状态契约"></a>

### 5.1 交互状态契约

| 状态 | 用户应能判断 | 边界 |
| --- | --- | --- |
| 首次加载 | 哪个区域在加载 | 区域稳定，设置 `aria-busy`；用 `AppLoading` 或图表 loading |
| 刷新 / 再次查询 | 当前提交的条件与结果归属 | 迟到响应不覆盖新结果（请求代次隔离） |
| 成功但为空 | 本次查询确实没有结果 | 区分未查询、无记录、错误；`AppEmpty`（`role="status"`） |
| 失败 / 超时 | 安全原因、重试入口或 Request ID | 不伪装为空；`AppError`（`role="alert"`）；不显示路径、密钥或患者原文 |
| 拒绝 / 会话失效 | 需要重新登录或缺少权限 | 后端仍是授权边界；切换账号后不残留上一账号结果 |
| 禁用 / 处理中 | 为什么不可用 | 不只降透明度；原因可读，防重复提交 |
| 导出完成但下载失败 | 任务完成与下载失败是两回事 | 保留重新下载入口；超限要求分批，不静默丢页 |

**列表的加载与刷新**（共享组件已内置，页面按下面写即可）：

```vue
<MrrDataTablePanel :loading="loading" :result-key="resultVersion">
  <AppLoading v-if="loading && !list.length" type="table" />  <!-- 只在没有结果可保留时用骨架 -->
  <AppError v-else-if="error" … />
  <AppEmpty v-else-if="!list.length" … />
  <el-table v-else :data="list" … />
</MrrDataTablePanel>
```

- `v-if="loading"` 直接整表换成骨架是旧写法：每次翻页表格都消失再出现，页面高度跳动，也丢了「刷新的是哪批结果」。
- `loading`：200ms（`--mrr-motion-busy-delay`）后在表格上方出现 2px 不定进度条，结果变暗到 55% 并暂停交互；内容区 `aria-busy="true"`。快于 200ms 的响应不出现任何反馈。
- `result-key`：用户发起的查询返回后换值，前 6 行依次淡入（只动 opacity）。`useCrudList` 提供 `resultVersion`，静默轮询不递增；自写请求的页面可以直接传结果数组。
- 表格上的 `v-loading` 遮罩已统一为同一外观（顶边进度条 + 浅遮罩，无居中转圈），见 [busy-indicator.css](src/assets/styles/components/busy-indicator.css)。图表、设置分区、档案袋的 `v-loading` 不受影响。

**可写配置页的可保存基线只能来自服务器读取。** 读取失败时，本地缓存与默认值只供只读页面降级使用；配置页显示 `AppError` + 重新加载，读取成功前不算修改、不能保存，也不提供"保存并离开"。已读取成功后再次重新加载失败，保留当前表单与基线并提示。服务器可达但尚无任何设置（全新部署）时以默认值为基线。`loadEffectiveSystemSettings()` 用 `serverReachable` 区分这两种回退。

### 5.2 悬停、选中与焦点

| 状态 | 视觉通道 | 示例 |
| --- | --- | --- |
| 悬停 | 背景加深一档 / 描边加深 / 阴影升一档 / ≤2px 上抬 | 菜单项、可点击卡片 |
| 选中 | 主色描边 + 3px 主色外环，或主色浅底 + 字重 | 档案卡片、预览影像、当前标签 |
| 勾选 | "面"：浅主色填充 | 档案墙批量勾选 |
| 焦点 | `outline: 2px solid var(--mrr-ring)`，`outline-offset` 1–3px | 所有可聚焦元素 |
| 不可放置（拖拽） | 中性描边 + 降低透明度 + `cursor: no-drop` | 首页置顶与普通组件之间 |

悬停态不能使用选中态的外环；勾选（面）与预览选中（线）可以叠加。

### 5.3 键盘与可访问性

- 可点击元素必须可用键盘操作：优先用原生 `button` / `a`；确需用 `div` 时补 `role`、`tabindex="0"`、Enter / Space 处理与可访问名称。
- 纯图标按钮提供 `aria-label`；装饰图标设置 `aria-hidden`。
- 验证 Tab 顺序、标签点击聚焦、下拉键盘操作、浮层关闭后焦点恢复。可访问名称测试通过 ≠ 完成了屏幕阅读器人工验收。

### 5.4 拖拽与排序

- 拖拽时实时区分可放置目标与不可放置目标；不可放置的目标不调用 `preventDefault`，浏览器自动显示禁止光标。
- 位置变化使用 FLIP 位移（`TransitionGroup` 的 `*-move` 类，move 档）。
- 必须提供键盘替代：编辑模式下 Alt + 方向键与相邻项交换，并阻止冒泡，避免触发全局快捷键。
- 触屏设备没有 HTML5 拖拽，键盘 / 菜单式排序就是触屏的替代方案。

---

## 6. 兼容与运行环境

<a id="chrome-86-降级"></a>

### 6.1 浏览器基线：Chrome 86

最低支持 Chrome 86 / Edge 111 / Firefox 114 / Safari 16.4。JS 由 `@vitejs/plugin-legacy`（`modernPolyfills: true`）按实际用法补 polyfill；CSS 由 Lightning CSS 按 `cssTarget` 降级 `inset`、逻辑属性与媒体查询范围语法。[verify-chrome86-build.mjs](scripts/verify-chrome86-build.mjs) 校验产物。

| 特性 | Chrome 86 | 写法 |
| --- | --- | --- |
| `:has()` / `:is()` / `:where()` / `:not(a, b)` | 不支持（整条规则被丢弃） | 禁止，或收进 `@supports selector(...)` |
| `color-mix()` | 不支持 | 见 §6.2 |
| `aspect-ratio` | 88+ | 先写固定高度或 `min-height`，再在 `@supports (aspect-ratio: …)` 中覆盖 |
| `dvh` / 容器查询 | 108+ / 105+ | 先写 `100vh` / 媒体查询回退 |
| `overflow: clip` | 90+ | 先写 `overflow: hidden` |
| `forced-colors` 媒体查询 | 89+ | 渐进增强 |
| `structuredClone` / `Array.at` / `findLast` | 由 polyfill 提供 | 新用到的 API 需加入校验清单 |

构建与静态检查是证据，不能代替医院终端真机验收。

小字号状态文字、浅底按钮、标签和文字操作使用 `--mrr-tone-*-ink`，图标、色点和填充继续使用基色。检查控件实际底色、祖先透明度、悬停态以及浅色和深色回退。日期范围占位文字与普通输入共用次要文字色。开关的可见文字、原生选中值和可访问状态在按键与指针切换后应一致。基线见 [文字对比度测试](e2e/text-token-contrast.spec.ts)。

### 6.2 color-mix 回退

装饰性色调可以降级；**数据编码、浮层背景、承载分层的背景、唯一状态信号**必须有实色。回退只认两种写法：

1. **变量级重设**：在 [browser-compatibility.css](src/assets/styles/browser-compatibility.css) 或组件内的 `@supports not (color: color-mix(...))` 块里重设自定义属性或整条声明。
2. 把增强值收进 `@supports (color: color-mix(...))`。

同一规则里"先写静态值、再写含 `var()` 的 `color-mix`"**不是回退**：含 `var()` 的声明在计算值阶段失效为 `unset`，前一条静态值不会恢复。`border`、`box-shadow` 等简写失效时会连带丢掉样式或投影，回退时要重写完整简写。[chrome86-fallback.test.ts](src/assets/styles/chrome86-fallback.test.ts) 会拦截这种伪回退。

### 6.3 国产双核浏览器

360 安全 / 极速、QQ、搜狗、2345 等浏览器访问内网 IP 时，常默认切到 IE 兼容内核。`index.html` 声明 `<meta name="renderer" content="webkit">`、`force-rendering` 与 `X-UA-Compatible`，让它们优先使用 Chromium 内核。仍落在 IE 内核时，会显示"浏览器不受支持"的拦截提示。部署说明里应提示把系统地址加入浏览器的"极速模式"名单。

### 6.4 内网 HTTP（非安全上下文）

医院内网常用 HTTP 部署，以下能力在非安全上下文中不可用：

| 能力 | 处理 |
| --- | --- |
| `navigator.clipboard` | `installClipboardFallback()` 安装 `execCommand('copy')` 降级；页面统一调用 `copyText()` |
| `crypto.randomUUID` / `crypto.subtle` | 调用前做能力检测并提供降级（现有调用点均已检测）；新增调用沿用同一写法 |
| Service Worker / PWA | 仅在生产且 `serviceWorker in navigator` 时注册；HTTP 下自动不注册，不影响主流程 |
| `startViewTransition` | 能力检测，且受动效开关控制 |

### 6.5 Windows 高对比度 / 强制颜色

强制颜色模式会清掉 `background` 与 `box-shadow`，靠浅底或投影表达的选中态会消失。[base.css](src/assets/styles/base.css) 在 `@media (forced-colors: active)` 中用 `Highlight` 描边补回当前菜单、当前标签、选中影像与拖拽目标，并给按钮补 `ButtonText` 边框。新增"只靠背景表达"的选中态时，需加入这份清单。

### 6.6 主题、调色板与设置组合

每次改动共享样式，至少在以下组合下自查：亮 / 暗 × 默认调色板 / 暖色调色板（gr8r）× plain / card 页头 × 动效开 / 关。暖色调色板的规则全部挂在 `html[data-mrr-palette="gr8r"]` 下（[warm-flat.css](src/assets/styles/themes/warm-flat.css)），新增共享组件若有专门的暖色外观，在该文件补充，不在组件里判断调色板。

### 6.7 构建环境

| 模式 | 用途 | 注意 |
| --- | --- | --- |
| `development` | 联调真实后端（/proxy） | 显示应用配置面板 |
| `mock` | 无后端开发与 E2E | `VITE_APP_DEMO_MODE=true` |
| `test` | 测试构建（含 Mock 与 sourcemap） | 未声明 DEMO_MODE，按默认值处理；如需展示模式请显式声明 |
| `production` | 医院正式部署 | 不含 Mock；polyfill 固定开启，不再由环境变量控制 |
| `pages` | GitHub Pages 演示 | base 为 `/MRR/`，CSP 禁止外连，不注册 PWA |

---

## 7. 性能

| 主题 | 规则 |
| --- | --- |
| 轮询 | 统一用 `useVisibleInterval(task, ms)`：页面隐藏时跳过、回到前台补一次、KeepAlive 失活时暂停、卸载时清理。Pinia store 中的轮询需提供 `stop()`，并在布局卸载（退出登录）时调用 |
| 监听 | 不 `deep` 监听 `route`、store 整体或大数组；监听 `route.fullPath` 或具体字段。确需深度监听时，下游要做内容去重 |
| 图表 | 主题变化以"明暗 + 调色板 + 主色 + 卡面色"签名去重，并按帧合并；`<html>` 上无关的 class / style 变化不触发重绘。KeepAlive 失活的图表不渲染 |
| 网络写入 | 自动保存类写操作按内容去重（如全站外观同步），本机状态变化不触发服务端写入 |
| 动画 | 只过渡 transform / opacity / 颜色；不写 `transition: all`，不过渡 `margin` / `width` 等布局属性（标签增删的宽度收拢是唯一例外，且只作用于离场元素） |
| 滚动与尺寸 | 滚动监听加 `{ passive: true }`；尺寸用 `ResizeObserver` 或 `useResizeObserver` 并防抖 |
| 字体 | 预加载界面子集；完整字库懒加载。待办：完整字库切片 |
| 图片 | 缩略图 `loading="lazy"` + 既有并发上限；离页取消请求、回收 Blob URL；不为预览同步加载整案原图 |
| 分包 | 页面与重依赖（ECharts、JSZip、pinyin-pro、导航搜索）保持懒加载；ECharts 只注册用到的图表、组件与 Canvas 渲染器 |

---

## 8. 新旧页面统一

V1.2 当前实施顺序与证据台账见 [全站 UI 规范与组件治理](../docs/design/v1.2-ui-system-roadmap.md)。本文件仍是视觉契约；复用现有组件、按同一相关控件族及页面族集中迁移，不逐页机械换库或为视觉修改业务行为。

### 8.1 迁移状态

| 状态 | 页面 |
| --- | --- |
| 已用 `MrrPageShell` + `MrrPageHeader` | 首页、用户、记录、患者、档案装箱、影像审计、日志、数据关系、OCR 批次、Nginx 浏览、OSS 浏览、UI 组件、接口响应分析、权限管理、运行错误中心、扫描统计、**系统与数据库监控（含监控聚合页）、运维诊断中心、OSS 迁移管理、数据导入导出、病案明细档案袋、认证测试台、数据表浏览**、系统设置、帮助中心 |
| 独立外壳（不迁移） | 登录、强制改密、公共状态页、病案查询 / 影像查询、外部调阅、档案袋独立页 |

业务页面中已没有手写 `.page-shell` / `.page-header` 的使用者，全局 `.page-shell` 兜底样式已删除。

全站后台页头仅使用 `.mrr-page-header`；历史 `.page-header` / `.help-header` 兼容选择器已移除，E2E 使用公共类及语义标题。

仍待逐页处理的是**页面内部**的旧写法，而不是页头：

- `el-card` 分区 → `MrrSectionCard`：**已完成**。监控、OSS 迁移、运维中心、接口响应分析、数据关系、数据交换（含导入面板）、统计明细、认证测试台四个子面板共 39 个自写卡头（`.card-header` / `.panel-heading` / `.panel-header` / `.issue-header`）改为 `title` / `description` / `#actions` / `#title-suffix`，对应页面样式已删除。没有卡头的纯内容 `el-card`（指标格、关系卡、表格容器等）按 §8.2 第 3 步保留。
- `el-empty` → `AppEmpty`：**已完成**（含档案袋、存储浏览器）；弹层、下拉、图片错误插槽等受限空间用 `size="compact"`。存储浏览器的图片读取失败改为 `AppError`。
- `v-loading` → `AppLoading`：按 §5.1 区分首次加载与刷新。**首次加载时区域为空或只有默认值**的改为 `AppLoading` 骨架（权限管理、接口响应分析、数据关系总览、帮助中心）；**刷新**仍用 `v-loading` 叠加在已有结果上，不清空内容。表格、图表卡、影像预览、存储浏览器、档案袋面板属于后者，保留 `v-loading`。
  - 第二批：运行参数、科室档案袋配色、OCR 分类规则、OSS 迁移管理（页头保持可见，内容区骨架）改为首次加载骨架，之后的刷新与操作只叠加遮罩。
  - **保留遮罩的例外**：系统设置的服务器配置分区（系统信息、登录与支持、文档、档案浏览、访问安全、开发者）和 OCR 设置分区里有设置搜索的定位目标（`data-settings-search-target`），首次加载时 DOM 必须在，否则搜索结果会定位到分区标题；OCR 批次页的整页遮罩只在执行操作时出现，用于防重复提交。
  - OCR 设置首次读取失败改为 `AppError` + 重新加载：此前失败后表单显示前端默认值并被判定为「待保存」，保存会用默认值覆盖服务器配置。现在读取成功前不算修改、不能保存。
- 说明图标 → `MrrInfoTip`：**已完成**。权限管理、数据交换、认证测试台、数据导入面板的 6 处 `button.info-trigger` / `.import-safety-trigger` 统一为共享组件（原生按钮 + `aria-label` + 键盘可达 + `data-corner="round"`）。注册表单的 `RegisterFieldLabel` 仍用独立的 `.field-info-trigger`。
- z-index：**已收口**，见 §2.8。
- 页内网格间距 `gap: 12/14/16/18px` 仍是页面局部值，随各页改造时统一到 `--mrr-space-*`。

### 8.2 迁移步骤（按相关组件族集中 PR）

1. 外层 `div.page-shell` → `MrrPageShell`；`header.page-header` → `MrrPageHeader`，`h2` 升为组件内的 `h1`；显式导入组件（单测环境不自动注册）。
2. 删除页面里重复的 `.page-header` / `.eyebrow` / `.subtitle` / `.page-shell` 样式。
3. `el-card` 分区 → `MrrSectionCard`（或保持 `el-card`，删除自定义卡头留白）；`el-empty` → `AppEmpty`；失败面板 → `AppError`。
4. 手写复制 / 轮询 / 等宽字体 → `copyText` / `useVisibleInterval` / `--mrr-font-mono`。
5. 检查单测与 E2E 选择器：E2E 依赖 `.subtitle` 的页面（监控）应先改用 `getByRole` 或组件类名，再迁移模板。
6. 在 [§10](#10-验证与维护) 的组合下截图对比，迁移前后布局不应有非预期变化。

---

<a id="dos-and-donts"></a>

## 9. Do / Don't

| Do | Don't |
| --- | --- |
| 先核对原组件、调用链、令牌与已有测试，再决定最小改动范围 | 不为页面视觉引入第二套请求、认证、Store、主题或状态机 |
| 用真实中文、长说明、原始编号、明暗主题与宽窄屏验证 | 不用隐藏内容、裁切操作或缩小字号代替布局修复 |
| 新样式引用令牌，新组件复用共享组件 | 不在页面写裸色值、裸时长、`z-index: 9999`、自定义等宽字体栈 |
| 动效表达"状态在变化"，并尊重关闭开关 | 不用弹跳、超尺寸缩放、渐变光斑做装饰 |
| 公共 UI 与病案业务解耦 | 不让病案号、姓名、身份证、Token 进入截图、日志、Issue 或 PR |
| 把 Mock / 构建结果写成"静态证据" | 不把 Mock、构建或现代 Chromium 结果写成"医院验收通过" |

---

## 10. 验证与维护

在 `frontend-fantastic-admin` 中按改动执行：`pnpm lint:tsc`、定向 ESLint / Stylelint、对应 Vitest / Playwright；涉及构建或兼容时执行 `pnpm build && pnpm test:compat:chrome86`。浏览器测试使用仓库已有的 Mock 与认证夹具。

常用视口为 375 / 768 / 1024 / 1366 / 1440 / 1920px，按改动选取必要组合，并核对 plain/card、明暗、动效开关、暖色调色板与浏览器缩放。共享布局回归：[shared-ui-layout](e2e/shared-ui-layout.spec.ts)、[control-layout](e2e/control-layout.spec.ts)、[workbench-ui-layout](e2e/workbench-ui-layout.spec.ts)。

| 验证面 | 需要检查的结果 | 证据 |
| --- | --- | --- |
| 任务主路径 | 查询、查看、保存、导出的对象与范围正确，反馈与结果一致 | 定向交互 + API 结果（合成数据） |
| 状态与恢复 | 首次加载、空、失败、拒绝、处理中、重试 / 取消可区分 | 定向状态用例 |
| 键盘与字段 | 标签关联、Tab 顺序、焦点可见、浮层退出 | 键盘操作 + 可访问树 |
| 长内容与缩放 | 长中文、原始编号、说明与操作完整可读 | 记录窗口、缩放与有效宽度 |
| 主题与布局 | 明暗、调色板、页头模式、侧栏与窄屏下层级与操作可达 | 对应截图 |
| 动效 | 进出节奏、方向与语义符合 §2.9；关闭后状态仍可判断 | 动效开 / 关两组截图或录屏 |
| 兼容与环境 | Chrome 86、内网 HTTP、强制颜色下可用 | 静态构建 + 定向用例；真机另行验收 |
| 性能 | 隐藏标签页无轮询请求；主题切换时每张图只重绘一次 | Network / Performance 面板记录 |
| 隐私与权限 | 拒绝状态不泄露，账号切换后状态隔离 | 拒绝 / 会话用例 |

共享组件、令牌或核心交互变更时，在同一 PR 中更新本文件对应规则与证据链接。医院 Chrome 86、Windows / Nginx / 真实存储与人工验收使用 [医院副本验收包](../docs/engineering/hospital-replica-acceptance.md)。

---

## 修订记录

**2026-11-22**

- 结构：按"速查 → 原则 → 令牌 → 布局 → 组件 → 交互 → 兼容 → 性能 → 迁移 → 验证"重排；新增速查清单、对比度基线、z-index、字号阶梯、卡片留白、进出动效语义、兼容与运行环境、性能、新旧页面迁移状态各节；历史叙述与重复段落压缩。
- 事实更正：card 模式页头说明为 13px（原文写 14px）；指标卡已改为实色卡面（原文写"轻色调背景"）；`tokens.css` 圆角回退值已与默认设置对齐为 0.75rem。
- 新增令牌：`--mrr-card-inset(-compact)`、`--mrr-ease-in`、`--mrr-navigation-rail-bg/-hover`、`--mrr-z-*`、`--mrr-font-size-*`。
- 新增工具：`copyText()`、`useVisibleInterval()`。

**2026-11-22（第二次修订）**

- §8 迁移状态更新：系统与数据库监控（及聚合页）、运维诊断中心、OSS 迁移管理、数据导入导出、病案明细档案袋、认证测试台、数据表浏览已迁移到共享壳层与页头；删除不再有使用者的全局 `.page-shell` 样式。
- 数据表浏览原本没有页头，补充了页头；说明文字只陈述页面已有行为（脱敏、大表限行、不缓存）。
- 补充页头 `class="page-header"` 兼容说明，以及页面内部仍待迁移的旧写法清单。

**2026-11-22（第三次修订）**

- 页面内部旧写法迁移：自写卡头 → `MrrSectionCard`；首次加载的 `v-loading` → `AppLoading`；说明图标抽为 `MrrInfoTip`。
- §2.8 新增 `--mrr-z-viewer` / `-ocr-drawer` / `-action-dialog` / `-message` / `-watermark` 令牌和 `constants/z-index.ts`，原先散在 prop 与 JS 里的 3000 / 3100 / 3200 / 3300 / 4000 / 1000 / 1012 全部改为引用，数值不变。

**2026-11-22（第四次修订）**

- §8.1 `v-loading` 迁移第二批与例外说明；OCR 设置读取失败不再显示默认值表单。

**2026-11-22（第五次修订）**

- §2.9：124 处关键字曲线（`ease` / `ease-out`）与 4 处写死时长改为令牌；Fa* 弹层、抽屉、回到顶部、菜单的过渡类改用 `duration-mrr-*` / `ease-mrr-*`（弹层 300ms → overlay 220ms 入场 / move 180ms 离场，菜单 150 / 160ms → move，离场 → feedback）；12 处 `transition-all` 改为具体属性；图片预览缩略图不再悬停放大，改为描边与阴影反馈（§2.9 交互语义「影像悬停」）。

**2026-11-22（第六次修订）**

- §2.5 间距收尾：页面内部 258 处网格外间距改为 `--mrr-space-*`；壳层（顶栏、标签栏、工具栏、次侧栏）与共享组件（分区卡标题行、图表卡摘要、表格行操作菜单、指标卡附加区、确认弹窗变更清单）共 22 处对齐网格。新增「允许保留的非网格值」清单。
- §2.9：写明应用壳层侧栏收起是布局属性过渡的唯一例外及理由；评估过改用 `transform` 的方案，因会破坏主内容区内的 fixed 定位而不采用。

**2026-11-22（第七次修订）**

- §5.1：可写配置页的可保存基线只能来自服务器读取；系统设置读取失败不再静默回退并允许整批保存。

**2026-11-23**

- 暖色调色板（gr8r）优化，仅在 `data-mrr-palette="gr8r"` 下生效，MRR 经典不受影响：
  - 暗色浮层改为 `mutedSurface`，比卡面亮一档（§2.3 层级规则）；对话框底栏跟随浮层色。
  - 暗色状态浅底 10% → 16%、状态描边 22% → 34%，标签在暗色卡面上可辨认；文字对比度仍 ≥ 4.5:1。
  - Element Plus 未桥接的中性令牌（`--el-fill-color*`、`--el-border-color-dark*`、`--el-text-color-placeholder/disabled`、`--el-box-shadow*`）改指 MRR 令牌，消除骨架屏、空态图标、开关轨道的冷灰残留；滚动条、顶栏吸顶投影、数据集切换器同步换成暖色。
  - 按钮与表格字号去掉 12.5 / 13.5px 半像素档，统一 13 / 14px；标签圆角改为跟随全局圆角滑块。
  - 分区卡头左右留白改走 `--mrr-card-inset`（原写死 16px，与表格面板 20px 错位），并补齐 ≤760px 收窄档；表格行悬停改用抬高表面，逐行核对时更易跟随。

**2026-11-23（第二次修订）**

- 新增卡片内摘要条 `.mrr-stat-strip` / `.mrr-stat-tile`（[stat-tile.css](src/assets/styles/components/stat-tile.css)）：放在图表卡 `#summary` 或分区卡正文里，只有「标签 + 数值」两行；页面级、带图标的独立指标仍用 `MrrMetricCard`。扫描统计的趋势摘要、数据质量摘要已改用它（原来两处的标签字号、数值字号、圆角和底色各不相同）。
- 扫描统计「病案明细列表」改用 `MrrDataTablePanel` + `MrrFilterBar embedded`：导出放到卡头操作区，分页从居中改为与其他列表页一致的右对齐分页栏，去掉自写的灰底搜索条和 15px 卡头。
- 影像审计的两张排行卡由 `el-card` + 自写卡头改为 `MrrSectionCard`（标题 16px → 14px/650，和相邻图表卡一致）。
- 13 个业务页面样式中的网格内间距与 12/13/14/16px 字号改为 `--mrr-space-*` / `--mrr-font-size-*`（共 101 处间距、44 处字号，数值不变）；网格外数值按 §2.5 保留。权限页删除无效的 `h2` 规则和重复声明；标签类小圆角改为跟随全局圆角。

**2026-11-23（第三次修订）**

- 系统设置标题层级统一（§3.4）：页面标题 `h2` → `h1`、分区标题 `h3` → `h2`，与业务页一致；分区标题 18px / 700 → 16px / 650，图标 36 → 32px。
- 7 个设置分区重复的分组标题样式（15px + 11px 说明）合并为一处，改为 14px / 650 + 12px，与业务页分区卡同档；分组卡圆角 `radius-xl` → `radius-card`，标题到内容间距统一 16px。
- 设置项标题统一 13px / 600；10 / 11px 的说明、提示、元信息全部提到 12px（`--mrr-font-size-xs` 是正文最小档）。登录页预览缩略图保留原比例，不在此列。

**2026-11-23（第四次修订）**

- 细节打磨（全局，两套调色板通用）：
  - 分页当前页由实心主色块改为主色浅底 + 深色字 + 1px 内描边，与导航选中态同一语汇，不再与主按钮抢注意力。
  - 表头字重 500 → 600；表格整体启用等宽数字，数值列逐行对齐。
  - 对话框标题 17px / 600 → 16px / 650（回到字号阶梯）；空态说明 14px → 13px。
  - 指标卡图标块 52 → 44px（字形 26 → 22px，窄屏 46 → 40px），视线先落在数值上。
  - 复选框圆角跟随全局圆角滑块。

**2026-11-23（逐页优化 · 第 1 批）**

- 用户管理：「创建用户」从筛选栏移到列表卡头操作区，筛选栏只保留查询 / 重置；删除 6 条 `!important` 局部覆盖（卡片上下边、卡头与分页分隔线、30px 页码、去焦点环），回到共享面板外观；只读字段改为与输入框同高（33px）居中；临时密码改用等宽字体。
- 权限管理：「角色」区补分区标题与角色数，权限矩阵改用 `MrrSectionCard`（标题、说明、图例放卡头）；「管理员权限说明」提示只在管理员角色卡显示；角色名 16px → 14px / 650，与分区卡标题同档。

**2026-11-23（逐页优化 · 第 2 批）**

- 记录管理：「批量下载」从页头移到表格工具条，紧挨勾选结果并显示「已选 N 条」；三项批次状态改用紧凑指标（`mrr-metric-grid--dense`），结果表上移；批次号等宽显示。
- 患者管理：9 个固定 `width` 列改为 `min-width`（原合计约 1240px，1366 宽屏操作列被挤出视区）；身份证号改等宽字体，掩码位逐行对齐。
- 档案装箱：视图切换与筛选字段之间加分隔线；「未确认」由危险红改为警示色（待办而非错误，与指标卡口径一致）；箱号链接字重 700 → 600。

**2026-11-23（逐页优化 · 第 3 批）**

- 历史影像识别（OCR 批次）：
  - 状态列由原始状态码改为 `MrrStatusTag`（运行中 / 已暂停 / 取消中 / 已取消 / 已完成 / 失败，未登记的码原样中性显示，原始码保留在 `title`）；只改显示，轮询与按钮判断仍用原始码。
  - 计数列右对齐、等宽数字，失败数 > 0 时标红；批次 ID、续跑游标、等待原因改等宽字体。
  - 行操作由最多 5 个默认按钮改为一组小号按钮，取消 / 回退用危险色区分，按钮名称与行为不变。
  - 预览区的「创建此范围的识别批次」靠右并以分隔线与说明分开；任务选择与「更多病案任务」并为一行工具条。
  - 回退预览对话框：前置说明改为警示提示条，操作按钮移到对话框底栏（原来在长表格下方）。
- 病案明细档案袋：7 处写死冷色投影改为 `--mrr-shadow-*`（暖色 / 暗色主题自动适配）；「档案列表」由 `span` 改为 `h2`，16px / 700 → 14px / 650，与上方分区卡标题同档。
- 病案扫描统计：已在本日第二次修订中改为共享表格面板与摘要条，本批未再改动。

**2026-11-23（逐页优化 · 第 4 批）**

- 新增共享字段说明表 `.mrr-field-grid` / `.mrr-field-item`（[field-schema.css](src/assets/styles/components/field-schema.css)）：数据导入导出页、数据集导入面板、患者导入弹窗三份重复样式（字段名列宽 148 / 128 / 112px 各不相同）合并为一份；字段名改等宽 600。三处导入校验结果改用 `.mrr-stat-tile`。
- 数据导入导出：只读字段说明由 `el-card` + `h3` 改为 `MrrSectionCard`（补 `h2` 层级与说明）；22 个只有占位符的筛选控件补 `aria-label`；数据集切换器的冷色悬停 / 投影改为跟随主题的令牌（`warm-flat.css` 中对应的临时覆盖已删除）。
- 数据关系工作台：病案详情的 5 张计数 `el-card` 改为卡内摘要块；当前病案标题改用 `--mrr-font-size-title-compact`，主档编号等宽；当前对象强调条 4px → 3px，与 OSS「当前任务」卡一致。
- OSS 迁移管理：检查项与日志筛选区圆角由 Element Plus 固定 4px 改为 `--mrr-radius-md`（跟随全局圆角）；日志筛选区补描边。
- OSS 文件浏览：页面只有页头 + 共享文件浏览组件，本批未改。

**2026-11-23（逐页优化 · 第 5 批）**

- 日志管理：自动刷新说明由页头操作区移到 `#meta`（与运行错误中心一致）；Request ID、客户端 IP、请求 URI 改等宽；耗时右对齐；详情里的 Query String / Request Body 代码块与运行错误中心同一外观（浅底、等宽、小圆角）。单测桩补渲染 `meta` 插槽。
- 运行错误中心：可点击的三张指标卡补悬停反馈（描边加深 + 升一档阴影），焦点轮廓圆角与卡片一致；模块名筛选按钮补 `:focus-visible`；错误编号、Request ID 改等宽。
- 病历访问审计：删除页头与明细卡头重复的导出按钮（同一导出，两处文案不同），只保留明细卡头的「导出当前明细」；身份证号、IP 改等宽，耗时右对齐。
- 运维诊断中心：全面体检的检查卡左侧状态条按结果着色（通过 / 警告 / 严重，3px）；图片来源诊断的条件区由无标题 `el-card` 改为 `MrrSectionCard`「诊断目标」，表单项底边对齐。

**2026-11-23（逐页优化 · 第 6 批）**

- 系统监控：数据质量摘要已在本日第二次修订改为 `.mrr-stat-tile`；监控聚合页的「服务可用性状态」由自写卡头 `el-card` 改为 `MrrSectionCard`（标题、说明、操作在卡头）。
- 接口响应分析：慢接口表数值列右对齐，P95（排序依据）加粗，方法与接口模板等宽；趋势图概览的 10 / 11px 小字提到 12px，概览数值等宽。
- 数据表浏览：两张无标题 `el-card` 改为 `MrrSectionCard`「选择数据表」「查询结果」；字段英文名等宽 12px；翻页栏上方加分隔线、统计说明等宽。
- 帮助中心：删除从未生效的页头局部样式（被 page-header.css 更高权重覆盖）；文档卡不再悬停上浮（卡片本身不可点击，§2.7），阴影改令牌；图标块 52 → 44px、标题 19px → 16px / 650，留白改 `--mrr-card-inset`。

**2026-11-23（逐页优化 · 第 7 批：独立页面）**

本批只做不改变结构与尺寸的样式收口；登录页与影像档案袋有大量逐像素 E2E 约束（login-layout / login-switch-spacing / archive-* 共 100+ 处计算样式断言），本批不改动，另立任务。

- 首页工作台：组件固定标签 9px、组件底栏与组件管理说明 10px 提到 12px；隐藏组件计数 10 → 11px（18px 徽标内）并等宽。
- 公共状态页：两处冷色投影改 `--mrr-shadow-xs`；摘要卡圆角 `2xl` → `card`、留白改 `--mrr-card-inset`；眉题、检查时间、图例、「进行中」标签 10 / 11px 提到 12px。分钟热力图的小时刻度 10px 保留（24 行紧凑网格，放大会挤压格子）。
- 身份证查询：写死的蓝色投影改 `--mrr-shadow-md` 并补 1px 描边（暖色 / 暗色主题下不再泛蓝光）；间距改令牌。
- 病案影像查询：页面卡片与下载进度框的黑色投影改阴影令牌；4 处写死圆角改为跟随全局圆角。浮在深色看图区上的类型选择浮层与图片说明条保留原黑色投影。
- 强制改密：眉题与密码强度提示 11px 提到 12px，间距改令牌。

**2026-11-23（逐页优化 · 第 8 批：登录页与影像档案袋）**

先对照 E2E 约束清单再动：登录外壳高度 628px、输入框 38px、标签距 8px、字段组距 16px、表单区上下 60px、切换动画逐帧位置，以及档案袋头部编号输入、类型浮层、全屏看图等均有像素级断言。本批只改不在这些断言路径上的元素。

- 登录页：仅改「客户端环境」浮层内的两类分组小标题 10px → 12px（浮层在登录外壳之外，不影响外壳高度与表单间距；浮层内两列字段的字号未动，宽度断言不受影响）。品牌区、表单区、底部版本徽标未改——已全部使用令牌，且处于高度 / 间距断言路径上。
- 影像档案袋：浮动工具条与空态侧栏的黑色投影改 `--mrr-shadow-md / -sm`；病案列表的编号与副标题、患者卡字段标签、快捷键分组标题 11px → 12px（这些组件不在 E2E 选择器内）。头部编号输入区、类型筛选计数、缩略图遮罩（深色半透明，用于图片上的文字可读性）保留原值。

**2026-11-23（共享组件动效与配色收口）**

- §2.9 新增 `--mrr-motion-stagger`（30ms）与 `--mrr-motion-attention`（900ms）；新增 `mrr-page-enter` / `mrr-live-pulse` / `mrr-value-update` 三个关键帧，只在共享组件内使用。
- `MrrPageShell` 区块依次入场；`MrrStatusTag` 进行中光圈；`MrrMetricCard` 数值更新提示；`AppLoading` 骨架改为令牌尺寸并补表头行。均遵守「只入场、不离场」「关闭动效后状态仍可读」。
- 图标块与状态胶囊配色收口到 tones.css：页头图标、分区卡图标、`MrrStatusTag` 改读 `--mrr-tone-*-soft / -border`，指标卡图标改为同一配方（10% / 22%）。此前四处分别写 8/9/16/18%，调色板对浅底与描边强度的调整（暗色 16% / 34%）到不了这些组件。对应的 `@supports not` 分支随之删除（令牌自带静态回退）。
- `MrrPageHeader` 新增 `size="compact"`（§3.3），13 个查询 / 列表 / 浏览页改用紧凑页头：card 模式下页头从 110px 降到约 64px（省出 46px，正好一行表格行高）。plain 模式、标题层级与插槽结构不变。
- 首页工作台小组件（§5.4 所在页面）：删除底栏「进入模块 → / 拖动调整位置」，入口暗示统一由头部箭头承担，悬停时箭头右移、图标块描边加深；标准卡恢复显示两行说明（原先为放下底栏而隐藏）。网格行高 132 → 116px，窄屏最小高度同步。拖拽、键盘排序、置顶与编辑逻辑不变。
- 表格刷新反馈（§5.1）：新增 `--mrr-motion-busy-delay`、`busy-indicator.css`、`MrrDataTablePanel` 的 `loading` / `result-key`、`useCrudList` 的 `resultVersion`。日志、运行错误中心、病历访问审计、患者、档案装箱五页由「每次查询整表换成骨架」改为「首次骨架、之后保留结果叠加进度条」；用户管理补上刷新反馈。表格 `v-loading` 遮罩去掉居中转圈，改为顶边进度条。
- UI 组件页新增「页头尺寸」（基础与导航）与「动效与刷新反馈」（反馈与浮层）两组示例：默认 / 紧凑页头实时高度对照与长说明折行；进行中光圈、数值更新提示、表格慢查询 / 快查询 / 首次加载三种刷新路径、区块入场重播。示例页头对读屏隐藏（每页只有一个 `h1`），E2E 补两条用例。

**2026-11-23（逐页优化 · 第 9 批：字号下限与键盘可达）**

- §2.4 新增「正文最小档 12px」与有意保留的小字清单，并以 `type-scale.test.ts` 锁定已收口文件。
- 查询诊断（档案袋查询失败弹窗）：18 处写死字号改为字号令牌，其中 5 处 11px（追踪标签、步骤编码、状态胶囊、耗时、样本说明）提到 12px；网格外间距改 `--mrr-space-*`；耗时等宽。
- 每日请求热力图：月份 / 星期刻度 10 / 9px、图例、摘要、浮层与空态 11px 统一提到 12px；摘要与浮层主值 17 / 18px 回到 16px 档并等宽；浮层写死的冷色投影改 `--mrr-shadow-md`（暗色 / 暖色主题不再发蓝灰）。
- 病案明细档案卡：编号、「已选中」、字段标签、页数单位 10 / 11px 提到 12px（含 `statistics-detail-typography.css` 的 `--folder-meta-font-size`）。
- 系统设置「应用配置」面板：调色板说明、强调色说明等 3 处 11px 提到 12px，其余 12 处 12 / 13px 改用字号令牌（数值不变）。
- 顶栏面包屑：可跳转层级由带 `@click` 的 `span` 改为 `RouterLink`（键盘 Tab 可达、Enter 跳转、支持中键新标签页），补 `:focus-visible` 轮廓；当前层级标 `aria-current="page"`，分隔符对读屏隐藏，外层改为带名称的 `nav`。

**2026-11-23（逐页优化 · 第 10 批：病案明细档案卡与扫描统计）**

- 病案明细档案卡改版（§1「工具而非展示」、§2.3 实色表面）：
  - 去掉卡面渐变、右下径向光斑和 5 个各自带底色、描边、图标的字段格子；卡面改为实色，叠层纸保留但改为静态错位，悬停只抬起卡面。卡高由固定 412px 改为随内容（约 270px）。
  - 信息层级：患者姓名为卡内 `h3`（16px / 650），科室与出院日期并为一行 13px，病案号 / 上架号为等宽 14px / 600 的定义列表，页数等宽。顶部 3px 科室色条改为常显（静态身份信号），颜色仍由科室档案袋配色设置决定。
  - 交互（§5.3）：整卡不再是 `role="button"`。选择由姓名处的真实按钮承担（`::after` 铺满卡面，整卡仍可点击）；病案号、上架号各有独立的复制按钮；与「查看影像」三者并列，不再按钮套按钮，读屏分别读出名称。
  - 去掉按病案号哈希随机分配的 5 种卡片色（违反「不用随机色映射」）；首帧用主色，科室配色加载后覆盖。科室配色改读卡片的 `data-department-name`，不再按「住院科室」标签文字反查 DOM。
  - 修正：每页条数计算用的网格间距写的是 18px，样式实际是 16px，列数临界点前 4px 内会算少一列、非末页出现残缺行；常量改为 16 并用测试锁定与样式一致。
- 指标卡色调只在有含义时使用（§2.2）：病案扫描统计、接口响应分析、影像访问审计去掉装饰性的 rose / green / amber / violet / teal；成功率（绿）、异常告警（红）、待处理（琥珀）等语义色保留。
- 扫描趋势图（`MrrDualAxisChart`，仅此页使用）：90 根逐日柱子 `barMaxWidth` 30 → 20、类目间隙 40%、圆角 6 → 3px，柱与柱不再粘成一片；折线 2.5 → 2px，逐日数据不再样条平滑（相邻两天骤降时样条会画出不存在的弧线）。

**2026-11-23（逐页优化 · 第 11 批：首页工作台）**

- 首页的主任务从“配置小组件”改为“查询病案影像”（§1「工具而非展示」）：
  - 新增 `HomeArchiveLookup`：病案号 / 上架号两个带可见标签的输入框 + 「打开档案袋」，校验与档案袋页共用 `getArchiveLookupValidationMessage`，病案号 ≥ 10000000 且未填上架号时标签显示「（必填）」，提示固定占一行，出现时版面不跳动；跳转到 `/archive/embed?bah=&sjh=`，由档案袋页按路由参数查询，首页不直接请求影像接口。编号输入等宽。
  - 右侧「最近查询」复用档案袋搜索历史（同一账号、服务端保存）：只列成功的查询，收藏在前、按时间倒序最多 6 条，每行为一个按钮（编号等宽、影像张数、时间）；读取中显示 3 行占位，无记录时给出说明而不是空白。只读，删除与收藏仍在档案袋页操作。
  - 无 `record:read` 的账号不显示该区域。
- 页头改为紧凑尺寸（§3.3），去掉英文眉题与「N / M 个小组件」徽标；说明改为欢迎语 + 本页用途。
- 小组件区改名「常用模块」，补 `h2` 分区标题与可见数量，「管理模块 / 调整布局 / 恢复默认」从页头移到分区标题右侧（它们只作用于这一区）。小组件本身的尺寸、颜色、拖拽、键盘排序与置顶逻辑不变。

**2026-11-23（逐页优化 · 第 12 批：影像档案袋搜索空态与侧栏操作区）**

先核对 E2E 约束再动：空态只有 `mock-mode.spec.ts` 断言 `.search-card` 圆角 > 0 与「住院病案」标题可见；`archive-code-input.spec.ts` 在查询后的 320px 侧栏里测量三个号码输入框不被截断（字号 ≥ 13px、位数徽标 ≤ 10px），并按 `input[name="archive-*"]` 与 `.search-card` 内的「查询」按钮定位。本批保持这些选择器与侧栏结构不变；全屏看图、分类浮层、平铺模式（`archive-type-select-layer.spec.ts` 等）未改动。

- 搜索空态（尚未查询，`archive-workspace.is-empty`）：
  - `ArchiveSearchBar` 新增 `labelled`：三个输入框上方显示可见标签，病案号 ≥ 10000000 且未填身份证号时上架号标签显示「（必填）」，下方一行写明查询规则（填其一即可 / 大病案号须填上架号 / 身份证号优先并列出全部病案），三个输入框以 `aria-describedby` 关联该说明。查询后的侧栏不启用：标签容器为 `display: contents`，网格与号码宽度和改造前一致。
  - 插画空态改为内联「最近查询」（最多 5 条，收藏在前，一次点击即按该编号查询）；右上「全部记录」打开原有的搜索记录对话框。外部访问与兼容模式没有搜索记录，仍显示原空态。
  - 「刷新」在尚未查询时隐藏（没有可刷新的内容）；头部「最近查询」弹层入口在空态隐藏，避免与内联列表重复。
  - 最近查询列表抽为共享组件 `ArchiveRecentLookups`，首页工作台改用它，删除首页自带的一份列表实现；悬停底色由外层通过 `--recent-lookups-hover` 指定。
- 侧栏底部操作区：原为 2×2 四个按钮，三个「选中」操作各自在文案里重复选中数，唯一不依赖选择的「下载病案（整份）」排在最后。现改为两排：上排「已选 N 张」+ ZIP / 打印 / PDF（可见文字收短，完整说明与进度放在 `aria-label` / `title`），下排整宽的整份下载。外部 / 兼容模式按原规则隐藏对应按钮，剩余按钮平分宽度；整个区域在没有任何可用按钮时不再渲染空的分隔线。
- 修正：PDF 按钮文案此前恒为「导出选中 PDF（N）」，而后台任务进行中 / 已完成时点击实际是取消 / 下载；文案现跟随任务状态（取消 PDF（后端生成 x/y）/ 下载已生成的 PDF），平铺模式工具条同步受益。
- 测试：`ArchiveSearchBar`、`ArchiveRecentLookups` 单测；新增 `archive-search-and-actions.spec.ts`（空态标签、必填提示、刷新隐藏、最近查询打开病案；底部操作区计数、禁用态、选择后启用、320px 内不溢出）。首页单测改用共享组件的类名。

**2026-11-23（对比度与可访问名收口）**

- 修复检测器实测的低对比组合（详见 §2.2 基线表新增行与 [contrast-baseline.test.ts](src/assets/styles/contrast-baseline.test.ts)）：
  - 占位符（`element-plus-overrides.css` 的 EP 三伪类与 `form-controls.css` 的 Fa 控件）不再叠 `opacity: 0.78`：muted 直接命中 ≥ 4.87:1，此前实测仅 1.8:1，暖色调色板下同样受益；select 未选态占位（`.el-select__selected-item.is-transparent`）并入同组并提权。
  - 顶栏「搜索」提示文字去掉 `/60` 透明度档；悬停态改前景色（按钮需带 `group` 类，`group-hover-*` 才会生效）。
  - 首页「置顶」徽标：主色自定义下「主色字 + 主色淡底」可跌破 4.5:1（默认主题 4.49:1），文字改前景色，身份仍由淡底承载；Chrome 86 下淡底回退 `--mrr-muted`。
  - `.el-input__count` 改走 muted；`.el-alert__description` 由 EP 按类型逐条设色（`.el-alert--*.is-light`，(0,3,0)），须逐型提权覆写为 muted（muted 在各 tone-soft 淡底 4.61–4.72:1），`.el-alert__title` EP 不设色、走继承，补一条前景色兜底。上述规则用 `body` 前缀抬过 EP 双类选择器，输入框图标（前缀/后缀/清除/下拉箭头）同样提权到 muted（此前清除图标 2.3:1）。
  - 登录页品牌区：kicker 与英文副标题改为 `color-mix(in srgb, var(--mrr-primary) 62%, var(--mrr-foreground))`——亮色下向近黑压暗（≈8:1）、暗色下向白提亮（≈6.7:1），Chrome 86 回退块内退到前景色；品牌区正文与页脚不再使用 muted 直压渐变（实测 4.46:1），改为前景色 0.72（亮 ≈8.1:1 / 暗 ≈7.3:1）。
  - 浏览器兼容拦截浮层（`public/browser_upgrade/index.css`）：橙底 `#ea580c`（白字 3.56:1）压深为 `#c2410c`（5.18:1），hover `#9a3412`（7.31:1）。该文件是静态首帧壳层，必须保留 `top/right/bottom/left` 四向 longhand 写法（`inset` 是 Chrome 87+ 特性，受众正是更老的浏览器），且不过 Lightning CSS 转译。
- 顶栏三枚纯图标按钮（全屏、页面刷新、明暗切换）补 `aria-label` 与 `title`；全屏与明暗切换的文案随当前状态（进入/退出全屏、切换为亮/暗色主题）。
- 顺带收口（有意扩大的一处，向后续维护者说明）：EP 复选框自带的回弹曲线 `cubic-bezier(.71,-.46,.29,1.46)` 违反 §2.9「不用弹跳」，颜色过渡改走 feedback 档令牌；EP 原第三段 `outline` 过渡被有意移除——焦点环瞬时出现，与 §5.2「焦点用 outline 即时可见」一致。

**2026-11-24（危险操作确认与身份证显式复制）**

- 历史未分类影像识别（ocr-batches）：行内「取消」是不可逆操作，此前一次点击立即执行。现与档案袋导出取消同一范式，先经 `actionDialog.confirm` 确认（警示类型，「取消批次 / 保持运行」，文案交代批次号与不可恢复后果），关闭确认框、Esc、遮罩点击均视为放弃。统一 `attempt` 包装从吞掉所有失败改为走仓库统一的 `getRequestErrorMessage` 中文映射（`utils/request-error-message`）：服务端返回中文 `message` 时原样透出，网络/超时等 axios 错误不再露出英文原文，一律映射为可读中文提示——夜班断网场景不再出现「Network Error」这类裸错误。
- 患者管理（patients）：身份证号「查看/隐藏」与「复制」拆成两个显式动作。此前开启复制设置时，点击号码会在切换显示的同时把完整身份证号静默送进剪贴板（可经云剪贴板同步出内网）。现在：点击号码只切换显示；复制由行内独立的图标按钮发起（`aria-label` 含病案号便于读屏区分行），成功反馈「身份证号已复制」；只开启复制、未开启显示时，号码不再渲染为可点击控件；无身份证号的行只显示 `—` 占位，不渲染查看/复制死按钮。
- 新增 E2E：`e2e/ocr-batch-actions.spec.ts`（取消确认两分支不发/发请求、服务端错误信息透出）、`e2e/patient-id-card.spec.ts`（显示与复制职责分离、剪贴板内容断言、仅复制模式渲染形态、仅显示模式不渲染复制入口、空身份证号行占位形态）。

**2026-11-24（档案袋类型筛选：0 计数类型默认收起）**

- 缩略模式类型筛选栏（`TypeFilterBar`）此前把 15 个正式类型全量平铺，未命中的 0 计数类型一律渲染为禁用灰项——高频页上形成「灰项墙」，操作员要在 15 项里视觉搜索，还容易误读为「没权限还是坏了」。
- 现在默认只渲染 `count > 0` 的类型；顶部摘要行显示「N/15 类有影像」说明收纳状态，右侧「显示无影像类型」开关可展开全部（分类整理时核对类型全集的场景仍可达），展开状态不跨病案记忆（组件不随查询重建，通过监听每次查询整体重建的 `typeStats` 引用变化复位，切换病案 / 刷新后回到收敛默认）；当前选中的类型即使计数归 0 也保持可见，不丢操作目标。摘要行仅在存在 0 计数类型时渲染。
- 全景模式（`archive-wall-type-select` 下拉）与勾选批量选择行为不变。
- 测试：新增 `TypeFilterBar.test.ts`（默认收敛、N/15 摘要与展开开关及其 aria-pressed/文案翻转、0 计数禁用态、选中类型恒可见、切病案 typeStats 重建后复位、selectType / toggleTypeSelection 事件透传）；旧实现上先行确认 3 项新行为断言失败（默认收敛、N/15 摘要与展开、选中类型恒可见），「无 0 计数时不渲染开关」在旧实现上恒通过、作为回归护栏；`src/views/statistics` 域 202 用例全绿。

**2026-11-24（用户管理查询反馈：删除读操作成功通知与人为加载延迟）**

- 用户管理每次「查询」此前必弹右上「查询成功：已加载 N 条账号与注册申请记录」toast（3.2s 存活、自研堆叠逻辑），并强制按钮转圈至少 320ms——全站唯一这样做的页面。读操作的成功通知是噪声：频率高了训练用户忽略 ElMessage（包括真正的失败提示），MrrDataTablePanel 的顶边进度条与 result-key 行淡入已构成「新结果到达」的完整反馈通道；320ms 人为下限单纯放慢高频操作。
- 现在删除 showQuerySuccessNotice、通知堆叠（restackQueryNotices/activeQueryNotices 等约 60 行）与 minDataLoadingDuration 补时逻辑；查询失败仍走原有 error 态与 AppError 通道，按钮忙态只反映真实的请求在途时间。
- 新增 E2E `users-query-feedback.spec.ts`：先热身一轮（固定 mock 编译与首次响应抖动，并等旧实现可能弹出的 toast 完全离场）后，忙态周期用页面内 MutationObserver 记录 `aria-busy` 翻转边沿（`performance.now`，测量不含 Playwright 协议往返——CI 慢环境下协议往返可 >100ms，会污染紧上界断言），断言 < 310ms（旧实现 320ms 下限必然超过）；toast 断言按文案收窄为「不出现含『查询成功』的 ElMessage」，从点击起 1.5s 轮询捕获（旧实现的 3.2s toast 在忙态翻回 false 前必已弹出，该窗口是回归检测窗口）。两组断言均先在旧实现上确认 RED（借 ui-polish worktree 的 mock 服务器复用验证，toast 捕获实测成立），实现删除后转 GREEN。


**2026-11-24（逐页优化 · 第 13 批：术语、空态与表面一致性）**

- 术语文案：记录管理页头描述删除实现层词汇「游标读取」，改为「结果分批加载、显示批次位置与已加载数量，不做总数估算」（措辞与页面实况一致：批次号 + 每批条数 + 当前批记录数，无字面「区间」）；UI 组件演示页 PatternExamples 同步改为一致措辞，不再传播旧术语；OCR 批次表「续跑游标」列改为「续跑起点」；统计表「CID」列标注业务含义「设备 ID（CID）」（依据 `vitepress-doc/internal/data-import/mr-statistics.md` 的字段映射，cid = 设备 ID）。
- OCR 批次空表改用共享空态 AppEmpty（compact），不再显示 el-table 默认「暂无数据」（§5.1「成功但为空」契约）；空态文案指向同页上方的创建入口。
- 监控页缓存命中率指标值缺失时不再残留「-%」（指标卡 note 与 PostgreSQL 明细两处），统一走 `formatPercent`：缺失显示「-」，避免被误读为「0% 且格式坏了」。
- 用户管理对话框表面统一：创建/审核注册/编辑此前使用 `mrr-vscode-glass` + `mrr-vscode-overlay`（`--mrr-popover` 表面 + 自定遮罩色），重置密码/禁用/临时凭据为全站默认对话框表面——同页两种质感。glass-surface.css 明确该效果仅限外观设置面板/导航搜索等既有入口、不扩展到业务表面，故移除这三处专属类，全页 6 个对话框回全站统一表面。
- 范围说明：统计页「年份下拉与日期范围双控件合并」「监控『严重数据异常』指标卡跳转异常样本」属于交互结构改动，不在本 P3 批次内，另行立 Issue。

**2026-11-24（逐页优化 · 第 14 批：监控时间线、口径徽标与报障引导核查）**

- 监控页分区最后成功时间：`lastRefresh` 只在全成功时更新，部分失败持续时页头恒显「上次完整刷新 --」，运维无法区分「数据 3 分钟旧」和「从未成功」。现在页头在没有完整刷新记录时显示「尚未完成过一次完整刷新」，有记录时保留原「上次完整刷新 HH:MM:SS」语义；部分失败的告警描述追加分区级时间线——曾成功过的分区显示「X上次取得数据 HH:MM:SS」，从未成功过的分区显示「X本次会话尚未取得过数据」，7 个分区（健康状态/运行时间/内存/系统信息/数据库概览/数据质量摘要/数据质量明细）与请求顺序一一对位，同轮刷新统一取一次时间戳；时间格式化对齐全站规范 `toLocaleTimeString('zh-CN', { hour12: false })`。既有断言（/上次(?:完整)?刷新/、标题「本次监控刷新未完整完成」、12:00:00/12:03:00 时间戳、原句「未取得新数据，相应区域可能显示上次读取的值。」）全部保留；新增 E2E 覆盖「从未完整刷新不再恒显 --」「分区级两分支文案」「恢复后既有语义完整」与用例 1 补「上次取得数据」分支断言。
- 用户管理指标卡口径徽标：`MrrMetricCard` 新增可选 `scope` 口径（类型 `MetricScope` 导出于 `types.ts`），label 行右侧渲染「本页/全库」胶囊徽标（`--mrr-muted-foreground` 在 `--surface-alt` 上明暗主题均 ≥4.5:1——弱化档 `--text-tertiary` 亮色仅 2.86:1 不可用；12px 走 `--mrr-font-size-xs` 令牌，无裸字号）。四卡数据来源核实后全部标注「本页」：「已启用」的计数实为当前页筛选结果，若按原计划标「全库」恰是本功能要防的口径误读（远程复核拦下）；其 note「系统共 N 个账号」在筛选条件下同样不诚实，改为「当前条件共 N 个账号」（服务端按当前条件返回的总数）。`e2e/user-filter-labels` 增哨兵断言：四卡 `data-scope="page"` 计数为 4、「已启用」note 含「当前条件共」（light/dark 双主题）；组件单测覆盖三类形态（page/total/未传不渲染）。真正的全库启用数需要后端统计接口，本批以诚实标注收口，接口需求另行立 Issue。
- 失败路径报障引导核查：全站 RequestId 暴露点逐点核对「展示 + 报障引导」两要素。`ArchiveQueryFailure`（追踪编号 + 复制 + 引导）与 `ScanQueryDiagnostics`（诊断 + 跳转日志）两要素齐备；日志/运行时错误/审计/运维中心页面中 requestId 是管理员与审计视角的检索数据，不属报障对象；通用 `AppError`/`request-error-message` 不渲染 ID，不构成「展示无引导」缺口。唯一缺口是全局兜底 toast（`showGlobalError`）：展示「（请求 ID：xxx）」但无引导，现改为「（请求 ID：xxx，报障时请提供给管理员）」，无 ID 的纯网络错误保持纯消息不加引导；该路径仅在无页面级 catch 的兜底触发，不产生双 toast。新增 `global-error-toast.test.ts` 正向（有 ID 含引导）与负向（无 ID 不含「请求 ID」与引导、退化为纯消息）用例，RED→GREEN。页面级失败面板统一展示+引导属通用错误组件改造，不在本批，记录待后续 Issue。

**2026-11-24（浏览器升级拦截页恢复聚焦轮廓）**

- 浏览器升级拦截页（`public/browser_upgrade/index.css`，零转译静态壳层）此前 `:hover`、`:focus-visible` 一并 `outline: none`，违反 §5.2「焦点用 outline 即时可见」——该页是不满足 Chrome 86 基线用户的最后可视通道，键盘焦点被抹掉即失能。现拆分：hover 仍去轮廓但经 `:not(:focus-visible)` 让位键盘焦点（键盘 Tab 聚焦后指针再悬停同一按钮时环不消失，WAI/GOV.UK 惯例去轮廓必须排除键盘焦点；<86 该条含 `:not(:focus-visible)` 整条丢弃，hover 底色与改前持平、改前该规则组在 <86 同样不生效，无劣化）；`:focus-visible` 恢复 `2px solid #c2410c` 轮廓 + `outline-offset: 2px`（两属性 Chrome/Edge 老内核均支持，无 chrome86 风险）。环色不用 currentcolor 而定死 `#c2410c`：主按钮 `.button-primary` 文字为白（`color: #fff`），环画在按钮盒外落在 `.browser-compat-content` 白底上，currentcolor 会白环白底 1:1 不可见——定色与文件既有 accent 一致、对白底 5.18:1，亦是仓库既有惯例（`RegisterFieldLabel.vue` 定色 outline 而非 currentcolor）。由 `public-static-files.test` 两面锁定（存在非 none/0 轮廓的 `:focus-visible` 规则 + 任何 `:focus-visible` 块无 outline 重置残留，`:not()` 内嵌豁免），与 chrome86 门禁同文件的静态层哨兵，RED→GREEN。兼容事实：`:focus-visible` 伪类本身是 Chrome/Edge 86+、Firefox 85+、Safari 15.4+，不足 86 时未知伪类导致整条规则丢弃、由 UA 默认焦点环兜底（非「最后可视通道」在 <86 由本规则生效——该通道在 <86 由 UA 兜底）；拦截层受众 Edge 86-110 / Firefox 85-113 / Safari 15.4-16.3 均支持，修复对受众大多数真实生效。

### 业务页面同类交互一致性补充（V1.2）

- 常规列表查询/重置使用 MrrFilterActionButton 和中性按钮；写入、导出、批量下载等主要任务按明确主次使用 primary。已建立真实请求反馈模式，使用者不得为高频查询补足人工等待；原有动画反馈模式暂保留兼容。
- 有可见标签的筛选字段（原生标签、EP 网格表单）统一 12px/600、18px 行高、主要文字色、4px 间距；复选框仅保留一个原生可访问名称。紧凑无标签布局仍需可访问名称。
- 同类列表页采用统一 MrrPageHeader 与英文业务眉题；可随说明或元信息换行，不用固定高度裁切。
- 同语义查看操作使用 MrrTableActions 的 eye/primary，窄屏进入更多菜单。不同任务的专用操作布局保留。
- 五项指标用 mrr-metric-grid--five 均衡排布，不影响其他数量的指标；网格筛选 601–1100px 双列、600px 以下单列，日期范围占整行，不隐藏已生效条件。

### 2026-11-26 · 用户列表信息层级

有完整分页总数的业务列表不重复显示卡头数量；保留单一底栏总数，桌面左侧总数与右侧分页操作分组。单页不显示跳页输入，多页保留。用户身份将用户名与显示名在头像旁分层呈现，搜索框优先分配剩余宽度，枚举筛选按内容尺寸约束。角色为中性信息，全部凭据与账号状态统一使用 MrrStatusTag 浅色背景、细边框及语义点；账号状态独立显示，时间等宽数字。保留固定操作列、权限、申请信息及原查询参数，窄屏使用既有共享布局。先在用户管理验收，不直接全站替换。

### 2026-11-26 · Quiet Enterprise UI：克制型业务表格

本项目自己的可选表格视觉语言，不是第三方设计系统的官方名称。参考 [IBM Carbon Data Table](https://www.carbondesignsystem.com/building-blocks/core/components/data-table/guidelines)、[Atlassian Spacing](https://atlassian.design/foundations/spacing)、[SAP Fiori Responsive Table](https://www.sap.com/design-system/fiori-design-web/v1-108/ui-elements/responsive-table/responsive-table-content-formatting-cheat-sheet)。

- **单一表面**：MrrDataTablePanel 的 appearance="quiet" 统一卡头、表头、分页表面色；表格铺至卡片边界，去掉内层圆角、重复分隔和表格末行重复边线。通过行分隔、字号和留白而非嵌套色块建立结构。
- **共同关键线**：标题、搜索区、首列表头/数据与底栏数量共用 card-inset（窄屏 compact）。表头36px、普通双行身份记录52px，内容复杂自然增高，固定操作列保留。搜索宽度最大480px，枚举筛选144px，操作相邻；创建等主要写操作可独立置于同一工具栏最右侧，与查询/重置同高，宽度不足时自然换行并保持右对齐；避免横向溢出。
- **语义克制**：身份头像中性32px圆角方块；用户名600字重、显示名12px次级字。角色使用普通正文；正常凭据及启用状态使用绿色完整状态标签，异常沿用原语义标签；同类状态保持同一外观结构。仅创建按钮使用实色主色。
- **同一交互语法**：MrrTableActions appearance="quiet" 的普通行内编辑及更多使用同尺寸、无底色图标，悬停/键盘聚焦出现浅底，危险和审核语义仍保留；不替换权限、确认或菜单合同。
- **单一总数与渐进披露**：分页总数在底栏左侧，导航在右侧；仅多页显示跳转。不删除申请信息、拒绝原因、最近登录或任何业务字段。
- 此版仅用户管理启用，其他共享面板及行操作保持原默认外观；需维护者确认并按业务风险验收后再推广。

### 2026-11-26 · 无标题列表与布局稳定性

单一主列表在页面标题已充分说明用途时可省略可见分区标题（MrrDataTablePanel title 可选）；必须保留可访问区域名。quiet 无标题面板的筛选区顶部使用16px、窄屏12px实际安全留白，保留原圆角裁切和焦点环，不通过隐藏焦点或全局 overflow visible 修复。用户管理四张摘要卡始终存在，首次加载/失败显示 —，重新查询时保留上一份成功数值，成功空结果显示0。指标仍仅按当前成功加载页统计，不请求全库聚合。避免基于结果计数隐藏整组卡片或改变工具栏纵向位置；表体可随内容自然变化。其他有标题分区保持原视觉，其他历史零值收纳规则后续按业务验证后再治理。

### 2026-11-26 · 轻量分页与行操作菜单

用户列表分页使用 Element Plus 原有分页合同及 slot，页大小以无边框文本按钮展示，按10/20/50/100循环切换，返回第一页并只发一次查询；可键盘激活，悬停说明下一档。桌面页码及箭头点击区域28px、箭头字形12px，窄屏导航区域32px。quiet 行操作的 teleported 菜单使用公共 menus.css，内容自适应宽度（不设固定最小宽度，左右各约13px留白，最长项决定菜单宽度，视口限制内长文字自然换行）、32px基础行高（窄屏36px）、13px正文、16px图标、统一圆角与浅阴影，无浮层尖角；普通操作中性，危险操作保留红色及语义悬停背景，禁用操作降低对比且不可触发。重置密码的风险由原确认弹窗表达，仍需管理员密码；禁用仍需确认，不改变权限及业务语义。其他默认外观不变。

### 2026-11-26 · 表格长文本渐进披露

用户申请信息仅展示单行摘要，优先申请说明，回退联系方式、拒绝原因、申请时间或注册申请标识；超出单元格可用宽度用省略号，不按字数截断原始数据。摘要为可键盘访问的轻量文本按钮，展开图标保持可见。点击复用 MrrDialog 只读详情，分区展示身份、状态、联系方式、申请与审核时间、完整申请说明和拒绝原因；保留换行、长连续文本换行和弹窗内部滚动。管理员创建且无申请信息的账号继续显示普通文字。不得把查看详情与审批写操作混合，保留原权限及确认流程。

### 2026-11-26 · Quiet 表格行背景连续性

普通列与固定列使用同一行级背景变量，静止、悬停、斑马纹、选中状态遵循同一语义优先级（选中高于悬停）。固定列保持不透明以遮挡横向滚动内容。Quiet 表格取消单元格独立的背景色过渡，避免不同初始背景及绘制层导致过渡时颜色断层；按钮自身悬停与键盘焦点反馈不变。其他默认表格不改变。

### 2026-11-26 · 用户状态一致性与申请排序

数据量增大后恢复全部账号/凭据状态的公共 MrrStatusTag 外观，不局部剥离正常/启用标签。申请摘要按钮及内部文字容器统一左对齐，普通来源文字与摘要共享单元格内容起始线，保留省略和详情入口。Mock 列表按正式 AuthUserMapper 既有契约在分页前排序：待审核优先、申请/创建时间倒序、ID 倒序；前端不重排当前页，不改变后端查询。

### 2026-11-26 · 用户操作列与审核状态转换

所有可管理用户行固定96px操作列、一个铅笔与一个更多入口，窄屏亦保留；铅笔按状态打开审核、恢复待审核或编辑，更多菜单承载相应次级操作。已拒绝申请恢复使用专用 POST registration/reopen，不直接启用；确认后重新进入待审核并刷新第一页，保留申请、上次拒绝原因与凭据，须再次审核。已禁用账号通过普通编辑预选启用并保存。待审核/已拒绝不得通过通用编辑或禁用绕过审核，权限与本人保护不变。公开静态演示继续禁止真实账号审核及恢复写入，浏览器测试使用隔离模拟响应。

### 2026-11-26 · 注册申请弹窗归一

申请详情、审核注册申请、恢复注册申请使用同一个既有 MrrDialog 实例与模式状态，不新增弹窗组件，底层仍为 Element Plus。共享双列 review-summary（用户名、名称、状态、联系方式、申请时间、已有审核时间、申请说明及历史拒绝原因）。仅审核显示授予角色及通过/拒绝，恢复显示风险提示与确认，详情只读。采用公共 overlay-shells.css 的可选 business 几何：540px上限、卡片底色、16px标题、桌面20px内容对齐线、窄屏16px、完整底栏、内容内部滚动；使用既有令牌，其他 MrrDialog 外观不变。确认用主色，拒绝用危险色；提交期间锁定关闭与重复提交，保留原 actionDialog 拒绝原因验证、权限、API 和恢复待审核语义。

### 2026-11-26 · 全站业务弹窗与分页反馈

普通业务 MrrDialog 默认 business 外观、水平/垂直居中，540px 默认宽度（允许业务显式宽度）；直接 ElDialog 使用同一公共外壳与原生 align-center。标题、正文、底栏统一对齐线，长内容在正文滚动，固定标题/操作区。ActionDialog 复用 MrrDialog，保持队列、取消、校验和层级；危险确认可显式使用 danger。用户管理其余弹窗复用已有封装。个人设置、导航搜索保留 custom 外观；导航搜索保留命令面板顶部定位，抽屉不变。
分页页码统一 4px 间距；原生 jumper 采用无边框数字的静止态，点击或键盘聚焦显示输入反馈，保留原生跳页校验；窄屏与页码同一导航区，允许页码换行。返回顶部图标 16px，点击区域及隐藏计时/键盘行为不变。

### 2026-11-26 · 分页数字排版与大量页码

取消 Element Plus 默认16px项间距与公共布局叠加，页码4px间距，桌面功能组12px间隔（8px边界+4px布局间距），统一字号令牌与等宽数字；长页码自然扩展。跳页标签间距2px，预留5ch+8px数字空间，无焦点无输入边框。用户管理桌面 pager-count=7、窄屏=5，原生省略号另占最多两个位置；保留首尾页、原生跳页范围及键盘操作。360px及以下跳页独立换行，其他页面共享间距但保留原分页数量。无新增组件。

### 2026-11-26 · 用户列表序号

用户表格最左侧使用 Element Plus 原生 index 列，最小64px、数字居中、次级文字色及等宽数字，随序号位数扩展。序号为当前筛选结果的跨页位置而非用户ID，使用实际成功加载页的偏移量；查询、重置及每页条数变化后从第一页重新编号，不改变业务排序。

### 2026-11-26 · 业务表格列宽语义

按字段性质分配宽度：序号、选择、短编号、状态、日期时间、数量和操作列采用稳定宽度；申请说明、文件名、目录、请求路径、错误摘要等主要长文本优先使用 min-width 分配余量；无明显长字段的统计表按多列均衡分配。新限制宽度的列保留安全展示与省略提示，患者身份证号预留显示/复制空间，不新增暴露脱敏数据的提示。居中首列不继承非居中首列的额外左内距。窄屏保留原生内部滚动及固定操作，不改接口或业务顺序；专业动态表保留独立宽度契约。

### 2026-11-26 · 用户管理回归公共表格外观

用户管理不再采用独立 Quiet 面板/行操作外观，恢复其他业务表格的默认外壳、主题表头和行高、交替行底色、独立用户名与显示名称列及圆形头像。用户名168px、显示名称132px，申请说明仍弹性且单行可展开。保留无重复计数、创建入口、连续序号、统一审核操作和原生分页微交互。原固定列悬停同步行背景规则从 Quiet 提升为 MrrDataTablePanel 共用交互契约，保留斑马纹与选中状态，不恢复已解决的背景断层。不改变后端及业务权限。

### 2026-11-26 · 用户表格与行操作外观独立

用户表格继续使用公共默认面板与斑马纹；行操作独立选择现有 MrrTableActions quiet 外观，透明按钮、独立 hover/focus、紧凑无箭头内容宽度菜单及危险色不变。用户筛选工具栏已由公共面板留白分隔表体，局部去掉嵌入筛选栏底部边框，保留12px表格上方间距；其他页面原分隔线不变。

### 2026-11-26 · 普通页码与游标底栏统一

公共 MrrDataTablePanel 默认内嵌筛选通过继承变量取消重复底部线和留白，独立筛选栏保持原样。普通分页底栏共用 28px 桌面、32px 移动高度、4px 页码间距、左侧总数及右侧导航；原生每页选择器使用轻量透明外观，保留直接选值。MrrCursorPagination 使用同尺寸无边框箭头、当前批次/页号、左侧真实结果摘要；扫描记录每批数量沿用用户管理的文本轮换方式。游标不虚构总数、末页或随机跳页。档案袋和档案列表共用 MrrDataTablePanel，实际内容宽度仍用于整行页大小计算，列表内部滚动、选中行与普通固定列共用行背景契约。OSS 迁移任务与日志使用公共面板，数据库及文件浏览复用游标导航。专业影像导航不机械替换。

### 2026-11-26 · 分页紧凑排版

桌面顺序统一为总数、上一页、页码、下一页、跳页、每页条数；游标批次条数同样置于末尾。Element Plus 原生 sizes 选择器按实际文本宽度收缩，箭头间隔4px、字号12px；原生 jumper 文字组零额外 gap、输入内距2px，现代浏览器 field-sizing 自动适应数字位数，旧浏览器保留固定宽度回退。窄屏保留原两/三行网格及可用点击面积。

### 2026-11-26 · 条数下拉与可达页跳转

取消用户管理和游标分页的文本轮换方式，统一使用真实 Element Plus 选择器，条数置于最右。普通分页使用真实总数及原生 jumper；扫描记录、数据表浏览和 OSS 文件浏览仅跳转到已有游标指向的页或已知下一页，越界明确提示且不发请求，不虚构末页或总数。Nginx 文件浏览以返回的总条目和 offset/limit 为依据跳页。数据表浏览条数选项受注册表上限约束，成功后提交新条数与第一页，失败保留旧结果。病案明细列表支持显式选择条数，档案袋仍按宽度整行计算，切换回来恢复自适应。专业影像核对、批量审核和固定大小文件浏览不机械套用普通分页；后两类不新增可变页大小。

### 2026-11-26 · 分页 UI 组件归一

普通与游标分页统一实际使用 Element Plus ElPagination；MrrCursorPagination 仅作数据协议适配，不再包含分页控件的独立 CSS 或自绘控件。页码、选中态、箭头、跳转、条数选择及桌面/窄屏尺寸均由 assets/styles/element-plus/data-display.css 统一管理。游标以已知可达页数传入 page-count，不将其作为总条数或真实总页数，越界跳转在原生输入提交前拦截且不发请求。固定容量存储浏览保留业务限制；不改变后端查询协议。

### 2026-11-26 · 业务列表统一序号

普通记录列表、可排序结果列表和多行管理子表统一采用 Element Plus type=index，由 utils/table-sequence.ts 的 tableSequenceColumn 提供序号、居中、64px 最小宽度及随实际最大序号扩宽；样式集中于 data-display.css 的 mrr-table-sequence。选择列保留最左、序号紧随其后；普通分页依据实际已加载页码/条数连续编号，游标依据历史实际返回行数累计，筛选/切换条数重置，旧结果保留时不得提前重编号。无分页表按当前显示结果编号；文件浏览器页内排序/筛选，按当前显示页从1编号。排名、导入源行号、Manifest分段和权限矩阵不重复添加序号；编号只用于展示，不参与业务标识、排序请求、选择、导出或持久化。

### 2026-11-26 · 表格状态与控件防溢出

状态列统一 class-name=mrr-table-status-column，不对完整状态控件套用 show-overflow-tooltip；状态标签最大宽度不超过单元格内容区，已知文案优先单行，未知长文案完整换行，圆点固定6px。普通文本保留原生省略及提示。扫描记录与OSS迁移共享 constants/migration-status.ts 的文案和色义，原始状态码不变。文本与复制操作使用 mrr-table-inline-content 布局，只有文本收缩，按钮不收缩；长文本链接使用 mrr-table-text-link 并保留完整 title。禁止全局 overflow:visible 或统一放大所有列宽。

### 2026-11-26 · 页面级视觉质量集中深化

以检查点 88bf1b47 为基线，保持普通表格、分页、序号、状态标签规范和影像工作台不变。页面块间距统一20px（窄屏16px），壳层内容从起始位置排列，分区标题/后缀允许自然换行。共享表格工具栏允许子项收缩，不裁切操作；MrrFilterBar 使用实际根容器宽度，低于560px自动换为纵向，查询及高级筛选的原语义不变。指标网格最小列宽使用令牌且不大于容器，运维核心四指标区采用数值/文本层级并平衡布局；数据关联/OSS迁移网格按可用空间收缩。统一字体族、分区标题/标签字重、指标字号、图表坐标及图例字号令牌，ECharts tooltip约束在图表内，加载遮罩随明暗主题，系统动效开关及操作系统减弱动效均生效。只读详情采用原生 ElDescriptions vertical 与 mrr-detail-descriptions 统一视觉，标签在上、数值在下，长字段完整换行；记录、日志、审计、运行错误、OSS任务详情使用同一规则，不改编辑表单的提交或权限。记录详情文件名、目录、MD5独占整行，窄屏单列。工具栏移除会淡化操作的整体渐隐遮罩，面包屑仅在空间不足时截断文本，粘性顶栏获得键盘焦点时显示，页面区块入场最多两档延迟。

本批新增 UI 几何、长字段与导航回归测试及图表主题单测。优先查实际DOM及截图，不以全局裁切掩盖缺陷，不增加重复控件、第三套主题或影像业务能力。

### 2026-11-26 · 复杂页面构图与编辑表单

以8555ba5c为基线。运维总览按当前运行状态、核心指标、待处理问题与依赖检查、后端运行与导出任务、历史/容量及存储网络信息组织；桌面两个独立纵向栈，窄屏依次呈现，不以等高空白强行对齐。告警不隐藏，保留原操作、权限及接口。历史图表使用可见小标题、紧凑图例及边界，多个系列可滚动图例，单系列不重复图例；不补零。关系卡取消固定描述留白，覆盖率、数量及统计来源分层；已知状态中文显示并保留原码title。

新增显式 opt-in mrr-edit-form 及 mrr-edit-form--paired：原生ElForm校验不替换，真实容器最多两列，每列最小190px（不足则单列），完整字段与小节标题独占整行，标签置顶、错误信息参与文档流、数字单位独立。用户创建/编辑、密码重置、患者编辑、OSS创建任务使用；筛选栏、登录、系统开关、其他未迁移表单不受影响。患者三组字段不改变保存契约，OSS保留全量迁移确认和任务禁用条件。

扫描统计范围在完整日期之间换行；类别保留完整日期，轴显示月日，右计数轴minInterval=1，保留原序列、最近90个有数据统计日的初始缩放和全部已返回数据摘要，不声称动态计算当前缩放窗口。普通表格与分页、独立影像工作台及现有主题不变。

### 2026-11-26 · 设置、监控与全站反馈质量

以6856b202为基线。设置侧栏按常规、业务与档案、安全与运行、个性化分组；保持原分类键、搜索、跳转及确认保存语义。设置状态区明确读取、修改、保存、旧数据和已同步；首次未加载只显示骨架或错误，不呈现可写默认值。科室配色服务器写入失败标为本地保存，可显式重试，不将其当作同步成功。OCR 首次加载/读取失败同样明确区分。系统标识字段按实际容器最多两列。

监控分区以各自最后成功取数作为显示依据，从未成功不展示假零值或健康状态，保留已有旧值及失败说明；数据库健康不以应用健康替代；连接上限未知时不绘制比例。监控纵向描述使用紧凑变体。响应分析趋势及排行改为完整宽度区块，表格局部滚动，耗时折线不平滑；刷新失败保留真实上次结果，注明最近365天统计与折线默认16个记录日的区别，热力图首个不足以容纳标签的月份省略标签而非数据。日志筛选说明只描述草稿时间范围，不暗示已提交。

档案装箱、首页小组件、OCR范围表单显式接入mrr-edit-form及多列变体。AppEmpty/AppError使用公共间距/字号、长消息换行；AppLoading轨道不超过容器，保留动作及原生语义。禁止通过隐藏全局溢出遮盖布局缺陷。

逐页复核按[隔离矩阵说明](ENGINEERING.md#本地逐页与筛选栏复核)运行。检查标题、主区域、目标路由、控件名称、主题、分段选项、输入提示与容器边界，另行核对交互、失败态和现场显示。

### 2026-11-26 · V1.2 UI候选精修

基线dd54fee9。显式图表语义色使用mrrChartColorToken延迟至applyMrrChartTheme解析，保持原始数据与调用方自定义颜色；折线图可滚动图例、完整日期提示及可选最小刻度，响应分析提供16/90/全部记录日显示范围，不修改365天请求契约。保留既有图表自动适配与动效开关。

档案浏览、登录支持、访问安全重复设置行布局归入UnifiedSettingsPage作用域：64px最小高度、长文案换行、控件不压缩。安全及档案开关补充可访问名称，外链区以实际同步状态说明生效范围。公共浮层底部操作允许换行，不改变业务确认及移动端布局。展厅增加原生编辑校验、批量选择、图表范围/空态及字号令牌示例；编辑关闭恢复实际触发按钮焦点，不写业务数据。

验收保持Mock与隔离测试边界。局部归并不等于全量CSS去重；不得仅凭页面首屏截图判断所有抽屉、状态或真实浏览器兼容性。

### 2026-11-26 · 高精度视觉与候选收口

基线 da556bdb。卡片表面、描边与文字由 element-plus/data-display.css 桥接到语义令牌，避免按需暗色样式覆盖；暗色表格交替行使用 --mrr-table-stripe-bg，不调整列宽、行高、固定列及分页。状态、指标图标与图表使用 tone-*-ink 前景令牌，与主操作填充色分离；暖色调色板保留自身语义色，Chrome86 不支持的动态颜色沿用静态回退。图表颜色交由 chart-theme.ts 解析为可供 ECharts 使用的颜色值，提示浮层使用真实主题表面。主题重绘仅在同一 option 时保留缩放/图例选择，新查询及主动范围切换保留调用方默认值；双轴图例可滚动且提示按各轴单位展示。

记录管理批量操作显示实际选择数，无选择或列表读取时禁用；不修改下载接口与选择语义。病案档案袋长姓名、科室、编号可折行，不改变整行排列及分页算法。关系卡使用同一卡面，主档标题自然换行。影像浏览、分类、OCR 的既有安全契约不改变。

发布门禁：截图几何、语义颜色实测、全量前端单测、双浏览器重点业务回归及隔离 PG16 专项均应保留证据；静态兼容检查不能替代实际旧浏览器及医院终端验收。禁止为通过测试而放宽 OCR 身份/权限断言。

2026-11-26：设置搜索补测最初14/15；首次配置尚未挂载时搜索锚点丢失，改为等待加载结束、检查导航序号与当前分区，原焦点/滚动断言不变，Chromium/WebKit复验2/2。其余14项控件通过。

### 2026-11-26 · 业务筛选工具栏统一

以 02ca32c9 为基线。普通业务列表复用 MrrFilterBar、MrrFilterActionButton、MrrDataTablePanel 和原生 Element Plus，不新增平行工具栏组件。公共栏负责布局与动作分区，页面仅提供字段、语义宽度、条件和业务回调；查询与重置放在 #actions，新增、导出等独立动作放 #business 并靠右，额外条件放 #advanced。普通内联字段默认 144px，编号 160px，关键词 280–360px，日期 300–360px，日期时间约 380–420px；沿用实际主题的控件高度令牌（默认33px、gr8r 30px）、8px 横向与12px 纵向间距，查询动作至少72px。编号保留输入内真实关联标签，其他字段以可访问名称及占位文本说明；不以占位文字代替可访问名称。

宽屏字段与查询组共享换行流，中等宽度允许自然换行，依据真实容器测量在不足560px时双列、不足280px时单列；关键词、日期范围及完整表单项按空间独占一行。动态数据库字段保持明确的 labelled grid 模式。专用身份查询、影像工作台侧栏、即时过滤和危险操作不强制转入普通列表布局。禁止逐页复制普通筛选宽度、间距或动作对齐 CSS。

高级条件已填写数量与最近成功返回列表的已应用数量分开显示；折叠不清空条件，响应世代检查后才更新已应用快照，权限拒绝/失败不虚构成功应用。记录查询保留未提交条件、游标和前导零；日期浮层沿用现有配置，文本 Enter 不干扰输入法组合。数据交换只保留重置与原有导出，不虚构查询动作。

筛选栏按[隔离矩阵说明](ENGINEERING.md#本地逐页与筛选栏复核)运行。使用合成数据，在 1920、1440、375 和 320px 检查可见控件边界与重叠，记录实际高度。

### 2026-11-26 · 筛选默认收起与操作按钮精修

高级筛选首次挂载默认收起，使用稳定的“高级筛选”文字及方向箭头；有填写值才显示数量，折叠保留条件与成功应用反馈。工具栏查询、重置及业务动作统一使用 control-height、control-radius、button-padding-x 等现有令牌，默认主题33px、gr8r 30px。新增/导出等工具栏业务动作采用原生 primary plain 与语义 ink、细边框，保留可读的明暗主题、悬停和禁用状态，不改变对话框确认按钮。宽屏业务操作仍靠右，窄屏查询和业务操作在可用空间允许时共用一行，极窄时自然换行。

### 2026-11-26 · 系统设置工作区布局精修

设置目录采用独立208px卡片，四个分类组共享导航样式和选中色。桌面长页面使用容器内 sticky 目录与分区命令区，普通设置的重新加载、恢复默认、保存，以及OCR、运行参数、科室配色的原保存命令统一归当前分区头部；宽内容区标题和命令并排，中等宽度自然换行，窄屏取消固定，保留页面滚动和分组分类下拉。分区图标固定40px并居中，普通表单最多双列，短选项避免无意义铺满。搜索定位考虑实际固定头高度，键盘方向键/Home/End移动目录焦点，Enter激活；切换后恢复触发器焦点并避免停在旧分区的滚动位置。共享服务器草稿跨分类保留，在自管/自动保存分区显示独立待保存提示；不修改写入契约、确认及权限边界。外观尚未确认同步时不承诺全站同步。

### 2026-11-26 · 设置分区外框等宽

分区头与主体使用同一 minmax(0,1fr) 拉伸轨道，普通分区的根容器和一级卡片应共享左右边缘，不在各分区独立限制外框最大宽度。全局页面宽度仍由 MrrPageShell 控制。内部字段根据内容设定合理宽度：外链添加表单最大960px，名称最大280px，URL吸收剩余空间，按钮按内容定宽，容器不足720px时双列并将按钮移至下一行、不足440px时单列；外观选择项和说明保留现有内部宽度。外链卡片使用公共表面与描边令牌。

### 2026-11-26 · 设置分区头部取消吸顶

按实际使用反馈，撤销此前右侧分区标题及命令区的 sticky 布局：两者随内容自然滚动，不覆盖表单、卡片或其交互控件。仅桌面适用宽高条件下的左侧分类目录保留吸顶。搜索定位仅考虑应用壳层高度，不再额外计入分区标题高度。保留分区外框等宽、保存入口和草稿保护，不新增悬浮保存栏。

### 2026-11-26 · 科室配色设置与默认预览

科室档案袋配色复用普通 setting-section / setting-group / group-heading 分组，避免重复分区标题和空态大卡。默认从既有科室接口取得名称，使用档案袋同一 resolveArchiveDepartmentTheme 算法，展示科室名称、主色、顶部色条和自动/自定义状态；默认最多12项，可展开全部。仅显示不创建自定义记录、不提交写入；主动自定义以当前自动色作为草稿，预览明确区分待保存。接口失败允许重试，缺少真实科室列表时仅展示明确标注的8组参考色板，不伪造科室。保持原保存、历史、导入导出及自动配色恢复契约。右侧分区头仍随内容自然滚动。

### 2026-11-26 · 运行参数工作区

运行参数复用普通设置分组、等宽外框与自然滚动头部；配置管理卡集中重载、填入部署默认值、参数统计、搜索及全部/数据库覆盖/待保存筛选。按服务端schema分组和顺序显示，列表项左侧说明与来源/敏感/待保存状态，右侧定宽值控件与单位、部署默认值、取值范围和修改前已核对生效值；真实容器不足时自然换行。筛选仅改变显示，不清除草稿或限制实际保存范围。批量填入默认值仅编辑可在线修改项，不写入服务器、不修改需重启项；单项恢复仍经原确认与删除覆盖、回读契约。保存风险确认、请求互斥、失败后核对、目录路由独立归属保持不变。

### 2026-11-26 · 外观导航、暖色描边与公共分段页签
外观分类抽屉及实际内容宽度小于680px时采用四个单行等宽图标页签（18px图标），保留可访问名称和原生悬停title；宽内容恢复图文。MrrSegmentedTabs封装原生Element Plus页签、Home/End与tablist名称，统一外观分类、颜色主题、标题风格及组件展厅。利用原生活动条尺寸与位置，公共样式将其绘制为移动底板，180ms位移/宽度、120ms文字反馈，遵循全局关闭动效与系统reduced-motion；不重写键盘和选中状态。暖色亮屏的输入框、选择器和文本域使用浅暖灰 #CFC9BE，悬停加深为 #B4AC9F。底部保留 1px 的 #99938A 定位线，与白底保持至少 3:1。暖色深色描边为 #7E7A71，悬停为 #938F85。焦点与错误状态使用完整语义描边。

### 2026-11-26 · 外观分区命令与分组统一
完整设置页的外观自动保存反馈、恢复默认、导出和导入归入当前分区标题卡，宽容器并排、窄容器在同一外框内自然换行；不再单独占用状态卡。通过实例专属Teleport目标复用原AppConfigPanel操作及状态，抽屉仍保持独立紧凑状态区，无重复命令。分区标题保持自然滚动。工作区组件及主页、版权与其他共六个分组采用单层config-section，标题和说明纳入卡内并沿用group-heading字体及分隔；所有外观行统一内边距、64px基础行高，窄内容按实际容器布局，保留字段语义、禁用联动、页签及保存契约。

### 2026-11-26 · 外观标题简化与分段页签表面
完整设置页隐藏常驻自动保存说明，标题右侧仅保留恢复默认、导出、导入；同步失败仍显式显示，抽屉保留原状态说明。不改变自动保存逻辑。公共分段页签使用独立 segmented-track / segmented-selection 令牌，经典明亮冷灰轨道、暖色明亮暖灰轨道，暗色选中底板比轨道更亮；与页面底色形成独立层次，保留180ms滑动及键盘交互。颜色采用静态令牌兼容旧浏览器。

### 2026-11-26 · 侧栏分组横向间距
展开侧栏保持232px，分组竖线偏移19px，竖线边缘至子菜单背景8px、菜单背景至侧栏右边缘12px、菜单横向内边距10px、图标与文字间距10px；由SubSidebar公共布局变量统一计算子菜单背景宽度和起点，取消分组额外2px缩进及重复左内边距。保留13px字号、既有行高、深层缩进、分组展开和选中状态；折叠浮层不继承展开树线规则。经典与暖色主题共享几何，避免为了填充留白添加装饰或居中文本。

### 2026-11-26 · 侧栏悬停与选中指示线
参考 UI-Vault demos/components/endfield-nav-tab/index.html 的竖条高度及颜色过渡机制，不复用插画、字体等素材。叶子菜单项由公共 Menu/item.vue 使用 aria-current 路由状态控制右侧内置3px主色指示线，距右边3px，默认/hover高度0、未选中按下10px、已选中22px，180ms高度与120ms透明度过渡。Hover仅改变主题表面、文字及图标透明度，取消图标缩放与横移，一级分组保留原位图标/展开箭头淡入淡出。展开侧栏选中叶子保留透明描边占位，取消重复有色描边，保持已有间距和键盘焦点；强制颜色与减少动效模式保留状态语义。

### 2026-11-26 · 侧栏选中色条连续性修订
替代上一节按压10px色条规则。按压只反馈背景，指示线仅由真实 aria-current 路由状态控制；固定22px高度、3px宽度，围绕中心 scaleY(0→1)，180ms统一过渡。旧路由指示线立即隐藏，避免双选中；取消按压或路由未激活不出现预选中色条。遵循关闭动效和减少动效设置。

### 2026-11-26 · 侧栏选中色条位置修订
按用户反馈将选中色条移至菜单项左侧内部，距内边缘3px，保留宽3px、高22px及180ms中心scaleY伸展。分组竖线保持8px外部间距，图标和文字几何不变，不增加重复缩进；覆盖两套配色及明暗主题。

### 2026-11-26 · 侧栏引导线与展开收起精修
子菜单起始内边距10→14px，选中色条与图标实测间距4→8px，右内边距10px、侧栏232px、外部引导线间距8px不变。分组灰色引导线改为独立伪元素，只有支持悬停的指针悬停其父菜单时才淡入，移到子菜单或其他区域即淡出；真实选中主色线不受影响。展开式内联分组保留内容实例，ResizeObserver测量内容高度，通过 220ms 双向切换曲线调整高度并裁剪内容，快速反向切换承接当前高度，不依赖calc-size或重复卸载。收起即退出指针/键盘交互和辅助技术树，焦点必要时交还父按钮，兼容无inert浏览器的tabindex降级；关闭动效/减少动态效果立即切换。折叠浮层保留原交互路径。

### 2026-11-26 · 侧栏常驻浅灰引导线
依据实际视觉反馈，修订上一节的仅父菜单hover显示规则：展开分组的灰色引导线默认常驻，使用导航边框令牌及0.8不透明度，父菜单hover增强至1；收起时随内容裁剪。引导线至子菜单外框8→12px，子菜单整体右移4px，至蓝色选中线实测16px，蓝线至图标仍8px；232px侧栏和12px右边距不变。保留220ms可中断高度过渡、选中指示动效及键盘隔离。

### 2026-11-26 · 设置及组件展厅目录导航归一
设置目录及组件展厅分类采用与当前业务叶子菜单一致的实际视觉参数：13px文字、常态500/选中600字重、17px图标、10px图文间隔、6px纵向内边距、14px左/10px右内边距，实际常规行高33.5px、主题md圆角。取消有色选中描边，保留透明边界及键盘焦点。公共base.css的mrr-nav-leaf统一业务路由aria-current=page、设置aria-current=true与组件分类aria-pressed=true的3×22px左侧色条，3px内距、180ms中心scaleY、旧线立即隐藏；mrr-directory-nav-item等类负责本地目录布局与hover，暖色主题沿用业务选中投影。计数12px等宽数字右对齐。设置分组标签、搜索、草稿和窄屏下拉及展厅分类/搜索语义不变；平级目录不额外绘制树线。主侧栏缩进、树线、父菜单及折叠布局不改。

### 2026-11-26 · 目录容器背景归一
系统设置与 UI 组件展厅目录共用 mrr-directory-panel：卡片背景、1px 边框、卡片圆角、12px 内边距与公共分区间距，跟随两套配色及明暗主题。展厅搜索、分类、计数和说明位于同一独立卡片，移除额外纵向外边距。保留各自响应式布局与滚动行为。

### 2026-11-26 · 组件目录信息精简
组件展厅目录仅保留搜索及分类导航（含示例组计数），移除组件与样式入口总数及常驻主题说明；卡片随内容自然收缩，沿用共享目录容器与选中色条。

### 2026-11-26 · 集中 UI 精修（七专项第一轮）
公共分区卡标题表面使用 --mrr-section-heading-bg 静态主题令牌，经典/暖色明暗各自定义；保持卡片外框及内容宽度契约。组件展厅使用 MrrSectionCard 统一标题/说明/组件名/操作/预览，区块间距走 --mrr-page-gap；基础四组可切换局部420px窄宽预览，表单按实际预览模式单列，独立重置不影响其他示例或全站配置；选择控件矩阵使用真实原生开关及半选/禁用复选框。数字输入外层统一描边及焦点，选择器/日期范围使用语义主色淡底及清晰端点，保留Select既有无入退场过渡的稳定性契约。开关使用主题轨道及选中前景，滑块180ms过渡；原生与EP滚动条使用统一颜色令牌及Chrome86回退。表格数字等宽、不修改列宽和分页；独立档案筛选移除多余底边/留白，档案袋网格允许窄容器及等高卡面，保留原科室色与操作；图表空态采用公共卡面和muted文字。侧栏220ms时长改用公共overlay令牌，选中scaleY属于状态本身。矩阵脚本支持MRR_UI_MATRIX_PALETTES=mrr,gr8r并验证实际主题。尚未完成逐页全站审查、复杂图表构图重设计、局部独立主题预览及实际旧浏览器/医院终端验收。

### 2026-11-26 · 专业构图与局部预览深化
OCR 批次数字字段采用公共 bounded 表单轨道，220–260px，辅助说明独立显示且保留语义；用户创建及编辑使用公共分组标题。监控窄屏摘要使用显式双列变体，奇数末项跨列、320px及以下回退单列。图表统一轴标签间距、重叠策略、滚动图例及轴名留白，不修改数据、单位、统计口径和缩放契约。影像墙保持3:4预览区，移除固定320px最小高度及装饰性渐变，沿用原图contain、选择、分类及全屏逻辑。展厅按钮组增加局部暖色明暗预览、26/30/36px尺寸和独立操作，复用现有调色板及暖色CSS作用域，不修改全站主题、不涉及teleport浮层局部换肤。抽屉仅过渡transform，遮罩仅过渡background-color；展厅关闭后按实际生命周期恢复焦点，避免旧浮层抢占新浮层焦点。保留减少动效与原生生命周期。

### 2026-11-26 · V1.2 专业页面第三轮
顶栏吸顶投影统一消费 --mrr-shell-shadow，顶栏/侧栏标志区分隔共用 --mrr-shell-divider，保留既有导航几何。权限管理员卡跨满行，权限分类自适应横排且内容顶对齐，普通角色双列、窄屏单列，不折叠权限及不修改授权。运维问题行保证正文伸缩、状态和操作不压缩；病案工作台检索说明统一，空态采用语义主色前景。影像阅读减少预览内距，移除占位渐变，工具栏使用不透明浮层和公共投影，不改变图片比例、缩放、层级和数据。热力图月份与列起点对齐、键盘焦点清晰，横向排行按最大数值标签预留空间。展厅增加经典明暗局部配色，复用 themes/index.ts 与默认品牌色；经典尺寸与部分结构跟随宿主，暖色复用局部暖色规则，局部不持久化。状态矩阵包含可操作默认/禁用/加载、只读、校验、半选与禁用开关；不宣称覆盖全部控件或全局浮层的独立主题。

### 2026-11-26 · V1.2 候选收口
病案检索候选卡使用公共卡面、描边、圆角、hover/选中/焦点令牌，区分三种状态而不改检索与授权。连续影像阅读观察器随模式、列表及滚动容器更新，代次防止旧回调改变当前选择，卸载失效并释放；失败URL集合只保留当前列表，既有加载、导航与分页不变。展厅基础状态矩阵补充数字输入、禁用输入及本地非teleport选择器，示例浮层继承局部颜色，不影响全局弹层；经典预览的部分几何仍随宿主。侧栏收起保留DOM以支持反转动画，测试须验证aria-hidden及tabindex而非DOM删除；档案网格测试须保持340px设计列宽与窄屏收缩。

### 2026-11-26 · V1.2 重点视觉收口
接口响应热力图允许显式 fit-width，宽容器按可用宽度自适应放大日格（默认11px、上限18px），窄屏保持原尺寸与局部横向滚动，不改变365天范围、分级、月份对齐和数据。横向排行按格式化数值预留更保守的标签空间并以 reduce 避免展开大数组。运行错误详情将事件概况、请求与技术信息、错误摘要、异常堆栈分区，技术字段桌面双列、移动单列，摘要与堆栈使用公共中性表面及描边。数据关系概览减少重复留白，非零缺失数使用警告前景但保留数值。展厅局部矩阵将字段合为成对表单，补日期（非teleport）及多行输入，局部切换保留示例数据。共享图表失活时停止主题帧与重试计时，激活重新同步；不改变查询数据及缩放契约。

### 2026-11-26 · V1.2 影像阅读与生命周期精修
全屏查看器缩放/适应/旋转统一为带可访问名称的原生按钮，键盘 Enter/Space 不冒泡到全局影像快捷键，方向键和关闭契约保持；操作条、分类条均使用公共不透明浮层，720px及以下主操作条避让底部分类条，保留图像比例、水印、层级、缩放、分类与勾选。缩略图列表复选框使用主题控件描边而非图片深遮罩白边，焦点与当前预览描边分离，失败键及引用随影像列表替换收敛。排行数值标签跟随语义中性色；展厅图表组合支持真实加载反馈。图表循环验收必须区分DOM移除、延迟回收、GC后堆与长期内存证据；不以Canvas为零单独证明无泄漏。

### 2026-11-26 · V1.2 生产构建候选验收
761–1100px 的标准影像工作台保留缩略图与原图并排，检索和详情跨列，760px及以下回归纵向；列表列宽不跟随大图缩略图宽度。缩略图几何读取实际容器内距与列间距，定位使用相对滚动容器的坐标。患者字段复用标签、标题、焦点令牌，长值换行，时间使用等宽数字。组件展厅增加真实双轴组合图，加载、空态及范围沿用公共图表。浏览器生产Mock必须排除Node专用Nginx模拟模块；验收使用独立Mock构建及本地端口，不连接真实后端。截图等待影像与加载遮罩完成，资源采样不能代替长时间堆保留路径审查。

### 2026-11-26 · V1.2 阅读信息密度与状态边界
761–1100px 阅读区上方患者卡和分类卡并排，检索、病例列表及异常提示跨列；批量及整份下载同排，保留已有宽窄屏布局契约。分类卡勾选控件与筛选按钮为独立同级交互，选中表面由外层条目承载，焦点使用公共令牌，强制色模式描边同步迁移；数字保持等宽并不压缩。缩略图元数据使用公共字重与焦点令牌，保留深色图片遮罩。图表加载优先于空态，保持渲染节点及状态反馈。生产性能专项可显式启用两次堆快照，仅限独立本地生产Mock；帧间隔采样包括自动化操作、GC和快照开销，不直接等于纯动画帧率。

### 2026-11-26 · 产品研发第一批：阅读定位与异常样本
影像序号表示当前筛选列表内的位置，不替代原始页码；序号输入、跳转与勾选互相独立。固定高度列表在100项及以上复用VueUse虚拟列表，48px步长包含间隔，缩略图网格保留原有增量加载；初始化异步配置不得覆盖之后的用户选择。异常样本复用公共筛选工具栏，匹配数与已加载样本数分开显示，不推断全库结果；无匹配与无样本区分。

### 2026-11-26 · 产品研发第二批：治理与运维证据导航
规则已加载样本数单独显示，不等于异常总数；直接定位样本区域应重置筛选并将焦点移至目标区。失败区分首次无结果与刷新保留旧结果，访问拒绝时清除样本。工单仅执行、复验、补偿事务显示关联前后值，流程事件不表示关系变化；当前证据仅为已加载历史，不是实时数据库状态。运维排查入口按实际容器三/二/单列，复用卡片与原生按钮，独立路由遵循既有权限，区域内定位保持键盘焦点；存储事件使用公共筛选与已加载计数，不跨实例匹配、不推断故障原因。

### 2026-12-04 · 筛选栏字段标签与指标去重

筛选栏字段标签此前有三套并存：框内前缀（记录）、`el-form-item` 横向标签（日志）、`labelled` 纵向标签（数据库浏览、运行错误），且记录、统计、用户三页的下拉只有 placeholder、选中后字段名就消失。§4.3 现在写明：下拉、日期等选中后占位文字会消失的控件必须有常驻标签；搜索框可用"图标 + placeholder"代替标签且 placeholder 不重复"搜索"；标签位置页内三选一，`el-form-item` 横向标签仅存量沿用；带常驻标签的字段按最长选项取宽度，不能让选中值被省略号截断。记录、统计、用户三页已按框内前缀统一，类型下拉标签就位、placeholder 置空、字段宽 172px（1440 视口下筛选栏内容区 1126px，196px 会把查询按钮挤到第二行）。

§4.5 补一条"同一屏不出现两个相同数值"：扫描统计页顶部指标卡的总记录数 64 / 总扫描页数 3,004 与图表卡摘要的"统计记录 / 统计页数"数值完全相同，而两者口径不同（前者全库总量、后者逐日聚合），并排出现让人分不清哪个才准。图表摘要改为统计日均页数、统计日均记录数、页数峰值日，只放指标卡没有的信息；均值分母写明是"有数据的统计日"而非日历天。

首页卡片此前只有外层 grid 整块淡入，六张卡片同时出现；现按 0 / 30 / 60ms 三档 stagger 依次入场，沿用 `mrr-page-enter`、move 档与 `backwards`（结束后 transform 回到 none，不给卡内 `position: fixed` 浮层留下包含块）。编辑态不播放，避免与拖拽和 FLIP 位移抢 transform。

### 2026-12-04 · 筛选栏主行收敛与类型下拉标签补齐

列表页筛选栏此前把全部条件平铺在主行：记录页 7 个控件、统计明细页 7 个、档案盒页 6 个，1440 宽度下就换行，按钮被挤到第二行。日志与影像审计页早已用上 `MrrFilterBar` 的 `advanced` 折叠槽，其余页面没用。§4.3 现在写明主行只放高频条件：综合搜索或主编号 + 类型/状态 + 查询/重置 + 高级筛选；精确编号、日期范围、排序、低频开关收进 `advanced` 槽，折叠区不清值、不提交。`advancedCount` 只表示"填了几项"，不代表已提交；只有同时传 `appliedAdvancedCount` 时才显示"列表已应用 N 项"。

记录页主行留病案号与类型，病人序号、上架号、扫描人员、兼容包含查询进折叠区；档案盒页主行留综合搜索与状态，三项编号进折叠区；统计明细页主行留综合搜索与类型，病案号、上架号、归档日期、排序进折叠区；运行错误页主行留关键字与时间，模块与级别进折叠区。改动后四个页面主行在 1100px 下都保持单行（33px），改动前 1440 就已换行。

类型下拉标签继续补齐：统计明细（档案类型）、档案盒（装箱状态）、运行错误（模块/级别/时间）、数据交换（状态）的下拉此前只有 placeholder、选中后字段名就消失，现统一为框内常驻标签 + placeholder 置空。数据交换页的 `aria-label` 原本写成"全部状态"（占位文案而非字段名），一并改为"状态"。

导出配置页（数据交换）不适用主行收敛：字段是导出范围而非检索条件，收起会让人看不到导出的是哪些数据，只补标签。

### 2026-12-04 · 高级筛选收起动画收口

高级筛选收起到末尾会卡一下再弹一下，两个原因叠在一起。其一是曲线：临界阻尼弹簧原先取 ω = 24，从 46px 收到 0 要 320ms，其中最后 150ms 只走了 5px，视觉上先"停住"，再跳到折叠态。ω 改为 27，并在残余距离 ≤ 1px 且速度 ≤ 45px/s 时直接归位，整个开合稳定在 200ms 上下、末帧位移不超过 1px。

其二是布局：折叠面板原本是 `.mrr-filter-bar`（`flex-wrap`）的一个整行 flex 项，它与主行之间的 12px 来自父级 `row-gap`。高度动画结束后切 `display: none` 会连这 12px 一起消失，于是折叠完成瞬间整块内容上跳 12px——这才是"卡顿"的那一下。现在筛选栏本身改为纵向容器，主行（条件 + 命令按钮）收进 `.mrr-filter-bar__row` 保持原有的同一条换行流；高级筛选面板不再是 flex 项，它上方的 12px 与分区内边距都写成面板子元素的 `margin-top` / `padding-top`，属于被 `overflow: hidden` 裁剪的内容，高度归零时对布局的贡献就是 0，切 `display: none` 不再有任何位移。注意不能把这 12px 写成 viewport 的 `padding-top`：`box-sizing: border-box` 下高度再小也不会低于内边距，面板会卡在 12px 不动。

改动后 9 个页面 × 6 档宽度（1440 / 1024 / 700 / 560 / 420 / 375）折叠态与展开态截图与改动前逐像素一致，高度、换行位置均未变化。

### 2026-12-04 · 记录页工具条收敛为一行

记录页表格工具条原本左边两行、右边四个片段：左侧「已提交条件：全部记录」+「匹配方式：精确编号」，右侧「第 1 批 / 当前批 20 条 / 已选 0 条 / 批量下载」。其中「全部记录」「精确编号」都是默认值，两种写法叠了两层标签（条件本身也带冒号）；「第 N 批」「当前批 N 条」与底部游标分页的页码、「本页 N 条」完全重复。整条 66px 高，两行文字的左块与右侧单行数字没有共同基线，读起来散。

现在左侧只留一行「已提交 + 条件」，条件之间用「·」分隔（`病案号 00456 · 类型 门诊`），没有条件时值就是「全部记录」；兼容包含改为同一行末尾的警示色小标（`title` 提示「较短关键词可能超时」），仅在启用时出现；「匹配方式：精确编号」整行删除。右侧删掉批次与当前批条数，只留「已选 N 条」+「批量下载」，高度降到 58px、左右同基线。窄屏（375）下摘要与批量操作各占一行，仍由工具条的 `space-between` 排列。

配套调整：`.records-batch-summary` 及其 `aria-label="当前批次概况"` 移除（`e2e/design-vocabulary-refine` 改为断言它已不存在、页脚保留「本页 20 条」）；`appliedSummary` 的格式从「标签：值；」改为「标签 值 · 」，单测与 `e2e/records` 的文案断言同步。另修两处上一轮把字段收进高级筛选后失效的用例：`e2e/control-layout` 统计明细日期用例需先展开高级筛选，`e2e/list-workspace-ui` 同前。

### 2026-12-05 · 批量下载并入查询行

上一版把「已选 N 条 + 批量下载」留在表格工具条右端，页面于是有两条控制带：查询行（病案号 / 类型 / 查询 / 重置 / 高级筛选）与工具条（已提交摘要 + 批量操作）。两条带各有一套右对齐锚点，在 1440 下看着像两排按钮在抢位置。

现在批量操作改走 `MrrFilterBar` 的 `#business` 槽：与「高级筛选」同排、由该槽的 `margin-inline-start: auto` 贴到行尾，形成「左边条件与查询、右边对勾选行动手」的一排。按钮从实心 primary 改为 `primary plain`（描边，与数据交换页的导出 CSV 同一写法），避免同一排出现两个实心主按钮；「已选 N 条」仍是常态文字，紧贴按钮左侧。表格工具条因此只剩条件摘要一行（44px），不再有第二个右对齐锚点。

两点取舍记在这里：其一，筛选栏容器宽度不足时（如 1024 视口且侧栏展开，内容区 710px）这一排仍会换行，批量操作整体落到第二行右端——这是容器的物理上限（单行需要约 785px），不是排版失误，`#business` 的自适应保持该组不拆散。其二，行尾留白（1440 下约 300px）是有意为之：它把「查询」与「对勾选行动手」分成两段，并吞掉窄屏下的换行压力；不要为了填满而把批量按钮拉回摘要旁边。

### 2026-12-05 · 去掉摘要前缀与折叠区分隔线、类型按编号排序

三处收口。其一，记录页条件摘要去掉「已提交」前缀，只留条件本身（`病案号 00456 · 类型 门诊`，空条件时为「全部记录」）：列表本来就是已提交的那一批，前缀重复了一次当前语境，还让这一行读起来像"标签 + 值"的表单项。

其二，高级筛选展开区去掉与主行之间的 `border-top`。展开后它是同一张筛选卡里的第二排字段，横线把它切成了独立区块；现在只靠 `margin-top` + `padding-top` 各 12px 表达层级，收起动画的高度计算不受影响（这两段本来就属于被裁剪的内容）。

其三，类型列表按编号升序。`统计明细`/`病案统计` 的类型下拉都直接读后端 `byType`，而后端按分组插入顺序返回，展示出来是乱的（`06-会诊单` 会排在 `01-病案首页` 前面）。新增 `medicalRecordTypeSortKey` / `compareMedicalRecordTypeLabels`（`src/constants/medical-record-types.ts`）：取标签的数字前缀排序，`00-未分类` 在最前；后端个别环境把未分类写成不带编号的「未分类」，按 00 处理；解析不出编号的自定义名称排最后，彼此保持原有相对顺序（`Array#sort` 稳定）。单测补了乱序用例与无前缀兜底。**（此项随后被纠正：`byType` 是病案级类型，`01-病案首页` 只应出现在影像层；排序函数已换成 `compareArchiveTypeLabels`，见下一条。）**

### 2026-12-05 · 编号条件归位与病案类型语义纠正

**一、病案号、上架号、箱号回到主行。** 上一版按「精确编号收进折叠区」一刀切，把反查病案最常用的编号也收了起来：记录页的上架号、统计明细页的病案号与上架号、档案盒页的病案号/上架号/实际箱号都要先展开才能填。现在三页的主行分别回到「病案号 + 上架号 + 类型 + 查询/重置/高级筛选 + 批量下载」「综合搜索 + 病案类型 + 病案号 + 上架号」「综合搜索 + 状态 + 病案号 + 上架号 + 实际箱号」；记录页折叠区只剩病人序号、扫描人员、兼容包含，统计明细折叠区只剩日期范围与排序，档案盒页没有低频项、不再渲染「高级筛选」。为在 1366 视口保持单行，统计明细的搜索框基准 280→240px、病案类型 160px，档案盒的搜索框基准 280→216px；1440 与 1366 下三页主行均为 33px 单行。

**二、病案明细的「类型」是病案级类型，不是页面类型。** `mr_statistics.type` / `mr_archive.archive_type` 在导入时随一行统计（一个上架号一份病案）登记，取值是「住院病案」这类档案类型，空值后端落「未扫描」；`01-病案首页`…`15-分娩记录` 是 `mr_scan.btype` 的影像/页面类型，描述病案内某一页。演示数据此前把 `btype` 直接写进统计行的 `type`，于是病案明细把「01-病案首页」当成档案类型展示，`typeTone()` 还按「首页/手术/护理」分色，前端再按编号前缀排序——三处都建立在这个错误假设上。现在 mock 统计行改为「住院病案 / 未扫描」，统计页与病案明细的文案统一为「病案类型」，标签改中性色，排序改用 `compareArchiveTypeLabels`（名称序、`未扫描` 置尾）；`MEDICAL_RECORD_TYPES` 的注释明确为影像/页面类型字典。数据交换页的 CSV 字段说明同步为「病案类型」。病案明细打开影像时也不再把这个类型塞进 `type` 查询参数——影像档案袋的 `type` 是页面类型深链（0～15），传「住院病案」过去只会被判为无效值。

### 2026-12-05 · 去掉「全部记录」占位行，命令组整体换行

**一、没有生效条件时工具条不再占一行。** 记录页表格上方那条（`.mrr-data-table-panel__toolbar`）在没有筛选条件时只写一个「全部记录」，下面还压着一条 1px `border-bottom`：等于用 45px 高的一条横带和一条横线告诉用户「没筛选」。现在工具条的插槽改为 `v-if="hasQueryContext"`（生效条件、兼容包含小标、未提交提示三者任一存在才渲染），条件清空后整行连同分隔线一起消失，表格直接接在筛选栏下方——间距与统计、档案盒等无工具条页面一致（筛选栏分隔线到表头 12px）。`appliedSummary` 也不再回落到「全部记录」，只拼真实条件。

**二、命令组要么同排、要么整组换行。** `.mrr-filter-bar__commands` 原先是 `display: contents`，查询/重置/高级筛选与 `#business` 各自成为主行的独立 flex 项。主行放不下时按顺序断行，于是只有业务组一个人掉到第二行右端：1200 视口（内容区 886px）下主行需要 961px，结果第二行只有「已选 0 条 + 批量下载」，左边半行空白，看起来像界面少渲染了一块。现在命令组是一个 `flex: 1 1 auto` 的整体、组内 `flex-wrap: nowrap`：宽屏下它撑满剩余宽度，业务组仍贴行尾——1440 下查询按钮的 x 坐标（789）与改前逐像素一致，行尾留白也照旧；放不下时整组落到第二行，查询在左、业务在右，两排都成句。组内不拆散，所以「已选 N 条」不会再和按钮分到两行。容器宽度低于 560px 的纵向布局里仍是两段各自成行（375 下业务组单独一行右对齐），这一档保持原样。

这个改动纠正了更早两条记录里的取舍：「批量下载并入查询行」当时把「业务组整体落到第二行右端」定义为容器的物理上限、预期行为；实测那不是可读的排法。另注意行尾留白（1440 下约 300px）仍然是有意为之，本次没有动它——业务组贴右、查询贴条件是这套筛选栏的分段逻辑。

配套：`src/views/records/__tests__/index.test.ts` 三处「全部记录」断言改为断言工具条/摘要是否存在（重置后 `.records-query-context` 与 `__toolbar` 均不存在）；`e2e/records.spec.ts` 的「全部记录」断言改为断言 `.records-query-context__applied` 不存在，宽窄屏用例改断言筛选栏本身可见（无条件时已无摘要可查）。

### 2026-12-05 · 折叠区上下间距收紧到一个 12px

高级筛选展开后，第二排字段与主行之间的距离是 `margin-top` 12px + `padding-top` 12px = 24px，而它到卡片下边界只有 12px：同一张筛选卡里的两排字段，上边比下边宽一倍，看着像第二排不属于这张卡（记录页 `病案号` 与 `病人序号` 之间最明显）。现在去掉 `padding-top`，只留 `margin-top: 12px`——与主行字段自己折行时的 row-gap、以及筛选栏到表头的 12px 同一个数。

实测：`/records`、`/audit-images`、`/statistics-detail`、`/logs`、`/runtime-errors` 五处在 1440 / 1200 / 1024 / 760 下折叠区上方间距统一为 12px（改前均为 24px）；折叠区内部折行（`/logs` 在 1200 及以下）也是 12px；窄屏（560 / 480 / 375）纵向布局下同样是 12px。`/audit-images` 的筛选栏不在 `MrrDataTablePanel` 内，`--mrr-embedded-filter-bottom-space` 取默认的 12px、加上 1px 边框，下侧为 13px，与上侧 12px 视觉一致，未改。

开合动画不受影响：`measureInset()` 读的是面板子元素的 `margin-top`（仍是 12），`padding-top` 本来也只参与被裁剪的高度，去掉后 viewport 的起始高度与终值同步减少 12px，`design-vocabulary-disclosure` 的逐帧位移断言（≤1px）照旧。

同一轮排查出第二处：`列表已应用 N 项高级条件` 这行摘要（`.mrr-filter-bar__summary`）在表格面板里紧贴筛选栏下边框——面板把 `--mrr-embedded-filter-bottom-space` 归零（那 12px 由面板内容内边距提供），摘要又没有下边距，文字压在了 1px 边框上。现在筛选栏带 `mrr-filter-bar--has-summary` 时自己把该变量补回 `--mrr-space-3`：`/records`、`/logs` 下摘要到边框 12px（改前 0），`/audit-images`（非 embedded，本来就有 12px padding + 1px 边框）不受影响。其余三处未发现同类问题：折叠区左边缘与主行字段对齐、折叠区内部折行 12px、窄屏纵向布局同样 12px。

### 2026-12-19 · 内联样式与裸色值例外登记

新增 §2.2.1，把静态样式中的裸十六进制色值按「能力探测语法占位 / 打印与图像对比 / 组件展厅演示 / 主题预览基准」四类登记为例外；菜单错误徽标的白字改用 `--mrr-destructive-foreground`，不再写死 `#fff`。其余裸色值仅在上述文件中有意保留，新增前须先确认无法用令牌表达。

### 系统设置中的打印与阅片默认值

全院 A4 模板采用两套并列可编辑示意图，窄容器纵向排列。默认项通过标签与边框同时标明，保存前显示方向、四边页边距、旋转和页码。示意和输出共用分格计算。个人偏好保留在病案阅读设置，打印工作台标明初始排版来源。紧凑提示保留任务名称、异常、有效期和可用的重查操作。
