# SugarDot · HarmonyOS 手机端（实验性移植）

本工程在 SugarDot 4.1.0 上接入社区适配层，使用 ArkTS 和本地 ArkWeb。构建时对照仓库的 tools/release.properties 检查版本声明。华为 HarmonyOS 工程和 OpenHarmony 测试目标分别构建。移植版未包含 Android 的 Node/JNI 引擎、完整 DSH SDK、本地 Magpie 服务端或 APK 打包工具。

## 连接电脑上的喜鹊

1. 让手机和电脑接入同一可信局域网。在电脑 Magpie 开启局域网共享，确认显示的 IPv4 地址和端口。
2. 点对话顶部模型名，选择「Magpie 局域网」。输入电脑私网 IPv4 和端口，默认端口为 3425。支持完整的 /v1 基址，未写协议时使用 HTTP。HTTP 不加密，公共网络请勿使用。普通兼容接口仍要求 HTTPS。
3. 输入喜鹊网关密钥，点「读取喜鹊模型」，搜索并选择具体路由，保存设置。选用本机安全保存时，密钥按服务地址校验并存入系统资产库，与普通接口分开保存。修改地址需要重新输入密钥。
4. 可以在新对话中发送简短测试消息。请求与模型清单由原生网络层访问，不跟随重定向。模型可使用的工具由当前工作模式决定。

工作台的「GitHub 版本」支持正式版、最近版本、附件链接及摘要。模型调用公开版本查询前会请用户确认。此入口不读取模型密钥，也不提供后台自动发布。

## 从源码构建

在本目录执行以下命令。建议使用 Python 3.12、Node.js 24 和带 HarmonyOS API 26 SDK 的 DevEco 工具链。Windows 上请用不含中文的短路径构建 Hvigor 工程。

```sh
python linux/make.py
python ocr/make.py
node build.mjs
node --test "test/*.test.mjs"
```

首次准备需要联网。`linux/make.py` 从 Debian、v86 和固件源下载固定版本，在内存中打包临时虚拟机，不运行软件包的安装脚本。可将已有的依赖缓存目录作为第一个参数传入。`ocr/make.py` 获取固定版本的 Tesseract 核心和简体中文数据。若已有中文数据，可运行 `python ocr/make.py --traineddata /path/to/chi_sim.traineddata`。两者都校验 SHA-256；若下载源不可用，请按 `linux/debs.json`、`linux/sources.tsv` 和 `ocr/THIRD_PARTY.txt` 准备相同版本，不要跳过校验。仓库不分发虚拟机、OCR 二进制或生成的 HTML。

`node build.mjs` 生成 `mobile/agent.js` 和 `entry/src/main/resources/rawfile/index.html`。随后用 DevEco Studio 打开 **本目录**，或在已配置工具链的终端构建：

```sh
ohpm install --all
hvigorw assembleHap --mode module -p module=entry@default -p product=default -p buildMode=debug --no-daemon
```

默认工程不带签名。真机安装需自行配置合法签名和设备授权；不要提交本地签名配置、证书、设备标识、模型密钥或安装包。`desktop/phone-inputs.json` 固定了可选联调工程的输入哈希，修改源文件后请先审查差异，再单独更新相应条目。

## OpenHarmony 本地测试

资源准备完成后，执行以下命令生成新的无签名工程。

    node prepare-openharmony.mjs C:/SugarDotTest/oh23 sdk23

使用公共 SDK 23 和兼容的 Hvigor 编译该目录。这个目标适配 OpenHarmony 7.0 的横屏模拟器，使用全屏窗口、同步 ArkWeb 渲染和离线 OCR，关闭浮球和华为分享。键盘弹出时由 ArkUI 重新布局，网页绘制区域按 16 物理像素向下对齐，避开 x86 软件绘制时的崩溃。SDK 测试签名只用于本地验收。保留原手机工程的窗口模式与视觉效果。

## 实现与边界

- `entry/src/main/ets/pages/Index.ets` 加载本地 ArkWeb 页面，限制页面联网和导航。`NovaHost.ets` 只暴露列出的原生方法，处理模型请求、密钥、文件、分享与系统面板。
- `mobile/core.js` 实现流式响应、工具调用和取消。`mobile/extensions.js` 提供受限扩展与 MCP。`vendor/` 保留 v3.1.7 的输入快照，构建时从当前仓库的 js/packages 读取行为指南、隐私处理、画布与图表实现。会话笔记单独保留在本地，模型请求只传递消息正文和用户启用的记忆。修改这些依赖前请检查 `test/package.test.mjs` 和 `build.mjs`。
- 离线 Linux 工具使用一次性虚拟机，并非手机系统 Shell。`desktop/` 是可选的电脑端联调工具，不会被打进 HAP。桌面 SDK 测试可通过 `SUGARDOT_DSH_DIR` 指定已有安装，未找到时跳过。
- 标准配置声明网络与使用期间的截屏权限。闪控球需要额外的平台资格和系统许可，声明权限不等于获得授权。无障碍扩展不保证能读取第三方应用，也不提供 Android 系统服务兼容层。
- 识题默认使用文字。开启看图并确认接收方后，点击取题会将裁剪后的截图传给配置的模型服务。极速模式不经本机 OCR 或隐私预检，也不会自动打码。请只在允许辅助的场景使用，避开私人消息和其他敏感画面。云端模型可能计费。
- `prepare-openharmony.mjs`、`prepare-direct.mjs`、`prepare-partner.mjs` 用于生成独立的测试工程，非标准手机包。自动化测试使用模拟接口或本地回环服务，不代表真实设备授权、线上模型效果或第三方应用兼容性。

## 许可

参见 `LICENSE`、`NOTICE`、`linux/THIRD_PARTY.txt`、`linux/sources.tsv` 和 `ocr/THIRD_PARTY.txt`。发布包含第三方组件的二进制前，需独立核对其许可、声明和对应源代码提供要求。
