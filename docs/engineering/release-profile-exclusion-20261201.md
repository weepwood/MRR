# 发布构建排除机器专用配置

P1；关联 #879。负责人 Codex，分支 `codex/release-profile-exclusion`，工作区 `D:/Project/MRR/.claude/worktrees/codex-release-profile-exclusion`。本次只处理干净构建中的资源排除与已有本地 JAR 校验；不修改外部配置、不触碰现场数据或历史制品。

## 问题与范围

原有 `local.config.exclude=true` 排除 local 配置，但未覆盖机器专用 profile。发布和本地工具使用此开关时，机器专用 profile 仍会被复制到构建输出。添加三种常见扩展名的排除，并扩展既有 `verify_local_config_excluded`，使复用包含这些条目的 JAR 时失败。标准配置与本地模板保留；默认未启用排除开关时的行为不变。

## 开发镜像构建阻塞

PR #880 的开发镜像检查两次因 Ubuntu 软件源 HTTP 连接超时而未能安装 `unzip`，后端与 Windows 检查通过。作为完成该 PR 实际镜像验证的必要前置，在开发镜像构建阶段仅将 Ubuntu 官方软件源切换为 HTTPS；保留包校验、Maven Wrapper 校验和原有构建/启动检查。已对 Dockerfile 的实际改写片段使用合成传统 sources.list 与 deb822 配置验证：三种 Ubuntu 地址变为 HTTPS、其他地址不变，缺少传统文件时仍正常；本机 Docker 引擎未启动，真实镜像和软件源可用性以新 SHA 的远端检查结果为准。

## 验证与限制

- RED：原校验对三个合成机器 profile 未拒绝；干净隔离工作区的原 Maven 资源复制在开关开启时仍存在机器 profile。
- GREEN：针对 local、机器 profile 三种扩展名的合成 JAR 拒绝路径及标准配置/模板允许路径通过；Windows 用户权限下 `python -m unittest scripts.tests.test_dev -q` 13 项通过。沙箱内原有 NTFS ACL 测试曾因权限差异失败，真实用户权限重跑通过。
- 真实 `mvn -o -B -ntp -Dlocal.config.exclude=true -DskipTests -Djacoco.skip=true -Dmaven.gitcommitid.skip=true clean package` 成功；输出目录未包含机器 profile，保留标准配置及模板；实际 JAR 不含六个被禁 profile 且保留标准配置。仅检查条目名，不输出配置内容。
- 该验证使用 `clean`；不会从既有 `target`、已构建 JAR、Git 历史或远端制品中自动删除旧文件。实际发布门禁、旧制品处理和现场凭据状态需要另行核对；不将本次结果当作现场验收。
- AI 已对需求、完整 diff、测试及回滚作自审，并非独立人工审批。

## 回滚

独立 revert 本 PR；会重新允许机器 profile 进入构建产物，应在隔离环境中按实际产物验证，不恢复旧制品或现场配置。