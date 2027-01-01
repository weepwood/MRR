# 日志管理

> **归档说明**：本目录已从 VitePress 构建中排除，以下内容可能已过时，不再作为事实来源。当前维护入口：[内部文档首页](../internal/index.md)、[用户手册](../user-guide/index.md)、[配置参考](../internal/configuration-reference.md)。

## 日志文件位置

```text
backend-repo/logs/
├── mrr-backend.log          # 当前日志
├── mrr-backend.log.2026-04-13.0.gz  # 历史归档
└── ...
```

Windows 部署的 Nginx 入口日志位于 `C:\MRR\logs\nginx\`：

```text
C:\MRR\logs\nginx\
├── access.log               # 入口访问日志（固定路由类别）
├── access-audit.jsonl       # 入口结构化审计日志
├── error.log                # Nginx 错误日志
└── archive\                 # 每日轮转后的 .gz 归档（默认保留 30 天、总量上限 2 GB）
```

安装脚本会注册计划任务 `MRR-Nginx-Log-Rotation`，每日 03:20 执行 `ops\rotate-nginx-logs.ps1` 完成归档；轮转时会短暂停止 `MRR-Gateway`（通常 1-3 秒）。应用层的 `LogRetentionCleaner` 只清理数据库 `app.access_log`，不处理这些文件。

## 日志级别配置

`application-{profile}.properties` 中配置：

```properties
# 全局级别
logging.level.root=INFO

# 应用级别（开发环境建议 DEBUG）
logging.level.com.weepwood.imgapi=INFO
logging.level.com.weepwood.imgapi.mapper=DEBUG

# 第三方库级别
logging.level.org.springframework.web=INFO
```

## 日志轮转策略

后端日志由 `backend-repo/src/main/resources/logback-spring.xml` 的 `SizeAndTimeBasedRollingPolicy` 控制：

```properties
# 单个归档文件上限（logback-spring.xml 固定值）
# maxFileSize = 10MB

# 保留历史天数与归档总量上限（application.properties 可覆盖）
app.file-log.buffer-days=30
app.file-log.buffer-cap=3GB
```

## 结构化日志（生产环境）

生产环境使用 JSON 格式输出，便于 ELK 等日志平台采集：

```json
{
  "@timestamp": "2026-04-13T10:30:45.123+08:00",
  "level": "INFO",
  "logger": "com.weepwood.imgapi.controller.ScanController",
  "message": "查询扫描记录成功",
  "requestId": "a1b2c3d4",
  "userId": "u001",
  "clientIp": "192.0.2.100",
  "durationMs": 45
}
```

## 常用操作

### 查看实时日志

```bash
# 实时跟踪
tail -f logs/mrr-backend.log

# 按关键字过滤
tail -f logs/mrr-backend.log | grep "ERROR"

# 查看最后 100 行
tail -100 logs/mrr-backend.log
```

### 清理历史日志

后端日志归档由 Logback 按 `app.file-log.buffer-days` / `app.file-log.buffer-cap` 自动清理；数据库访问日志由 `LogRetentionCleaner` 按保留天数分批删除。

```bash
# 仅在需要提前清理时手动处理归档文件
find logs/ -name "*.gz" -mtime +30 -delete
```

Nginx 入口日志不由上述机制处理，由计划任务 `MRR-Nginx-Log-Rotation` 每日轮转；见上文「日志文件位置」。