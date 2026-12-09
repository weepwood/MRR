# MRR 圆角与嵌套几何设计规范（候选）

- 日期：2026-12-09
- 事实基线：`origin/main` / `7eae10d6`（V1.2.4，本地已知远端引用）
- 风险：P3，纯文档；未修改运行时代码、设置、业务数据及权限。
- 状态：候选规范，尚未实施或完成视觉验收。
- 上位规范：[前端设计规范 §2.5–2.6](../../frontend-fantastic-admin/DESIGN.md#shapes)、[控件归属](component-ownership.md)。
- 唯一运行时令牌：[tokens.css](../../frontend-fantastic-admin/src/assets/styles/tokens.css)；不得建立第二套主题配置。

## 1. 目标与非目标

形成稳定、克制、适合医院桌面工作台的几何语言。统一同类元素轮廓、间距、图标比例、对齐和描边。优先现有共享组件，避免过度圆润、重复边框和页面级特判。保留全局圆角滑块、经典/暖色与明暗主题、无障碍及现有浏览器兼容策略。不重新设计业务流程，不全站机械替换半径，不为美观改变点击范围、状态、分页和权限。

## 2. 当前实现与语义圆角

下表为源码现状，不是新常量。以默认 0.75rem（根字号 16px 时为 12px）为例；用户设置通过 --radius 实时派生。

| 令牌 | 默认示例 | 用途与约束 |
| --- | ---: | --- |
| --mrr-radius-base | 12px | 全局来源 var(--radius, 0.75rem) |
| --mrr-radius-sm | 6px | 微控件、普通标签；base − 6px，限制 0–18px |
| --mrr-radius-md / --mrr-control-radius | 8px | 输入、按钮、菜单项；base − 4px，限制 0–20px |
| --mrr-radius-lg | 10px | 独立图标底座、小表面；base − 2px，限制 0–22px |
| --mrr-radius-card / --mrr-radius-dialog | 12px | 常规卡面及对话框，直接跟随 base |
| --mrr-radius-xl | 14px | 特定内层分组；base + 2px，限制 0–26px |
| --mrr-radius-2xl | 18px | 特定外壳；base + 6px，限制 0–30px |
| --mrr-radius-pill | 999px | 有语义的胶囊、圆头；不作普通卡片默认 |

大小与用途优先，不按 DOM 层数自动分配。上表中的 xl 内层分组是既有语义场景，并不意味着所有内层都比外层更圆。任何改变基准或语义用途须同时更新源码、共享组件、测试与上位规范。

**暖色 / Gr8r 调色板有意采用更紧凑的上限**（见 `themes/warm-flat.css`）：`sm / md / lg / xl / 2xl` 分别封顶 `7 / 8 / 10 / 12 / 14px`，且 `--mrr-radius-card = --mrr-radius-lg`、`--mrr-radius-dialog = --mrr-radius-xl`。因此默认 `--radius: 12px` 时，Gr8r 的卡片与 `radius-lg` 图标底座均为 10px；即使全局圆角增至 20px，两者仍封顶 10px。经典 MRR 调色板则按上表随 `--radius` 派生。验收必须按调色板分别断言，不可把经典主题的 12px / 20px 期望机械套给 Gr8r，也不应为了测试相同而取消既有主题上限。

## 3. 判断嵌套关系：先分类再计算

### A. 紧密等距包裹（推荐同心）

例如分段控件轨道与选中滑块、带均匀边框的图片容器。对于对应直边等距、圆弧圆角且未发生 CSS 半径归一化的形状：

```text
R_inner = R_outer - d
R_outer = R_inner + d
d = 外轮廓到内轮廓的实际距离（包含相应边框）
```

仅当 0 ≤ d ≤ R_outer 时能以非负内半径保持同心；若 d > R_outer，内角为直角或另选语义形状，不称为严格同心。外半径 12px、总内缩 4px → 内半径 8px。若 padding 4px 且边框 1px，d 为 5px 时内半径为 7px，而不是 8px。避免在坐标约定不同的情况下重复计入边框。

候选局部 CSS（非现有变量，不直接全站加入）：

```css
/* 仅用于由同一共享组件控制的等距包裹场景 */
.geometry-track {
  --local-radius: var(--mrr-radius-card);
  --local-border: 1px;
  --local-inset: var(--mrr-space-1);
  border: var(--local-border) solid var(--mrr-border);
  padding: var(--local-inset);
  border-radius: var(--local-radius);
}
.geometry-track__fill {
  border-radius: max(0px, calc(
    var(--local-radius) - var(--local-border) - var(--local-inset)
  ));
}
```

实际控件已有轨道、滑块、动画和焦点契约时，必须复用，不能将示例当成第二个组件。

### B. 卡片内独立内容块（语义圆角）

例如本次截图中的状态图标底座。图标不沿外卡四边等距嵌套，左、右、上、下距离不同；不套同心公式，不为图标强制放大外卡圆角。卡片走 radius-card，图标走 radius-lg。用图标尺寸、光学居中、对齐线及主题色建立协调关系。

### C. 同层并列与独立浮层

同组按钮、卡片优先同一角色令牌，不强制不同组件同半径。菜单、弹窗、浮动工具栏按自己的语义及实测内容尺寸，不继承触发器形状。菜单选中块若实际等距贴边可应用 A，否则沿用控件圆角。焦点环可超出外轮廓，不能因 overflow: hidden 被截断。

### D. 非等距、连续曲率与特殊形状

纵横内缩不同、椭圆角、各角不同、半径过大被 CSS 缩放时，不使用单一标量公式。对连续曲率的轮廓按视觉近似验收，不承诺严格等距或 G2 数学性质。圆、胶囊、头像、开关、滑块按已有几何契约退出 squircle 规则。

## 4. 间距、对齐及图标规范

保留 4px 基础尺度：--mrr-space-1/2/3/4/5/6/8 = 4/8/12/16/20/24/32px；页面块间距、卡片横向 inset 及紧凑 inset 直接复用现有语义变量，不制造新的同值别名。描边补偿、文字微距及现有固定控件高度的例外以 DESIGN.md §2.5 为准。

- 卡片左右边距对齐同列页头、表格与分页；不要为了单张卡片同心而破坏整页对齐。
- 横向图文卡上下视觉居中；纵向和横向 padding 可不同。明确 CSS padding 与实际图标外轮廓净距（剩余高度由居中分配）。
- 内部图文间距优先不大于常规横向内边距；小屏可合理重排，不截断长文本。
- 图标画布与底座比例是起点，不是标准：统一图标族、viewBox、笔画，必要时做局部光学校正；可见轮廓与触控区域分开。
- 单个卡片只保留必要描边；状态底座默认复用共享语义色配方，是否弱化边框由明暗主题实测决定，不新增逐卡颜色。只读卡不做 hover 位移、强光晕或误导点击的反馈。

## 5. 指标卡专项：以截图场景为首个验收对象

实际共享实现：[MrrMetricCard](../../frontend-fantastic-admin/src/components/MrrMetricCard/index.vue)、[metric-card.css](../../frontend-fantastic-admin/src/assets/styles/components/metric-card.css)。

| 属性 | 主线现有规格 | 本轮候选决策 |
| --- | --- | --- |
| 外卡圆角 | radius-card（默认 12px） | 保留 |
| 图标底座圆角 | radius-lg（默认 10px） | 保留 |
| 图标底座 | 48 × 48px | 保留 |
| 图标字形 | 28px，画布占比约 58% | 保留并光学检查 |
| 图文 gap | space-4（16px） | 保留 |
| 横向 padding | card-inset（默认 20px，依响应式设置） | 与其它卡面共线 |
| 纵向 padding | space-3（12px） | 保留，实际净距受高度/文字影响 |
| 高度 | summary-min-height（默认约 90.4px） | 最小高度非固定高度 |
| 标题及数值 | 字号令牌、数值 26px | 保留清晰主次 |
| 外卡描边 | 1px / mrr-border | 保留必要轮廓 |
| 图标描边 | 语义色 22% 混合 border | 已实施透明描边，保留尺寸和语义底色 |

用户截图中的 110px 高度、60px 底座等属于图像像素粗估，不能直接等同 CSS px，可能受浏览器缩放或图像比例影响。先在实际页面核对 getBoundingClientRect、computed style、缩放及 DPR，再决定是否有真实偏差。不要将对话中 16px 卡角、56px 图标的概念方案覆盖现有统一规格。

## 6. 圆角曲线与兼容

复用 [corner-shape.css](../../frontend-fantastic-admin/src/assets/styles/components/corner-shape.css) 与现有 app.radiusShape 设置。border-radius 控制尺寸，corner-shape 控制角形；支持时使用项目既有 squircle，未支持时保留圆弧，不引入 polyfill 或新依赖。保留 data-corner="round" 和既有退出规则。CSS squircle 的形状名称不自动证明具体渲染路径满足严格 G2，不能以此替代视觉检查。

## 7. 实施顺序及所有权

1. 先对照最新主线、正在开发的 UI 分支及工作区，检查同文件改动、共享组件归属；避免重复工作。
2. P3-1 只读盘点：统计裸圆角、间距例外和重复样式，定位指标卡、页头、分区卡、分段标签、下拉菜单、弹窗、阅读器浮动工具栏；记录源码位置与截图，区分真实问题和允许例外。
3. P3-2 指标卡、页头、分区卡：优先验证现行值，只有真实偏差才改共享样式；不逐页覆盖。
4. P3-3 紧密包裹控件：核对 MrrSegmentedTabs 等已有轨道/滑块、菜单和浮层，测量 inset、边框及角形；局部推导并保留既有动画、键盘和焦点逻辑。
5. P3-4 主题、可调圆角与兼容回归；确认无新增重复组件、裸半径和无理由例外。
6. 在对应共享样式、组件与测试同一变更中更新 DESIGN.md；不直接修改主题设置、业务接口、部署与权限。

候选文件可作为审查依据；实际代码归属和数值以届时最新主线及用户已确认 UI 分支为准。

## 8. 验收矩阵（实施时按范围执行）

| 场景 | 验收要求 |
| --- | --- |
| 全局圆角 | 设置支持的最小、默认、最大值，实时更新，无负半径、首次闪变和溢出；检查保留胶囊的语义例外 |
| 紧密包裹 | 圆弧模式下同一坐标系测量 d；有效半径未钳制时误差目标 ≤1 CSS px；检查四角，非等距不强套公式 |
| 独立图标 | 同组底座边界、图文 gap、中心线一致；光学调整有依据；数字不同位数不挤压图标 |
| 对齐 | 同列卡片/表格/页头横向内缩一致，比较实际 DOM 对齐线，不将外部留白与内边距相加 |
| 主题 | 经典、暖色、明暗主题与高对比模式；边框、文字、状态与焦点可识别 |
| 缩放及窗口 | 100%、125%、200% 缩放；宽屏及现有响应式断点；长标题、超长数值、空/载入/错误状态不裁切 |
| 交互 | hover、active、focus-visible、disabled；只读无伪交互，点击范围与键盘行为不变，焦点环不截断 |
| 曲线降级 | 支持及不支持 corner-shape 的目标浏览器；形状回退、滚动与动画均正常 |
| 证据 | 使用 UI 组件展示页和合成 Mock；前后截图、DOM 测量、SHA、测试结果、未测项；不存患者信息 |

复用现有测试入口：token-references.test.ts、MrrMetricCard.test.ts、appearance-theme-color.spec.ts、ui-design-quality.spec.ts、设计词汇相关 E2E。具体运行命令及断言须在实施时核对。不能因纯文档检查通过就宣称视觉或现场验收通过。

## 9. 本地实施记录（2026-12-09）

统一开发分支 fix/demo-scenario-control-layout，合并基线 26f057cf；原圆角专项不再独立开发。风险 P3，未修改业务逻辑、权限、数据与部署。

- 首批：指标、页头和分区图标底座改用语义淡色与透明描边；摘要块减少重复描边；图标尺寸及响应式内缩统一。保留暖色主题圆角上限。
- 第二批：分段控件普通/大号轨道内缩 4px，小号 3px，外半径取 radius-lg，内半径取 max(0px, 外半径 − 内缩)。默认经典、暖色轨道均为 10px，普通/大号选中块 6px，小号 7px；用户调整圆角时实时派生。保持原生选择语义、尺寸档和运动；移除未选中项悬停填充及文字变色，按压反馈和键盘焦点保留，强制颜色模式补选中描边。
- 常规下拉菜单的外壳采用现有圆角令牌，列表外围 4px、相邻行之间 2px；行圆角根据外壳圆角、描边、横向内缩计算。账户菜单保留 6px 内缩与信息分组，右键及表格操作菜单保留各自内容宽度、行高与触屏目标。阅读器分类菜单原有独立的 4px flex gap、非等距内缩与专用半径保留，不叠加普通菜单行距；不机械修改虚拟列表高度。
- 通用 MrrDialog 壳体统一使用 radius-dialog，不绕过暖色主题语义令牌。底部操作区水平内缩与 16px 标题/正文对齐；保留移动端全屏方角及特殊搜索浮层约定。
- 第二批验证：97 项样式契约测试、15 项 Chromium E2E 通过（分段同心、悬停、动画、指标、普通/账户/右键浮层及 44px 粗指针目标）。测试采用隔离 Mock 端口 9137，生成合成数据截图；已抽查账户菜单、普通选择器、暖色分段控件截图；补充阅读器分类菜单横纵布局与注册审批弹窗四主题窄屏回归，均通过。未完成全站人工视觉、全部浏览器或真实医院环境验收。

## 10. 审查与回退

新增或改动几何必须说明角色、包裹分类、令牌来源、光学例外与真实验收证据。发现边框套娃、圆角跳变、裁切、密度下降、焦点丢失时撤回对应共享样式改动，而非用页面 CSS 追加补丁。独立文档候选可通过撤回其专属提交或工作区恢复，无需发布或迁移。

进一步阅读（参考线索，尚未逐项重核）：[Apple HIG](https://developer.apple.com/design/human-interface-guidelines/)、[GitLab Pajamas](https://design.gitlab.com/)、[MDN border-radius](https://developer.mozilla.org/en-US/docs/Web/CSS/border-radius)、[MDN corner-shape](https://developer.mozilla.org/en-US/docs/Web/CSS/corner-shape)。
