# 异步导出断流后的医疗审计与访问日志

2026-12-26 · P1 · Codex AI 自审 · integration/local-development · [#171](https://github.com/weepwood/MRR/issues/171) · [#350](https://github.com/weepwood/MRR/issues/350)

## 触发与证据

工单全量回归中，BackendMixedHttpPostgresqlIT 的 128 MiB 合成下载在真实 Tomcat 断开连接时释放了额度，随后对账只查到 ADMITTED，缺少 HTTP_EXCEPTION。没有该次回调轨迹，不能断定唯一根因。检查发现导出任务的两类记录依赖 MVC 最终回调，旧异步监听只处理另一种审计路径。模拟传输 8 字节、已写 3 字节、Servlet 完成且没有最终 MVC 回调，旧访问日志提交次数为零。

## 修改与测试

- 仅已有 ExportTransferAudit 的后台文件传输注册完成监听。正常 MVC 回调和 Servlet 完成通知共用原写入逻辑，访问日志与医疗审计分别原子认领一次。错误与超时进入失败判定。仍使用原请求号、脱敏目标、字节下界及计次状态，不重复计次或重发文件。
- 定向测试还复现了完成线程的其他日志上下文被清空，现隔离并恢复。检查无最终分派、重复回调、超时、容器错误、正常完成及原请求号。数据库验证正常分派与缺少最终分派时各一对准入和结果，保留真实中断、Range、HEAD、416 及并发额度回归。
- 原子认领不保证存储故障时一定持久化。原有失败记录与准入缺口保留，不伪造结果。服务端写出不能证明客户端完整接收。未改变准入、权限、表结构、配额、文件格式或留存策略。

## 本地验证

Codex AI 自审，integration/local-development，承接 817ad3ab。旧版真实 HTTP 断流失败一次，未改生产代码的中间复跑也有成功，故不以单次成功排除竞争。用 Java 21 单独运行模拟无分派测试，修改前访问日志零次，修复后一次，异常与超时保留中断标志。另验证容器线程的日志上下文不会丢失。

- `python3 scripts/local_backend_verify.py --scope all` 最终 clean verify 通过，1832 单测、603 集成，零跳过。含日志拦截器 30 项、内部医疗审计 15 项、混合 HTTP 5 项。隔离 PostgreSQL 16 和真实 Tomcat 覆盖 128 MiB 文件、Range 并发、断流、HEAD、416 及 9 次下载计次。该次断开至额度释放 25 毫秒，仅为本次本机观测。
- `python3 -m scripts.run_live_e2e --jar backend-repo/target/imgapi-1.2.13.jar --native-pg-bin /opt/homebrew/opt/postgresql@16/bin` 最终 3 项联调通过，数据库确认 1 行合成记录。前端与治理结果见[同轮工作台验证](repair-session-boundary-20261226.md)。
- git apply --reverse --check 验证反向补丁可应用。未执行医院环境恢复。

## 现场与回退

现场仍须在医院反向代理、真实存储、Windows 和受限客户端下核对断流、请求号、已写字节、下载额度、连接回收及审计延迟。历史缺口处理和证据留存由审计负责人决定。独立撤销本主题提交并重建后端即可回退，不重放下载或补造事件。
