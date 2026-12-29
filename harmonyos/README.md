# SugarDot · HarmonyOS 手机端（实验性移植）

SugarDot 4.1.6（161）使用 ArkTS 和本地 ArkWeb。版本跟随同仓库的安卓发行配置。华为 HarmonyOS 手机源码和 OpenHarmony 测试目标分别构建。移植版未包含 Android 的 Node/JNI 引擎、完整 DSH SDK、本地 Magpie 服务端或 APK 打包工具。

## 与安卓 4.1.6 同步的功能

- 在智能体对话中输入 /plan 和需求，只生成可修改的计划。执行计划运行一轮。启动目标逐步执行，每步核对结果后再继续。停止或重开不会自动重发。已有会话的步骤可继续编辑。
- 模型服务提供小黄鸭、DeepSeek 和 OpenAI 预设。鸿蒙使用 Chat Completions 兼容接口，账号需要有对应的接口和模型权限。关闭主模型图片输入后可填写同一服务的识图模型名。发送前会显示接收模型，代读可能额外计费。
- 支持点附件名称预览图片，点空白关闭。趋势卡片显示区间和末值。未移植安卓 SugarDive 和跨应用自动操控。原有学习能力及系统权限声明未增加。

## 连接电脑上的喜鹊

1. 让手机和电脑接入同一可信局域网。在电脑 Magpie 开启局域网共享，确认显示的 IPv4 地址和端口。
2. 点输入栏的模型名，已配置时再点管理按钮，选择「Magpie 局域网」。输入电脑私网 IPv4 和端口，默认端口为 3425。支持完整的 /v1 基址，未写协议时使用 HTTP。HTTP 不加密，公共网络请勿使用。普通兼容接口仍要求 HTTPS。
3. 输入喜鹊网关密钥，点「读取喜鹊模型」，搜索并选择具体路由，保存设置。选用本机安全保存时，密钥按服务地址校验并存入系统资产库，与普通接口分开保存。修改地址需要重新输入密钥。
4. 可以在新对话中发送简短测试消息。请求与模型清单由原生网络层访问，不跟随重定向。模型可使用的工具由当前工作模式决定。

「选择模型」按供应商分组，手动读取当前服务的模型列表。兼容接口使用同一 HTTPS 基址下的 /models，服务不支持时可以手动填写。打开面板不会请求推理。此处的模型服务与远程 DSH 分开。现有电脑联调只支持 HDC 回环转发，手机端缺少已验证的 SSH 通道，未接入远程共享会话、续聊和电脑文件。不用局域网明文连接替代 SSH。

## 版本与分发

工作台的「版本与更新」支持手动查询 GitHub 公开记录并打开发布页。正式版使用 [GitHub](https://github.com/yan450863-ui/SugarDot/releases) 与 [AtomGit](https://atomgit.com/yan450863-ui/sugardot-releases/releases)，测试版仅使用 GitHub。正式标签为 `v4.1.6`。通用 GitHub 资料可单独查看附件名和摘要。此客户端没有安装包下载器、后台下载任务或安装入口。附件扩展名和摘要无法证明目标平台、应用标识、架构和签名相符，APK 和未核验的 HAP 不会被列为可安装更新。

独立 ArkWeb 浏览器通过右上角按钮或回复来源打开。仅允许公开 HTTPS 地址，使用单独的无痕控制器，不提供本地 JS 桥、文件选择和网页权限。聊天页面继续阻断联网。标题胶囊内可查看工作模式和上下文，点标题进入工作台。右栏文件只读，编辑与导入保留在输入栏的「＋」。回复用量缺失显示 ?，部分统计或含请求延迟的估算速度加 ≈。本地 96,000 字符历史预算与模型 token 窗口分别计算。

## 联网与工作台

- 智能体和只读模式下，支持工具调用的普通模型可按需调用 `web_search`。直接在对话中提问即可。无需搜索模型或专用搜索密钥，聊天模型的推理仍按原服务计费。纯对话和安全模式不提供该工具。
- 搜索只发送公开关键词。优先保留用户问题里的主题词，省略模型添加的背景信息。同一轮中换序的相同主题可复用已有结果。无法保留有效主题或涉及额外过滤条件时需确认补充词。涉及已识别的凭据、私网地址或明确要求离线时，会停止查询。公开站点可能限流。返回的是标题、链接和摘要，可在回答下方展开来源并复制链接。
- `mobile/search.js` 复用同仓库 `js/packages/plugin-search` 的查询与排序代码。新增公开来源时应同步核对本地路由、`NovaHost.ets` 固定地址和原生请求测试。
- 工作台可管理当前会话的计划与目标、查看文本差异、按路径保存本地版本、从旧版新建分支并导出 Git fast-import 文件。笔记和任务正文不会自动附在模型请求里。恢复中断任务时会先展示草稿和已完成操作。
- 临时 Debian 可运行选定的 Python 或 Shell 入口和依赖文件，输出返回模型。运行产生的文件不会自动写回工作区。用量日历按本机日期统计，历史占比按本地保留字符计算。

## 从源码构建

在本目录执行以下命令。建议使用 Python 3.12、Node.js 24 和带 HarmonyOS API 26 SDK 的 DevEco 工具链。Windows 上请用不含中文的短路径构建 Hvigor 工程。

```sh
python linux/make.py
python ocr/make.py
node build.mjs
node --test "test/*.test.mjs"
```

首次准备需要联网。`linux/make.py` 从 Debian、v86 和固件源下载固定版本，在内存中打包临时虚拟机，不运行软件包的安装脚本。可将已有的依赖缓存目录作为第一个参数传入。`ocr/make.py` 获取固定版本的 Tesseract 核心和简体中文数据。若已有中文数据，可运行 `python ocr/make.py --traineddata /path/to/chi_sim.traineddata`。两者都校验 SHA-256；若下载源不可用，请按 `linux/debs.json`、`linux/sources.tsv` 和 `ocr/THIRD_PARTY.txt` 准备相同版本，不要跳过校验。仓库不分发虚拟机、OCR 二进制或生成的 HTML。

`node build.mjs` 先读取 `../tools/release.properties` 的 versionName 和 versionCode，自动更新 AppScope/app.json5 和两份 oh-package.json5，再生成 mobile/agent.js 和 entry/src/main/resources/rawfile/index.html。独立源码缺少该文件时，将环境变量 `SUGARDOT_RELEASE_PROPERTIES` 设为同版配置文件的绝对路径。存在两个来源且不一致时中止。releaseChannel 缺省为 formal，测试发布须显式设为 preview，不能从版本号判断预发布状态。生成独立工程前还会核对页面版本、编号和渠道。请勿跳过资源构建直接复用上次的 Hvigor 输出。

随后用 DevEco Studio 打开 **本目录**，或在已配置工具链的终端构建。

```sh
ohpm install --all
hvigorw assembleHap --mode module -p module=entry@default -p product=default -p buildMode=release --no-daemon
```

默认工程不带签名。真机安装需自行配置合法签名和设备授权；不要提交本地签名配置、证书、设备标识、模型密钥或安装包。`desktop/phone-inputs.json` 固定了可选联调工程的输入哈希，修改源文件后请先审查差异，再单独更新相应条目。

## OpenHarmony 本地测试

资源准备完成后，执行以下命令生成新的无签名工程。

    node prepare-openharmony.mjs C:/SugarDotTest/oh23 sdk23

输出目录中以 release 模式编译。4.1.6 的公共 SDK 23 包没有原生 .so，已知验收目标为 OpenHarmony 7.0 x86_64。SDK 的 Application Release 测试证书仅供本地覆盖安装。Release 编译模式不代表华为商用签名。向华为手机分发须使用原 HarmonyOS 手机工程、匹配的华为 SDK、注册应用标识、合法的发布证书和发行 Profile，核对已有安装的签名连续性、所需权限和上架资格，并在目标 ARM64 真机验收后按对应渠道提交。请勿上传本地验收 HAP。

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
