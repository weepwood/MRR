# MRR 组件归一化专项

状态：实施中，2026-12-09。基线 c940f879；唯一开发入口 ~/Documents/MRR / integration/local-development。不新建工作区，不自动推送发布。

## 目标和约束

底层控件采用 Element Plus；具有共同行为的业务组件由 MRR 共享封装拥有，样式从现有 tokens、主题和公共桥接读取。不是所有原生控件都必须封装：按钮、输入、选择器等成熟基础控件继续直接使用；游标/偏移分页、独立阅读器、单选组与内容页签等按语义保留。禁止机械替换标签，禁止新增第二套令牌或为了视觉延迟安全清除。以审核注册申请的关闭体验为弹窗基准。

## 基线和推进顺序

统计 src 中 204 个非展厅/测试目录 Vue 文件的静态开始标签，扣除底层封装自身，不代表运行时实例或缺陷数量。确认框另统计静态 confirm 调用。原生旁路不等于必然有缺陷。

| 阶段 | 基线 | 本轮状态 / 下一步 |
| --- | --- | --- |
| 1 普通弹窗 | ElDialog 17，MrrDialog 12 | 已迁移记录详情、患者编辑、装箱编辑；剩余 14 / 15 |
| 2 抽屉和确认框 | ElDrawer 3，MrrDrawer 2；ElMessageBox.confirm 3，actionDialog.confirm 29 | 审核宽度/销毁策略、确认取消异常、权限/重复提交和请求队列 |
| 3 Tooltip | ElTooltip 6，MrrTooltip 7 | 优先 MrrTableActions，保留禁用原因可见、启用按钮键盘焦点、Escape 与触屏；存储/阅读器特殊提示单独验证 |
| 4 页签/分段 | ElTabs 6，MrrSegmentedTabs 3，ElSegmented 7，ElRadioGroup 21 | 先按内容页签/单值选择/卡片单选分类；共享选中层几何、动效及键盘契约，不强行把 radio 变成 tab |
| 5 状态与反馈 | ElTag 90，MrrStatusTag 16；ElEmpty 1，AppEmpty 46；ElSkeleton 5，AppLoading 36 | 仅业务状态收口至统一语义色；分类/方法/HTTP 状态码按真实含义保留，失败不伪装空态；骨架匹配最终布局 |
| 6 业务分区与筛选 | ElCard 6，MrrSectionCard 72；ElButton 456，MrrFilterActionButton 34 | 只收口同类分区和搜索/重置行为，指标卡及普通按钮不机械封装 |
| 7 菜单与分页 | ElPagination 14，MrrCursorPagination 3 | 同类菜单共享视觉与键盘契约；保持分页后端协议差异 |
| 8 综合验收 | 待推进 | 四主题、窄屏、正常/减少/关闭动效、焦点、快速重开、权限/请求归属、全量单测、生产构建、兼容检查 |

## 第一期 A：三个已确认问题的普通弹窗

- 记录详情迁移 MrrDialog，显式 footer=false、destroyOnClose=false、禁止遮罩关闭，宽 720px；保留详情内容及其原来的持久化策略，不引入默认确定按钮。
- 患者编辑、装箱编辑迁移 MrrDialog，保留原宽度、关闭限制、提交锁、业务事件与 closed 后清理；会话/权限失效清理仍即时。底层仍为 ElDialog。MrrDialog 增加 destroyOnClose 可配置参数，默认 true 不改变现有审核注册等调用。
- 增加逐帧 E2E 中的共同业务 shell、挂载 body、记录详情无页脚断言；此前遮罩/内容层同步与末帧不回弹断言仍保留。未声称迁移前后像素完全相等。
- 新增源码门禁：component-ownership.test.ts 冻结剩余原生 Dialog、Drawer、Tooltip 调用路径及数量；展厅和唯一底层 owner 明确排除。迁移一个调用点即删减清单，不新增旁路，确有必要的永久例外必须写明依据并专项验收。当前清单是迁移债务，不是永久允许清单。静态标签门禁不涵盖别名动态组件/render 函数，后续考虑 AST 强化。
- 当前剩余 14 个直接 Dialog 调用：存储预览、查询诊断、审计详情、首页设置、访问日志、OCR 回退预览、OSS 能力、OSS 凭据、OSS 迁移预览与上传结果、患者导入、运行错误、历史配色、查询历史。优先只读详情，其次业务编辑与长表单，最后敏感凭据/导入/诊断及特殊层级。每处迁移前核对原来关闭、卸载、滚动、焦点、请求取消及 scoped CSS；不要把凭据清理延迟至 closed。
- 验证：定向 6 文件 56 项通过（含旧归属检查 16 项）；更新门禁后独立 17/17 通过，TypeScript 与定向 ESLint、diff 检查通过。Chromium 完整专项 26/26，含审核/记录/患者四主题逐帧 12 组、取消重开、保存保护、装箱窄屏与注册审核；仅合成数据。Vue router-link 桩及 Vite 未来加载器警告仍存在；未全量单测、生产构建或真实 Chrome86/医院验收。
