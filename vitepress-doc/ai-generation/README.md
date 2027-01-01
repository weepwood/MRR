# MRR Backend

> **本目录已归档。** 内容为早期 AI 生成的代码快照说明，不再维护；文中引用的脚本与表结构可能已删除或不一致。事实来源见 [ARCHIVED.md](./ARCHIVED.md)。

后端服务基于 Spring Boot 4 + MyBatis + PostgreSQL，提供登录认证、权限管理、病案/影像查询、统计、日志和系统监控接口。

## 环境要求

- JDK 21 或更高版本
- Maven 3.9+
- PostgreSQL 15+

## 本地启动

1. 创建数据库并确保可访问。
2. 配置环境变量，或在本地补充 `src/main/resources/application-local.properties`。
3. 执行构建并启动：

```bash
mvn -DskipTests package
```

也可以直接运行 Spring Boot 主类 `com.weepwood.imgapi.ImageApiApplication`。

## 关键配置

默认配置位于 [`src/main/resources/application.properties`](src/main/resources/application.properties)：

- `SERVER_PORT` 默认 `18045`
- `SPRING_DATASOURCE_URL` 默认 `jdbc:postgresql://localhost:5432/imgapi?currentSchema=app`
- `SPRING_DATASOURCE_USERNAME` 默认 `postgres`
- `SPRING_DATASOURCE_PASSWORD` 由运行环境提供
- `IMAGE_URL` 由运行环境提供
- `IMAGE_BASE_PATH` 由运行环境提供
- `IMAGE_USERNAME` 由运行环境提供
- `IMAGE_PASSWORD` 由运行环境提供
- `AES_SECRET_KEY` 由运行环境提供

## 数据初始化

当前版本通过 Flyway 管理表结构。请使用安装时发放的临时凭据，首次登录后修改密码。

## 主要入口

- Swagger UI: `http://localhost:18045/v1/swagger-ui/index.html`
- Health Check: `http://localhost:18045/actuator/health`

## 相关文档

- [项目说明文档](../frontend-repo/docs/guide/项目说明文档.md)
- [系统架构说明](../SYSTEM_ARCHITECTURE.md)
- [质量门禁](../QUALITY_GATE.md)
