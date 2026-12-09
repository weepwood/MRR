# 全局 UI 控件视觉一致性专项

## 范围与验收契约

优先复用现有 Element Plus 桥接层与 MRR 设计令牌，不新增生产展厅或组件库。以共享表面的唯一背景归属、可见焦点、拼接内缘直角与连续描边、禁用语义、浮层边界与关闭生命周期为验收条件。主题覆盖 mrr/gr8r × light/dark；动效关闭和窄屏作为独立边界。完整视觉验收不能由静态 CSS 断言替代。

## 第一批：字段表面及基础浮层（2026-12-08）

- 基准：16e77c17，包含本地 b138d784、c2bb49b3、1b75b7af；共享样式盘点 4223 行（桥接与 components CSS 合计）。
- 旧样式实际 Chromium 4/4 失败：原生只读 input 的 :has 规则覆盖正常焦点 ring。修复在既有 @supports selector 内保持只读背景，单独恢复 is-focus 描边；文本域同理；禁用优先不被只读覆盖。不引入额外的旧浏览器选择器要求。
- 禁用字段已有语义底色和文字色，不再整体叠加 0.62 opacity；禁止由视觉修复改变 disabled 属性。组合输入前后缀保留功能分区，使用三边 inset 描边与输入主区域衔接；相邻边直角。以上两项为源码发现的风险，旧测试首先停在焦点断言，未分别证明旧版运行时断言失败。
- 新增独立 field-surface-review fixture 与 spec，复用真实 EP、MrrDialog、applyThemePalette，合成数据、不进入生产路由。测试覆盖只读原生/标记/文本域、四类禁用字段、组合输入三段圆角/间距/描边、选择与日期弹层、390px 确认框以及 Esc 关闭后无残留遮罩。初次修复回归遇到选择器 ARIA 重复定位和实际点击目标不一致，改用角色和 wrapper；最终四组 4/4（零重试）。夹具使用调色板函数，未完整复刻主应用自定义主色配置。
- 静态样式、对比度、Chrome86 回退测试 27/27，定向 ESLint/Stylelint 通过。Chrome86 为静态兼容规则，不代表真实浏览器验收。独立 fixture 最终运行使用标准 chromium project --no-deps，不依赖登录或应用 warmup。尚未执行全仓 E2E 或生产发布。

## 后续范围

UI-01/02：扩展真实页面字段、组合输入错误/焦点/禁用叠加、日期及数字状态、最小宽度；UI-03：按钮与工具栏组合；UI-04：checkbox/radio/switch/slider；UI-05：drawer/menu/tooltip/popover、触屏与动效模式；UI-06：table/pagination/tag/status；UI-07：语义令牌与主题对比度；UI-08：真实页面综合视觉回归。继续优先测量现有实现、消除实际冲突，保留语义区分，不为视觉统一改变交互行为。保持本地开发，不推送、不发行。

## 第二批：按钮组、选择状态及禁用选项（2026-12-08）

- 基准 22632d94。合成控件新测试 `selection-state-review.spec.ts`：四个调色板/明暗组合旧样式均失败，接缝实测 2px，原因是 EP horizontal group 的 trailing -1px 与 MRR modifier 的 leading -1px 叠加。只为 mrr-joined-buttons 取消前者，内缘直角、外缘及单按钮原有行为不变。
- 接缝修复后进一步采样：禁用文字/链接按钮 opacity=0.5，禁用开启开关 opacity=0.6 且主色轨道，普通 slider thumb 无 outline 或 shadow（EP wrapper outline:none）。四组均实测。使用现有 muted-foreground/disabled surface 令牌，不再叠加透明度；禁用 switch 保留 thumb 左右位置及 aria-checked，禁用内嵌提示色改为 muted-foreground；可用 switch/slider 保留键盘操作及统一 focus-visible ring。复选、单选的已选/禁用断言通过，未改动其样式。
- 新增 inline-prompt 与 disabled option 回归后，修复前四组分别出现白色提示文字与禁用项鼠标 hover 的 accent 底色；修复使用实际 `.el-switch__inner-wrapper`、选择器 hover/selected 排除 disabled、禁用项中性色及原有选择标记。未改变选择状态或事件语义。未覆盖每一种自定义图标 slot、多选已选禁用项、所有 tooltip/popover 变体。
- EP switch 的键盘 Space 已改变 aria-checked 和 is-checked，原 `toBeChecked` 检查的是 native checked 属性，旧测试定位因此调整为 aria-checked + 可见根状态；不改 EP 实现。最终四组选择状态、四组字段及六个既有交互测试 14/14，零重试；共享样式全量 91/91，TypeScript、定向 ESLint/Stylelint、diff 检查通过。仍是现有 Chromium 与合成/Mock 页面，不代表真实 Chrome86 或全仓视觉审阅。

- 实际页面补充回归：selection-control-visual、settings-control-visual、toolbar-control-visual 18/18 Chromium 用例通过，另 1 个 warmup 通过；含四主题、设置选项联动、圆角滑块、工具栏及账号键盘操作。未开启历史截图像素比较模式，结论限于这些现有交互/样式断言。

## 第三批：抽屉、菜单表面与 Tooltip 关闭竞态（2026-12-08）

- 基准 ff85aa9f。新增 `overlay-surface-review` 独立合成夹具（无产品 API），旧样式四组失败：其中两组完整记录原生 460px drawer 在 390px viewport 左溢出70px、原生 close 20px/封装16px 且无焦点 outline、原生 header margin-bottom 32px、菜单内层非透明；另外两组先被 Tooltip 关闭后重新出现所阻断。菜单内层与外壳在本次主题下色值可相同，透明化是表面所有权治理，不宣称已观察到色差。原生 Popover 箭头与主体背景实测相同，不改样式。
- 原生 drawer 保留方向和调用方宽度/高度，max-width/height 100%，统一 card、阴影、header/body/footer、独立内容滚动；封装 drawer 保留不同表面与宽度角色。两类 close 28px、粗指针44px、focus-visible ring，保留标题排斥空间；不改 EP 焦点与遮罩机制。不全局重排 z-index（无新增层级缺陷证据）；现有 tooltip 高 z-index 策略待有真实叠层冲突再调整。
- Tooltip：通过先 focus 打开，再 hover 排队延迟打开，立即 Escape，并观察后续450ms，四套主题均复现重开。EP hide 仅关闭当前状态，公开 onClose 使用同一 delayed-toggle 计时器取消 pending onOpen，MrrTooltip 使用 onClose(event)，不吞 Escape，不关闭 hover enterable。修复后四组通过。测试显式移开鼠标以区分单独焦点路径与混合触发路径。
- 扩展窄屏内容滚动及 footer 留在 viewport、触屏 44px close 与标题不交叠（单次 DOM 几何采样，避免异步动画不同帧造成误报）、关闭后无可见 mask、Escape 焦点回归。最终独立 5/5，零重试；共享样式全量91/91、TypeScript、定向 ESLint/Stylelint 通过。触屏是 Chromium 模拟，不是真实手机。未全面复核所有自定义 Popover、嵌套浮层及真实 Chrome86。

- 真实 Mock 页面补充回归：design-vocabulary-overlay、dialog-migration-visual、overlay-confirm-refine、tooltip-migration-visual 16/16 Chromium 用例与1项 warmup 通过，零重试。含实际设置抽屉、退出确认、粗指针及轻量浮层；未开启历史截图像素比较模式。

## 第四批：分页禁用语义与标签尺寸（2026-12-08）

- 基准 35ae0d83。新增 `data-display-review` 合成夹具，原生 EP 表格、固定列、分页、标签、进度及空态；使用真实调色板函数。首次夹具因受控分页缺少必要监听未渲染，改用 defaultPageSize/defaultCurrentPage 后重新建立有效基线，不将夹具错误归为产品缺陷。
- 四组旧样式实测：无 background 的禁用页码 hover 获得 accent 底色和普通文字色、禁用 sizes wrapper hover 变色、分页 next 的 focus-visible 为原生1px；mrr 明暗两组小标签和普通标签均24px（gr8r 正常）。修复只排除 disabled hover、统一2px inset focus-visible、恢复 small min-height 20px，保留状态列24px独立约束及原生分页数据契约。
- 四组修复后4/4，零重试。固定列/普通列选中单元格底色一致；分页 next Enter 能前进；普通与紧凑 exception 进度条颜色相同、原生与公共空态文字色相同、标签尺寸顺序正确。未发现需要修改这些其他组件的证据。测试未覆盖所有标签类型、所有自定义进度条及固定列滚动组合。
- 共享样式及 AppEmpty/MrrStatusTag/MrrDataTablePanel 单元测试107/107；TypeScript、定向 ESLint/Stylelint、diff 检查通过。真实 Chrome86 与全站像素对比仍未执行。

- 真实 Mock 页面回归：pagination-spacing、business-table-style、table-control-overflow、public-status-controls、archive-empty-art 11/11 Chromium 用例及1项 warmup 通过，零重试；包含九个业务表格页面、320px 分页溢出、长状态标签与复制操作、空态恢复。

## 第五批：主题令牌及搜索表面所有权（2026-12-08）

- 基准 debbebce。实际 Mock 页面回归 `theme-surface-ownership.spec.ts` 以经典橙色预设 #C2410C 复现明暗主题搜索选中背景/描边仍固定蓝色（2/2 失败）；浅色无匹配文案因 secondary-foreground/50 计算对比度为3.41:1。暖色主题原本已有相同 primary-soft/border 覆盖，并非暖色选中态实际失败。
- 搜索 hover/selected 统一消费现有 primary-soft/border 令牌，移除暗色与暖色重复覆盖；分隔线使用 border 令牌。搜索两种空态改为 muted-foreground，不再叠加50%透明度。两种 wrapper 均使用 mrr-dialog-mask + overlayClass，故删除 glass-surface.css 冗余遮罩规则，保留 overlay-shells.css 唯一所有者和原有40%/28%设计值。真实搜索遮罩28%实测不变。
- Chrome86 color-mix 回退中主色 soft/border 改为运行时已生成的 EP light-9/light-7 静态色阶，保留默认十六进制兜底；暖色内联令牌仍优先。新增静态规则约束及所有权测试，未伪称真实 Chrome86 验收。旧版导航其他静态主色回退和低对比的 text-tertiary/text-hint 别名待独立测量，未全面修改所有色值。保留影像查看器等有意独立的黑色遮罩及绘制语义。
- 共享样式与主题色单元测试115/115；TypeScript、定向 ESLint/Stylelint 通过。最终 theme-surface-ownership、appearance-theme-color、nav-search、dialog-migration-visual 共12/12 Chromium 用例及1项 warmup，零重试，四套主题空态对比度均≥4.5:1、选中底/边颜色与令牌一致，覆盖主色色阶切换、原有菜单权限及弹窗抽屉。尚未执行全站截图像素比对或完整全仓 E2E。

## 第六批：文字对比度与旧浏览器主色回退（2026-12-08）

- 基准 76e77243。新增 `text-token-contrast.spec.ts`，四套真实 Mock 页面主题下采样三级、提示和次要文字在 card/background/popover/secondary/muted 五种表面上的计算颜色，按透明度合成后计算相对亮度。旧版4/4失败；经典浅/深、暖色浅/深的三级文字最低值分别2.88/4.13/3.01/3.96，提示文字2.18/3.10/2.25/3.01。取消三级与提示文字二次透明度，使用已验证次要文字令牌；外部链接确认页复制链接同样去除50%透明度（静态契约覆盖，未另测实际链接页面）。
- 四套主题复验全部通过，60组文字/表面组合最低值分别4.87/6.48/5.21/6.15；不宣称全站所有文字均达到4.5:1。合并导航搜索回归共8/8 Chromium用例及1项warmup通过，零重试。
- Chrome86导航选中背景、描边、焦点环改用已生成的静态EP主色色阶，保留缺失时默认值；删除已冗余的文字令牌回退。静态规则覆盖；旧浏览器未真实运行，暖色内联变量优先级保持不变。
- 累计改动综合验收：前端全量单元测试200文件1369/1369（含117项主题/共享样式测试），生产构建、类型检查、Chrome86静态产物门禁及其10项测试通过，Pages构建、Mock静态API覆盖244/244、现有静态站点冒烟通过。定向 ESLint/Stylelint 通过。兼容产物检查仍有非阻断提示：1处依赖container区间语法、39处Selectors Level 4、90处未包在supports内的color-mix（部分由变量级回退，不能直接等同90处缺陷）、10处硬编码动效时长。真实旧版浏览器、全仓E2E及截图审查尚未完成，不关闭最终UI验收。

## UI-08：累计改动综合验收（2026-12-08）

- 验收候选 `6b6e0d1a0f4e3031ffe4c22420abf1921ba68128`，基准 `16e77c17b1533921f52472c0bd5f2de8d4410a3b`。九个提交，36个文件（19产品、12 E2E/夹具、4单元测试、1文档），+1158/-111行。审查累计差异、业务变更边界及 diff --check；未对验收中的源文件做修改。无独立人类代码审查声明。
- `CI=true pnpm exec playwright test --workers=2 --retries=0 --reporter=list,json` 完整运行：166文件，707项 Chromium 实际浏览器 Mock 用例与1项 warmup，708/708；最终 reporter expected=708, skipped=0, unexpected=0, flaky=0；逐项确认单次执行且 passed，进程 exit=0，耗时885785.529ms（约14分46秒）。四套主题的 business-visual-audit 均通过，13个业务页面×5档视口×4主题共260组布局约束检查，包含标题唯一性、页面/共享容器无溢出及筛选控件尺寸。
- 代表性实际 Pages 构建截图：首页、系统信息、档案装箱×四主题×1440/390px，共24张；所有采样文档宽度不超视口。档案装箱8张在实际24条合成数据加载完成后重拍，非骨架屏；抽查经典/暖色系统信息页、首页及档案表格，原计数背景块消失，桌面与窄屏布局符合既有设计。不是所有页面人工审阅或历史截图逐像素比对。构建产物沿用第六批成功构建的相同产品源码；本地未注入正式发布工作流专用的 build-info.json，不能当成正式发行身份凭证。
- 兼容债务分类：1处依赖容器查询区间、39处产物高级选择器、10处源码硬编码动效时长仍为既有非阻断提示；90处直接混色声明已保存逐条清单（背景44、边框33、阴影11、文字2）。登录品牌区两处文字由 browser-compatibility.css 显式回退至 foreground。唯一无混色回退块的 views CSS 分块有3条工作台装饰声明（空态底色、已选色样底色及阴影）；源码保留空态虚线边、文本、色样边框及 aria-pressed，但未用实际 Chrome86 验证降级表现，不能认为所有装饰/状态在旧版视觉等价。其他分块存在回退块不意味着逐条覆盖。未为降低警告计数重写已通过的控件。
- 本地证据目录 `~/Documents/MRR-local-artifacts/ui08-6b6e0d1a/`：full-e2e.log、full-e2e-report.json、ui08-status.json、color-mix-inventory.json、pages-visual/（metrics.json、settled-archive-boxes.json、24张PNG）；全量日志 SHA256 `34063cf670e008f4f48aecf4d94788d3ba236358cc5890b9a68ee785ca13ef7b`。第六批全量前端单元1369/1369、生产构建、Pages构建及冒烟、Chrome86静态门禁均已通过。
- 结论：UI-01—UI-08 本地现代 Chromium/Mock 首轮治理与综合验收通过，可作为后续评审候选。真实 Chrome86、真实触屏设备、生产数据场景及全部历史像素快照比较仍未完成；不声称全站视觉无缺陷或旧浏览器完全兼容。未推送、未合并、未改变 VERSION、未发行。最终合并/发布及旧浏览器实机验收按后续明确授权进行。

## 人工验收补充：描边按钮背景统一

- 旧 Pages 用户管理实测查询/重置 `rgb(248, 250, 252)`，创建用户 `rgb(255, 255, 255)`；筛选栏 business 主色描边局部使用 card 底，而普通按钮使用 background。五种语义描边的独立真实 Chromium 测试在四套主题全部复现透明底与普通底不一致。
- 新增 `--mrr-button-outline-bg` 单一底色令牌：经典沿用 background，暖色及局部暖色预览沿用 card；普通、五种语义描边、筛选 business 共用。保留主按钮实色、文字/链接透明、危险语义、hover、disabled 及 loading 行为。未改变业务流程。
- 共享样式96/96；用户管理、选择控件、按钮迁移与状态回归20/20 Chromium及1项预热通过，零重试；Pages构建与本地实际用户管理底色复验通过。未重新执行全仓E2E或旧浏览器实机验收。

## 人工验收补充：统计明细筛选与列表合卡

将独立档案筛选卡迁入 MrrDataTablePanel 的 filters 插槽，删除重复标题、说明及局部内边距回退，保留字段宽度约束、原查询与高级筛选逻辑、两种展示模式及分页。统计明细及公共面板单元46/46、定向 Chromium 3/3 与预热1项通过，Pages 构建和实际构建页面的合卡结构复验通过。未重新执行全仓 E2E。

## 人工验收补充：病案明细档案袋紧凑设计（2026-12-08）

- 由两张错位装饰纸简化为静态短页签，保留科室色条（2px），统一卡面、圆角、边框、阴影令牌；移除悬停位移与箭头装饰动效，选中保留描边、柔和2px外环及文字，键盘保留独立内侧轮廓。保留选择、复制、查看影像的独立按钮和原业务契约；姓名缺失改为明确提示，科室/出院日期均缺失时合并说明，不改变数据值。
- 网格最小宽度340→300px、间距16→12px，同步修改整行分页计算及列数临界/并发响应测试；页面大小仍以18条为基准向上补齐整行。旧版浏览器静态卡面和选中回退保留，不声称实际Chrome86验证。此处紧凑卡片选择环为2px，区别于原DESIGN.md第10批历史记录的3px。
- 统计明细和共享样式单元137/137，四套主题六档视口（1920/1440/1100/760/390/320）布局及分页与键盘检查，原分页/列表模式回归共5/5 Chromium及1项预热通过，零重试。ESLint、Stylelint、Pages构建通过。实际构建经典浅色1440px：卡高274.09→211.09px（-23.0%），宽1126px仍3列；1920px宽1606px为5列/20条。截图与测量记录位于本地 `~/Documents/MRR-local-artifacts/folder-density-20261208/`。未重跑全仓E2E，未推送或发布。

## 人工验收补充：统计明细 Mock 患者数据（2026-12-08）

复用共享32名合成患者及64条扫描记录，通过 archiveId + BAH + BRXH 校验关联，补全姓名、患者ID（合成BRXH）、科室、出院日期和稳定统计行ID；保留既有异常编号和未扫描场景，无法关联时不伪造患者信息。入院/出院/归档时间满足日期顺序。统一统计列表与两个CSV导出路径的投影及筛选（姓名、ID、科室、设备和日期），直接导出列与后端一致；数据交换仍保留原模板字段。Mock单元61/61、Chromium8/8及预热1项、Pages构建与实际构建档案袋/列表复验通过。未触及生产数据或后端，未重跑全站E2E。

## 人工验收补充：档案袋信息重心与选择状态精简（2026-12-08）

移除档案袋持续选择状态、标签、光晕、整卡选择按钮及列表默认选中行；原选择仅服务当前患者指标，改为当前页影像页数。姓名与病案号使用16px主层级，上架号14px，序号/页数移至底部，科室色限定于小页签，保留复制及显式查看影像操作与键盘焦点。删除选中态的强制颜色覆盖和混色回退。统计明细及共享样式单元137/137、Chromium6/6及预热1项、Pages构建及实际构建卡片复验通过；未重跑全仓E2E，未推送或发行。

## 人工验收补充：档案袋留白与复制操作（2026-12-08）

页数移至右上角，移除病案类型标签（列表与筛选字段不变）；两个编号统一14px/400，卡面内边距16px、区块间距12px。精细指针下仅对应编号区域悬停/聚焦显示复制按钮，预留尺寸且隐藏时不响应指针，触屏仍可见。137项单元、6项Chromium及1项预热、Pages构建与实际构建卡片验证通过；未重新运行全站E2E或旧浏览器实机测试。
