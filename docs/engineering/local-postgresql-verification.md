# 原生 PostgreSQL 16 本地隔离验收入口

适用于 macOS/Linux 开发机；复用既有 Maven Wrapper、Flyway、PostgresqlIntegrationTestSupport 和测试报告门禁。不修改生产、开发环境的 PostgreSQL 服务、端口、账户、应用配置、CI 或 Testcontainers。Windows 仍使用现有方案。

## 使用

在仓库根目录执行：

```sh
python3 scripts/local_backend_verify.py --check --scope patient-link
python3 scripts/local_backend_verify.py --scope patient-link
```

第一条仅检查工具版本和 Maven Wrapper，不启动或连接数据库；第二条由开发者在获准的本地终端运行，实际执行患者关联专项。完整后端验收使用 `--scope all`。默认识别常用 Homebrew/Linux PG16 和 Java21 路径，其他安装位置可通过 `--pg-bin` 和 `--java-home` 指定。未安装 Docker 不妨碍原生方式；保留原 Testcontainers 路径。

## 隔离与结果

- 固定测试入口和版本，每次新建独立的 /tmp/mrr-it-* 私有合成实验目录；随机回环端口、私有 Unix socket、随机测试密码、SCRAM。不存在接受既有数据库目录或 DSN 的选项。
- 不继承业务数据库、应用密钥和 PostgreSQL 环境配置；验证实际 data_directory 与本次实验一致，再创建测试库并注入 MRR_TEST_POSTGRES_*。仍需信任本地 Maven/Java/仓库配置和依赖，不能将测试工具视作生产安全隔离沙箱。
- Maven clean verify 防止旧报告冒充本次结果；使用既有 check_test_execution 校验指定 PostgreSQL 测试报告，拒绝缺失、跳过、失败和错误。专项结果不是完整发布验收。
- 正常退出和异常均尝试关闭本次实例；成功后仅删除本次生成的数据目录，保留私有日志。失败时保留停止的合成实验目录便于诊断，后续由开发者确认后清理；若关闭失败必须检查提示，不自动删除数据。日志和测试报告可能包含合成凭据，仅限本地，不提交或公开。
- 运行期间应避免同时在同一工作区执行其他 Maven 构建，因为共享 target 目录。

## 本地验证记录（2026-12-10）

当前 Mac mini：PostgreSQL 16.16、Java 21.0.13.1、Python 3.13.0；未发现 Docker/Podman 命令。新增六项脚本单测及七项已有前置检查共 13/13，通过模拟子进程验证环境隔离、测试范围、成功/失败清理、报告缺失及错误集群识别。实际 `--check --scope patient-link` 通过；本次未执行原生集群启动、Maven数据库集成测试及关闭的真实端到端流程。上一轮远程安全检查拒绝数据库启动，不能保证新入口能解决远程权限限制，不通过脚本间接执行被拒绝操作。由授权开发者正常运行后再核实实际日志和数据库验收结果。P1.4-B2-B 的未提交变更保持独立，不标记为完成。
