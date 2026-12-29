# MRR 跨平台演练版 0.2.0

这是 [Wails](https://v2.wails.io/docs/introduction/) 和 Vue 3 开发的桌面应用。Mac 与 Windows 预览使用相同界面。保留浅色左侧导航，主页显示服务状态、版本、启停和最近操作。

## 直接使用

- Mac 版解压 `MRR-Preview-macOS.zip`，双击 `MRR-Preview.app`。适用 macOS 13 及以上，含 Apple 芯片和 Intel 两种架构。当前使用本地临时签名，未做 Apple Developer ID 签名或公证。请遵循设备软件准入要求。
- Windows 预览版解压 `MRR-Preview-Windows-x64.zip`，启动 `MRR-Preview.exe`，需要 WebView2 运行时。此程序只供演练。真正操作 Windows 服务的是另行交付的 `MRR-Manager.exe`，使用原生 Win32 界面。
- 只有「选择 ZIP 并校验」实际读取你选择的本机离线包。程序在临时目录核对 SHA-256、文件清单、完整包结构、版本、运行时与 JAR 内嵌前端。包内有管理器时另查 x64 GUI 格式。检查结束清理临时目录，不执行包内文件。请自行向可信渠道核对外部摘要。
- 服务、数据库、账号、操作记录和磁盘容量均为演练数据。「使用演练包」直接载入示例。安装、部署、配置、启停全程不接触真实服务、系统配置或数据库。切换场景、重置或退出会丢弃模拟改动。仅使用虚构数据，勿输入真实口令。

## 建议试用顺序

1. 在「运维概览」依次演练暂停访问、恢复、停止和启动，核对网关、后端、数据库与操作记录。切换到「任务未排空」和「只读模式」验证受限按钮。
2. 从「配置管理」搜索键名或分组，进入「编辑配置」。19 项可编辑，复用 Go 校验规则。留空保留原值，模拟保存后可演练重启。
3. 在右上角选「全新服务器」，点击「使用演练包」「填写首装配置」「填入演练凭据」，核对三组字段并点击「一键安装演练」。确认后返回概览。
4. 切回「正常运行」，在「安装与部署」选择自己持有的 MRR Windows 完整 ZIP，查看实际版本和摘要。若继续模拟部署，服务仍为演练状态。

## 开发与验证

本模块独立管理 Wails 依赖，保留原 Win32 工具的构建链。使用 Python 3.10+、Go 1.26+、Node 22.12+ 和本目录的前端依赖。Mac 打包需要 Xcode 命令行工具。在本目录执行下列命令。

```sh
npm install
export MRR_TEST_SCHEMA="$PWD/schema.json"
python3 build.py --target both --output build/preview-01
node ui-check.cjs
```

`build.py` 在临时目录中组合上级的 `config.go`、`fields.go`、`package.go` 和本目录的预览入口，仅绑定配置结构、参数检查和本地文件选择三个接口。没有绑定执行命令、任意路径读写、服务控制或网络接口。`--target windows` 可以单独生成 Windows 演练包。输出请选择新目录。源码归档附已构建的 web 资源，传入 `--prebuilt` 可跳过 Vue 编译。首次构建需有对应 Go 模块。运行 UI 测试前请准备 Playwright 的 WebKit 和 Chromium 浏览器。

`MRR_TEST_PREVIEW_ZIP` 可指向不含敏感数据的测试 ZIP，额外运行正向包校验。`ui-check.cjs` 只在隔离的测试页面注入模拟桥接，验证 4 个尺寸的布局与交互。带 `previewcapture` 标签的 macOS 开发构建可设置 `MRR_TEST_CAPTURE` 为已建目录，仅截取自己的 WebView 三个场景，正常发行构建不包含该入口。

本地已在 Apple 芯片 Mac 打开程序，验证签名结构和解压后的可执行文件，执行 WebKit、Chromium 交互测试及真实 Go 包校验。Intel 与 Windows 仅构建并检查文件格式，需各自真机复验。此预览不替代 Windows 首装验收或医院现场批准。
