# 首页账户菜单响应式回归就绪条件

累计候选 fe33254d 的既有全量 Chromium 679 项首次运行中，dashboard-nav-account.spec.ts mrr/light 在从375恢复1440宽度后按 Enter，个人设置菜单15秒内未出现。失败上下文及截图、视频已保存至本地候选制品目录。App.vue 通过 requestAnimationFrame 提交 viewport mode；settings store 异步恢复 pc 侧栏状态；原测试直接 focus/press，未验证 mode、按钮可见及真实焦点。该时序风险有代码依据，但没有捕获原失败时的焦点状态，不宣称根因已证明。

只修改测试：恢复桌面宽度后等待 body data-mode=pc、sidebar variant、可见、focus 后 toBeFocused，再执行原 Enter。保留所有原始业务断言、15秒超时和零重试，无固定 sleep，不修改产品代码。

隔离复验：初次临时9001端口漏同步原9000 Mock会话夹具，2项均在首页加载前失败，与目标问题无关；中止后改为同一既有合成夹具在临时测试 origin，原版3/3通过，说明不能稳定复现；新测试5用例×3轮15/15通过，四主题组合和旧配置均覆盖，单worker、retries=0、no-deps，未执行暖机项目。ESLint通过。临时配置、夹具、自动生成env声明已清理，不提交。全量原始结果独立记录，不能用这15项覆盖其中失败或宣称最终全量已绿。需在整合后的固定候选再次运行完整门禁。无生产数据或生产行为变更。
