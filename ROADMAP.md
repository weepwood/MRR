# MRR 唯一活跃任务池

定位：Windows 单机、医院内网、模块化单体。当前处于本地架构简化与产品收口，非正式发布。以实际 Git 工作树为准；不擅自推送、合并、发布。历史文档和证据不再作为重复任务队列。

| 优先级 | 当前任务 | 状态 / 停止条件 |
|---|---|---|
| P2 | [组件归一化与交互一致性专项](docs/design/component-normalization-20261209.md) | 本地已完成 17/17 原生业务弹窗静态迁移、公共退场、长详情布局稳定及个人设置页脚/错误布局；抽屉 3/3、确认框 3/3 已收口；Tooltip 6/6 已收口；分段控件 11 组纯文本选择、六处内容页签键盘契约已收口；打印图形单选保留；加载/空态原生旁路已收口（5+1），状态标签累计50处迁移，40处普通标签完成静态归属审查；两处动态浮层（扫描内容 Dialog、OCR Drawer）及动态归属门禁已收口；业务分区卡6/6静态迁移完成，指标卡保留独立职责；筛选栏首批病案检索及患者即时筛选已收口，专用工具栏保留；普通命令菜单4处迁入共享实现，账号及虚拟上下文保留专用契约，Escape与焦点恢复已验证；生产源码 lint 债务首批清零，完整前端单测1448项与生产构建通过；实验脚本/pnpm策略已收口，正式前端pnpm lint全绿；CSS桥接重复规则7组及跨模块回退首批收口，最终构建/兼容静态检查通过；命令菜单特异性首批收口（important 81→77），直接未保护混色78→72；下一步侧栏/病案样式特异性及剩余Chrome86降级、累计审查与综合验收。真实 Chrome86/医院现场及发布门禁仍未完成。 |
| P3 | [特殊比例影像与阅读器专项](docs/engineering/archive-long-image-20261208.md) | 本地完成：特殊比例平铺、长图阅读、边缘翻页、双排列、全屏互斥、视口恢复、显示增强与二维导航；新增大病案图片资源窗口及邻页预加载，600 页压力、统一浮动工具栏、毛玻璃、二维视口、焦点及分类布局均已完成本地专项，用户授权纳入 v1.2.4 候选；正式状态以 PR、主线门禁及 Release 为准。 |
| P3 | [影像档案袋查询入口视觉优化](docs/engineering/archive-lookup-surface-20261208.md) | 本地完成，追加隐藏规则说明、10 条最近查询和 14 条关联 Mock 历史；26 项单测、10 项 Chromium 用例、类型检查及定向 lint 通过；用户授权纳入 v1.2.4 候选，正式状态以 PR 和 Release 为准。 |
| P1 | [V1.2.2 发布收口](docs/engineering/v1.2.2-local-candidate.md) | 已正式发布：main/tag `e5db3fcd`，PR #923，Release run 47726356101 完整门禁与 Windows 恢复通过，正式 JAR/ZIP 已下载并校验；现场 #350 继续独立跟踪。 |
| P1 | [#480 历史响应最小化及容量治理](docs/engineering/archive-history-response-minimization-480.md) | 本地修复失败正文写入与投影；第二轮兼容式游标分页，每页100、每刷新10页上限及部分提示；后端53/53、隔离PG 1/1（249行无重漏）、前端37文件287/287、2万合成行使用既有索引。无迁移、未推送；旧无界调用退役、独立记录工作台、专用403浏览器及现场验收仍待推进。 |
| P1 | OSS 凭据只写管理 | 已合并：PR #895（`2f78d0d7`）已进入 v1.2.1；独立凭据入口、权限及二次验证、加密与审计。真实 OSS、Windows 和医院部署验收独立跟踪 #350；关联 [#894](https://github.com/weepwood/MRR/issues/894)，见[实现与验收](docs/engineering/oss-credential-management-20261204.md)。 |
| P1 | 1.2.1 发布收口 | 已发布：[v1.2.1](https://github.com/weepwood/MRR/releases/tag/v1.2.1) 固定主线 `04ca545a`（#922），2026-12-06 09:08 UTC；已核实 JAR、Windows ZIP、JAR SHA256 和候选清单存在，未重新下载校验或现场部署。旧协议退役待 #715 现场兼容确认，现场验收 #350。见[发布说明](release-notes/1.2.1.md)。 |
| P1 | [#903 角色编辑并发前置条件](https://github.com/weepwood/MRR/issues/903) | 实现已由 #904（`80efe446`）合入 v1.2.1；锁内校验角色状态指纹，过期409、缺失400、不写审计；历史候选真实PG/HTTP 24/24、前端11/11、TypeScript/ESLint通过。Issue 仍开放，后续核对验收及现场状态，不重复开发。 |
| P1 | [#715 身份证查询协议收敛](https://github.com/weepwood/MRR/issues/715) | 患者关键词及 Excel 请求体迁移已由 #906（`e7544048`）合入 v1.2.1；#902 草稿（`b6277508`）整合旧协议退役，基于 `04ca545a` 的本地 merge-tree 无冲突。草稿检查有跳过项，不等于完整门禁；#712/#722 保留至替代范围和现场调用方迁移批准，禁止提前启用410。 |
| P1 | 种子凭据与首次管理员启用 | 已由 #892 合入 main，最终版本候选仍须验证；关联 #870，见[方案和验证](docs/engineering/seed-bootstrap-20261203.md)。 |
| P1 | 跨标签页会话资料竞态 | 已由 #890 合入 main，定向测试与远端门禁通过；真实终端及更广历史隔离继续跟踪 #480，见[会话复核](docs/engineering/session-profile-race-20261202.md)。 |
| P1 | V1.2 主线整合 | 已由 #887 合入 main（`9e12efad`）；实际候选及合并后主线门禁通过。现场与正式发行验收继续独立跟踪，见[整合记录](docs/engineering/v1.2-main-integration-20261202.md)。 |
| P1 | [#885 档案会话本地状态清理](docs/engineering/archive-session-privacy-20261202.md) | 目标范围已由 #886、#887 集成并关闭 #885；跨标签页资料竞态修复见 #890，更广历史隔离保留 #480，现场验证待办。 |
| P1 | [#883 登录错误日志脱敏](docs/engineering/login-error-redaction-20261202.md) | 两条合成请求失败路径已复现并验证修复；远端结果以 PR 对应 SHA 为准。 |
| P1 | [#98 敏感下载缓存头](docs/engineering/sensitive-download-cache-20261202.md) | 三条下载成功响应已完成本地缓存头及权限、流式失败验证；远端以 PR 对应 SHA 为准，其余接口和现场网关仍待核对。 |
| P1 | [#879 发布构建排除机器专用配置](docs/engineering/release-profile-exclusion-20261201.md) | 本地干净构建和合成 JAR 拒绝路径已验证；现有制品、历史记录及现场配置仍需单独处理，远端结果以 PR 对应 SHA 为准。 |
| P1 | [#873：发布工作流 pnpm 缓存](docs/engineering/ci-pnpm-cache-873.md) | 进行中。负责人 Codex；分支 `codex/873-ci-cache`，独立工作区 `D:/Project/MRR/.claude/worktrees/codex-873-ci-cache`，基线 `de4241bd`。已本地修复并完成定向验证，依赖 #879 的产物配置排除；两类 Actions 路径和 `pr-gate` 以 PR 对应 SHA 的实际结果为准。 |
| P1 | [#870 管理员恢复手册](docs/engineering/admin-password-recovery-review-20261201.md) | 已修正接口、随机口令及手工 SQL 约束，9 项定向测试与隔离 PostgreSQL 16 合成账号、并发锁定场景通过；真实日志策略及现场恢复仍待验证，远端门禁以 PR #871 对应 SHA 为准。 |
| P1 | 最终安全契约 | 基于948b36d7独立实施，见[高风险提案及证据](docs/backend/final-security-contract-20261129.md)。首批导出开始/检查点/事务发布授权：真实PG RED9/11，GREEN53Java/45PG及追加13PG；单Token在途角色写真实HTTP RED1/2，复用事务账号围栏与单会话注销，76Java/30PG通过、锁快照观测修正后5PG通过；账号/角色事务审计真实PG RED2/2、GREEN34Java/33PG及追加3PG通过，新增前向迁移20261129001600；Windows单实例/独占恢复契约已补文档。第二阶段首批人工改类/建议审核事务授权及OCR批次子任务权限，RED3/4、最终8Java/36PG通过；第二批自动分类撤权/取消竞争RED2/2、GREEN8Java/38PG，OCR成果及回退复用事务围栏；第三批患者/影像/装箱/修复工单复用MedicalAccess，真实PG RED5/5、GREEN60Java/82PG；第四批外部准入审计 RED5/6、GREEN16Java/15PG，追加真实本地文件流验证；累计243Java/169PG全部通过，迁移复验通过。上一候选已冻结；第三阶段四类正式导入真实PG RED4/4、定向15Java/21PG分批通过，第三阶段内部敏感披露直接持久准入（RED4失败1错误、18PG及追加6PG通过）、旧OSS删除范围RED6/7、1000/10000/100000行真实PG容量探针3/3，统一305Java/194PG全部通过；最新本地候选冻结，正式发布仍阻塞于真实负载及审计容量/保留/ACL策略确认、其余未独立验证入口、完整CI/覆盖率及实际合并树、医院现场门禁。禁止恢复冻结实验引擎或跨实例架构。 |
| P1 | 医疗权限及字段 | 优先患者/病案、影像、导出、OCR、外部调阅和存储写入。复用[276条矩阵](docs/backend/api-resource-review-batch13.tsv)，54条已有定向真实响应，222条未有；同类风险参数化验收，不追求重复覆盖数量。病案主档有效关联及字段投影PG已验，实际HTTP和旧调用方待验；OCR工作者历史事实错配已修复，OCR与分类25项PG定向通过，未穷尽并发源变化；导出成功文件长度错配拒绝已修复，34项PG及45项Java定向通过，同长度损坏及现场存储仍待验；凭据改密/重置条件更新及冲突处理已修复，64Java/2PG通过，账号停用/恢复递增凭据版本已修复，82Java/4PG通过；管理员在途授权：0ea9eb4e 上真实 PostgreSQL 16 新增批准/拒绝注册竞争测试均 RED（6项中4通过2失败，单测23/23）；后续 948b36d7 已为批准/拒绝增加共同管理员角色锁并保留两项 PostgreSQL 竞争测试，3b65184b 继续补充会话和审计围栏。2026-12-01 校正交接：1617f8a1（业务源码同 de4241bd）在隔离 PostgreSQL 16.16 上实际运行批准/拒绝撤权竞争测试 2/2 通过；测试使用事务模板，真实 HTTP、Spring 代理、Token 撤销交错和最终合并树仍须验证，不能据此放行发布。创建账号/管理员重置密码等相邻路径需定向验证，非已证实缺陷；患者敏感字段独立授权需求仍待核对；导出显式异常日志及患者诊断字符串已收敛，83Java定向通过，全局异常现有脱敏编码器21Java复验通过；框架自由文本与外部账本仍待审查。 |
| P1 | 默认审计可靠性 | 明确医院审计保留、故障与容量要求；内存模式崩溃/满容量丢失风险不得隐瞒。已复核默认执行器500队列、1000含在途缓冲、失败恢复50条/5秒定时边界及现有监控规则缺项，复用38项历史定向测试（后端源码未变），补充[默认访问审计故障处置](docs/engineering/mrr-data-operations-runbook.md)；以实际Micrometer注册器确认3个gauge名称，复用现有Prometheus规则新增丢弃/默认缓冲满/按实例指标缺失3项告警，官方3.5.0 arm64工具SHA256核对通过，合成时序RED→GREEN、生产及本地配置校验28条规则通过，现有监控CI扩展至integration/v1.2并执行规则测试；实际配置复查确认Alertmanager的local-dashboard接收器无外发集成；规则CI通过不代表通知送达。bf580b33 实际 Spring 代理两种 Bean 注册顺序排队1条均正常排空；关闭后提交静默返回、落库0/pending0/dropped0，以及模拟数据库不可用停止仍pending1均已复现。新增异步日志执行器停机拒绝异常，保留运行期饱和 CallerRuns；HTTP 完成回调单独counter计数及不含正文错误日志，原HTTP指标/MDC不变，既有丢弃告警OR匹配新counter，同实例去重；Java RED 26项中3项失败/错误，最终41/41（含满队列与真实Spring代理/Micrometer采集）、promtool新增场景RED→GREEN，生产及本地配置28条规则有效、内部文档构建通过。Alertmanager 0.28.1官方校验通过，原配置接收三类合成告警但无外发；隔离回环Webhook触发/恢复6/6。停机最后样本未必可抓取，进程崩溃及未落库记录仍有丢失风险。实际现场采集、获准通知渠道与接收验证、停机丢失和院方告警阈值仍待核实。关键审计缺陷按真实要求最小修复，禁止扩张冻结引擎。 |
| P1 | 迁移及外部调阅 | 保留UUID/来源/条件更新和[独占维护](docs/backend/migration-maintenance-batch13.md)，迁移活动任务轮询空响应、错误ID、缺失ID已复现（RED 3/21），按当前任务身份拒绝异常响应并保留已有状态，复用停止轮询及手动刷新恢复；OSS四个测试文件79/79、Chromium任务监控及缓存轮询4/4（含真实页面错误ID恢复和离页60秒无请求）、ESLint及vue-tsc通过；迁移记录和日志在途响应乱序及旧finally提前关闭加载已复现（RED 2/18），沿用历史读取代次与缓存暂停恢复，补3项回归（含离页旧错误/返回补读），OSS四文件82/82，相关Chromium四文件19/19及ESLint、vue-tsc通过；仅验证合成接口，不证明实际迁移数据完整。实际OSS/NAS、外部流终态和断流待验；无多实例生产需求不做自动跨主机接管。 |
| P1 | [#872 数据库初始化文档复核](docs/engineering/flyway-init-review-20261201.md) | 复核历史页面构建边界及旧结构快照移除；依赖 #871 与缓存修复合入，并须对最终合并树完成数据库和文档验证。 |
| P2 | [#893 侧栏目录展开回归隔离](docs/engineering/sidebar-login-menu-893.md) | 已验证全站设置可污染非手风琴用例，复用现有隔离 helper；受控RED、重复6/6、扩大Chromium7/7、组件4/4及ESLint通过。原CI失败根因与Chrome86仍待复核，保留Issue。 |
| P2 | [影像平铺 Chrome 86 比例回退](docs/engineering/archive-wall-chrome86-20261202.md) | 本地旧引擎布局及隔离 Mock 交互验证通过；远端状态以对应 PR 和 SHA 为准，医院现场环境待验。 |
| P1 | 打印工作台UI与交互优化 | [阶段切换与后续路线](docs/engineering/print-development-roadmap-20261129.md)：暂停新增图像算法、像素分析及扫描缺陷研究；首批数值交互已提交，第二批Inspector整行滑块、单项复位、双端点色阶及参数分组通过17项Chromium回归（经典/暖色明暗、宽窄布局）；第三批[工作台集中UI优化](docs/engineering/print-workspace-ui-20261129.md)：三级设置区、纸张可视化、边距拖动、影像排序、预览、预设及输出交互；保持算法研发暂停。历史第三至六批归档，正式发布仍冻结。 |
| P3 | [打印建议测试耗时](docs/engineering/print-advice-test-runtime-20261201.md) | 本地定向修正与逐字节变异验证完成；远端门禁以对应 PR 与 SHA 为准。 |
| P1 | 档案袋与打印本地冻结 | 现有Mock、影像阅读和打印候选累计收口，见[验收与回退记录](docs/engineering/mock-data-governance-20261129.md)。221单测、42浏览器（含预热）、定向静态检查、Mock 231/231通过；只做本地提交，正式构建、医院现场、真实旧终端及完整CI仍待验。新增功能冻结。 |
| P2 | 核心业务交付 | 病案查询/影像阅读/患者/装箱/OCR/导出/系统管理，优先已证实的操作缺陷；不新增业务平台。 |
| P2 | 代码与UI维护 | 仅有证据的重复、失效机制及过度封装；遵循设计规范和Chrome86，不因行数拆类、不改变视觉契约。患者列表请求归属复用已有逻辑，26前端/4浏览器通过；患者统计及编辑在途生命周期8个故障场景已修复，37前端/10浏览器通过；装箱明细/箱号查询及编辑删除生命周期5个故障场景已修复，36前端/4浏览器通过；影像分类/查询/外部会话生命周期4个故障场景已修复，123前端/6浏览器通过；统一设置确认快照及提交互斥4个故障场景已修复，71前端/6浏览器通过；运维维护模式与权限快照6个故障场景已修复，85前端/5浏览器通过；数据治理人工决策历史缺失响应被误作空白已复现（新增测试RED 1/5），复用现有错误状态与重试修复，数据关系5个测试文件43/43通过，定向ESLint及vue-tsc通过；诊断既有取消/重试/窄屏浏览器用例已复核，导出取消后迟到轮询恢复处理中已实际RED（1/6），复用共享导出任务代次，取消互斥及失败恢复轮询，扩展23个数据关系/影像/导出测试文件195/195通过；Chromium定向24个业务用例+1个预热25/25通过（含三种文件真实下载解析、诊断及修复工单窄屏/深色），ESLint及vue-tsc通过；推送ad9c2399后Pages冒烟45872350415在整案ZIP下载超时；延迟患者响应的真实浏览器RED复现按钮早启用、点击静默返回，双布局禁用条件与现有查询生命周期同步；任务状态GET复用限次重试（最多额外2次，不重试写操作）；60项API/生命周期测试、5项Chromium业务用例及本地完整Pages构建和静态冒烟通过，Mock静态匹配231/231。远端05441181的Pages静态构建与冒烟已通过（45873795689），随后定向Mock回归因记录详情/注册审核弹窗几何断言失败及10分钟步骤超时而失败；下载原始失败trace和截图，1440px截图两弹窗均以约715px为水平中心，符合10px滚动槽下的布局视口；本地原三组中两组8/8（含预热）通过。统一记录/注册审核/拒绝申请居中断言相对真实浮层区域并核对浮层与根节点边界，仍保持1px容差；定向浏览器11/11和ESLint通过。累计PR选中67个spec，步骤预算由10增至20分钟，保留全部用例和重试，Linux新SHA仍待复验；a4165d34远端Governance Gate及monitoring-validation均已通过（45875919472、45875919316），Pages运行45875919296定向回归完成296通过、1失败、1不稳定（13.1分钟，未超预算），原弹窗失败未再出现；返回顶部隐藏位置稳定失败按实际布局视口右边界验收，设置页等待表单就绪及可滚动范围再操作，保留原键盘和滚动断言；本地19项Chromium通过；a4165d34 Quality Gate 45875919437最终因完整浏览器466/500失败，34项失败阻断正式JAR/离线包/Windows及恢复；独立Mock服务实际PUT冲突全站外观并GET核实，原图表圆角20px→10px（明暗各1）及标题plain→card共3项RED，复用既有isolateLocalVisualSettings隔离16文件本地视觉读取，原3项GREEN，覆盖全部34项旧失败的扩大定向Chromium40/40（2 worker、零重试、1.5分钟）、全站设置及同步单测25/25、定向ESLint通过；不改变生产全站同步、Mock接口实现或测试断言，bf580b33 远端45887753572完整Chromium501/501（22.3分钟）、真实JAR2/2；Pages45887753527定向342/342（13.2分钟）、Mock API231/231，四工作流全绿；ed5cbc26 Quality Gate45925571189及治理/监控通过，Pages45925571153窄屏装箱与明暗设置分区各重试2次仍失败并耗尽20分钟预算；下载真实trace，装箱读取gr8r深色全站设置导致白字断言实际rgb(29,36,73)，独立Mock注入trace原配置同签名RED，复用既有视觉隔离助手（另补患者本地窄屏配置）；设置两主题均在第7分区耗尽单测30秒，拆为22个独立分区/主题测试，保留88个视口场景及全部断言、原30秒/20分钟门禁；两文件29/29（2 worker、零重试、22.4秒）、ESLint通过，待Linux复验；人工决策追加历史在服务端403后残留案件与决策证据已复现（RED 1/6），复用isSessionAccessDenied及现有代次清空当前上下文，普通网络失败保留已加载证据，过期拒绝不影响当前案件；扩展数据关系5文件47/47、人工决策实际Chromium 1/1（含复验拒绝及恢复）、ESLint和vue-tsc通过；客户端PDF切换选页/离页后继续取图与合成已复现（新增2项RED），复用AbortController与现有代次主动取消fetch并在解码边界停止后续合成，29项PDF/打印/取图测试及实际ZIP/PDF Chromium 1/1、ESLint、vue-tsc通过；单张已开始的解码不能即时中断，完成后释放，不宣称长期内存压力已验；用户/内部手册与README补充操作及验收边界；第二轮按源码修正旧编号补零、PDF执行模式、定时质量检查及工单边界、OSS入口权限等过时说明，重排高频操作步骤和图文，累计15张本地SVG；文档20项测试、双站构建、桌面/窄屏30次页面检查、32次图解及原图加载、15图边界和2项键盘原图验证通过；用户站未携带内部图解，预览明确绑定127.0.0.1；第三轮依据隔离Mock实际1440×960组件矩形、标签及经典浅色样式重绘查询/三栏影像/数据关系/运维总览，保留逻辑图语义并统一色彩，累计16张SVG；双站构建、文档20项测试、明暗/宽窄屏40次页面、40次原图链接、16图边界、4项键盘原图及内外站隔离通过；纠正查询历史的服务端与会话边界、迁移/文件权限、导出架构及来源回退说明。不修改业务能力或发布结论。其他跨会话回调、真实后端并发编辑、长期影像资源压力及其他页面待审。 |
| P1 | CI/CD 效率与可靠性 | 本地实现并验证：统一 Mock E2E 至 Quality Gate，Pages 保留静态验收；完整累计差异下草稿延期候选且明确阻断合并，Ready 恢复完整候选；独立文档门禁、可信运行时缓存、视觉写入隔离。Python 273 项（268 通过、5 既有跳过）、浏览器定向 43+84 项通过；43 个用例双分片本机 60.31s→52.41s，进程累计 102.72s，暂不默认分片；双站构建、Pages 冒烟、actionlint 通过。补充准入/报告与手动双分片入口：Python 278项（273通过、5既有跳过），521个Chromium用例清单261+260零重复遗漏，实际CI模式JSON/JUnit报告通过；旧707a49d3四工作流已全绿（Pages45929413251、Quality45929413272含Windows恢复），Pages定向18.68min、完整Mock19.83min、候选构建26.65min；47063b90首轮远端治理/监控/Pages全绿，Pages build 20.65→1.87min且静态冒烟32s；完整Mock单次29.65min，521业务用例519首过2 flaky、预热1通过，docs通过；集成NAS容量异常实际失败（1309单测中1错误）并由pr-gate拒绝。NAS释放竞争同源码压力RED→GREEN（4独立隔离器共40万次），定向24/24，待Linux复验。NAS修复8b718c95远端45936420235集成build通过；两项flaky已取得远端具体异常，动画取消与查询虚拟时钟确定性修复，隔离副本旧行为2项RED、恢复后重复6/6、实际工作树29/29零重试；独立双Runner实验45936230623固定47063b90且PR合并树相同，两分片261+260业务ID全部首过、零重复/遗漏/重试；单Job30m26s→双Job墙钟15m16s（-49.8%），累计Job27m34s（-9.4%），同树一次实测而非账单，暂保留可选入口；最新NAS集成7.32min（含后端、真实JAR联调）通过；完整候选Windows缓存待复验，不等于已发布或医疗权限通过。见 [分层 CI 与发布验收](docs/engineering/ci-tiered-verification.md)。 |
| P1 | 版本收口 | 固定候选SHA，按依赖顺序分段审查累计diff；944ff7e3首轮全前端1164/1164、Python255通过5跳过，后端1304项发现1个历史隐私断言漂移，已精确同步测试/文档且34项定向通过；a7ded32d双独立PG解决环境阻塞，1304单测/235集成及45PG类/两项JaCoCo门禁通过；生产前端、Chrome86静态、双文档构建通过；补16项业务API及会话测试后1180前端、函数73.17%覆盖率门禁通过；318d0c6c完整Chromium477/499，22失败均有通过的修复后定向复验，模拟用户差异已定位为注册分步异步重入意外POST，修复后原复现链及正常显式注册20/20，0ea9eb4e 完整 Chromium Mock 499/499通过（11.1分钟，退出0），原22项失败已收口；修复后1180前端/覆盖率门禁、真实JAR原生PG16联调2/2通过；固定Windows运行时取得并核验，0ea9eb4e 内部JAR与Windows ZIP外层3份SHA256、包内1195文件SHA256、路径及内嵌Git身份复核通过；该SHA真实JAR+PG16联调2/2及Python258通过5跳过、构建通过。新增P1授权竞争仍阻塞新候选；Windows实机及正式CI仍待；发布迁移上限已同步；旧正式基线合成数据直接/分段升级及空库安装3/3通过。合成旧库原生备份/独立恢复/升级及损坏归档拒绝已验；bf580b33 四工作流全部通过；完整Quality Gate 45887753572实际PR测试合并SHA 756da8b108bf4393d1bc6eec826b1e8d42574495，Java1304/235零跳过、生产前端及双文档、完整浏览器501/501、真实JAR2/2、Windows PowerShell5.1实际备份恢复及pg_ctl失败恢复、PR Gate通过；下载留存JAR独立校验98854733字节、SHA256 747c1b42eb0816572edd059e44b4a93d57ba35e3a12153a1a1d19db866902c2b、CRC及内嵌Git身份/前端首页一致，完整ZIP仅CI校验未保留。以上为历史通过基线，本轮审计修复新SHA仍须CI验收。实际医院副本、Windows现场安装与ACL、真实Chrome86/存储及独立安全复核未完成。授权后执行，现不发布。 |

## 冻结及非目标

[实验候选及发布阻塞](docs/backend/governance-stage-freeze-batch13.md) 是既有边界。自定义审计存储、双阶段分组、快照优化、条件OSS、外部严格候选保持默认关闭；不删除密文/账本/钥匙，不自动删除孤儿对象。无新生产证据不重复性能基准，不增加新框架、消息中间件或部署组件。

## 证据和历史

### 已完成的打印算法与对照批次（历史证据，暂停后续扩展）

| 优先级 | 历史批次 | 结果 |
|---|---|---|
| P1 | 扫描文档增强第六批 | [专业原图与增强结果对照](docs/engineering/print-comparison-20261129.md)：分屏、滑动、同步观察、缩小样本直方图与变化指标；229单测、11打印浏览器通过。正式发布仍冻结。 |
| P1 | 扫描文档增强第五批 | [受限CLAHE、混合样本与单页建议](docs/engineering/print-advice-research-20261129.md)：小照片误改反例阻止CLAHE入业务，单页人工应用建议已验；226单测、10打印浏览器通过，正式发布仍冻结。 |
| P1 | 扫描文档增强第四批 | [背景归一化与CLAHE对照](docs/engineering/print-background-research-20261129.md)：四组合成样本及真实OpenCV独立对照；归一化已接入可选控件，CLAHE仅实验，默认原图不变。正式发布仍冻结。 |
| P1 | 扫描文档增强算法第三批 | 基于fdb491ae恢复本地研发，见[局部增强与Otsu专项](docs/engineering/print-enhancement-algorithms-20261129.md)。可重复合成对照暴露Otsu阴影误黑及默认Sauvola淡笔画损失；默认原图不变，后续优先背景归一化与多样本验证。正式发布仍冻结。 |

[交接索引](docs/engineering/ai-handoff.md) · [后端治理历史](docs/backend/ROADMAP-history-20261126.md) · [产品历史](docs/product/ROADMAP-history-20261126.md) · [正式发布门禁](docs/engineering/v1.2-release-preparation.md)。

每次只更新本任务池相关状态，必要时附一份实施/验证记录；不重复写入多个历史文件。

本轮完成记录：[架构简化与产品收口](docs/engineering/v1.2-simplification-closure.md)。

稳定期第一轮：[发布元数据及病案主档查询收口](docs/engineering/v1.2-stability-release-baseline.md)。

稳定期第二轮：[旧数据库前向升级验收](docs/engineering/v1.2-stability-upgrade.md)。

稳定期第三轮：[备份恢复及候选检查](docs/engineering/v1.2-stability-backup.md)。

稳定期第四轮：[OCR工作者事实复用边界](docs/engineering/v1.2-stability-ocr-review.md)。

稳定期第五轮：[导出文件交付边界](docs/engineering/v1.2-stability-export-review.md)。

稳定期第六轮：[凭据更新一致性](docs/engineering/v1.2-stability-credential-review.md)。

稳定期第七轮：[账号状态与会话失效](docs/engineering/v1.2-stability-account-state.md)。

稳定期第八轮：[影像导出诊断与患者对象日志](docs/engineering/v1.2-stability-privacy-review.md)。

稳定期第九轮：[患者列表请求归属](docs/engineering/v1.2-stability-patient-list.md)。

稳定期第十轮：[患者编辑与统计请求归属](docs/engineering/v1.2-stability-patient-edit.md)。

稳定期第十一轮：[装箱操作生命周期](docs/engineering/v1.2-stability-box-lifecycle.md)。

稳定期第十二轮：[影像查询及分类回调归属](docs/engineering/v1.2-stability-image-lifecycle.md)。

稳定期第十三轮：[统一设置确认与提交归属](docs/engineering/v1.2-stability-settings-review.md)。

稳定期第十四轮：[运维确认与状态归属](docs/engineering/v1.2-stability-operations-review.md)。

累计集成第一阶段：[候选范围与隐私契约](docs/engineering/v1.2-cumulative-integration-review.md)。

累计集成第二阶段：[本地交付验收与覆盖率](docs/engineering/v1.2-delivery-qualification.md)。

累计集成第三阶段：[候选浏览器及真实制品](docs/engineering/v1.2-delivery-browser-review.md)。

累计集成第四阶段：[注册分步提交一致性](docs/engineering/v1.2-registration-submit-review.md)。
