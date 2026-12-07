# 诊断 HTTP 客户端关闭治理

基线 v1.2.2 e5db3fcd。本轮覆盖 DeploymentReadinessService、ImageSourceDiagnosticsService、NginxBrowserService、SystemAvailabilityService 四个独立持有的 JDK21 HttpClient。增加 Spring PreDestroy 或扩充已有销毁回调，使用 shutdownNow；就绪检查的 OSS executor 关闭保留，finally 关闭 HTTP。保持配置、认证、探测、重定向及响应语义，不新增连接池。关闭可能取消在途请求，不承诺优雅排空。

RED：真实 loopback HTTP 请求后关闭 Spring 上下文，四个客户端均未在各自500ms等待内终止。GREEN：四个全部终止，原 OSS executor 已关闭；诊断、目录浏览、可用性、就绪检查相关8类29/29，无失败或跳过。JDK21 Maven offline、local.config.exclude=true、jacoco.skip=true；未连接医院。测试直接使用所有者的客户端发出合成请求，不代表每项诊断业务路径都经真实HTTP验收。

边界：健康探测 ofString 响应体资源预算、OSS 健康探测单线程队列积压是独立后续审查事项，未在此次关闭专项变更；不宣称全局资源上限。无数据库迁移、依赖变更或生产部署。
