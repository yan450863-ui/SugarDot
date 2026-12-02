<div align="center">

<h1>糖点Dot · SugarDot</h1>

<br />

不要 root，不用电脑，直接跑在你的安卓手机上。真正的手机 Agent，替你把手机上的事干完。

糖点Dot 基于 [DSH-Android](https://github.com/jackwener/DSH-Android) 独立维护。在 Android 的 Debian + PRoot 环境中运行 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)（dsh），使用内置 [Magpie](https://github.com/yetone/magpie) 连接模型服务。

![Version](https://img.shields.io/badge/version-2.0.2-4D6BFE?style=flat-square)
![Android](https://img.shields.io/badge/Android-10%2B-34A853?style=flat-square&logo=android&logoColor=white)
![ABI](https://img.shields.io/badge/ABI-arm64--v8a-555?style=flat-square)
![Engine](https://img.shields.io/badge/engine-dsh%200.2.2%20%C2%B7%20Node%2024-4D6BFE?style=flat-square)
![Root](https://img.shields.io/badge/root-不需要-34A853?style=flat-square)
![License](https://img.shields.io/badge/license-Apache--2.0-blue?style=flat-square)

**[快速开始](#快速开始)** • **[Linux 构建](docs/BUILD-LINUX.md)** • **[发布流程](docs/RELEASE.md)**

</div>

---

## 亮点

- **手机上的 App 都能操作**：用微信发消息、总结群聊，抓取小红书上的内容，在 BOSS 直聘上直接投递、打招呼，去淘宝帮你下单，等等。
- **它操作，你照常用手机**：授权后 Agent 能读屏、点按、输入，过程中你可以随时暂停、停止或插话。Android 14 及以上支持“不打扰模式”：配好 Shizuku 或自连 ADB 后，Agent 在虚拟屏幕上操作，不占用你的屏幕。
- **在任何 App 里随时呼起**：用悬浮球直接对话、派活，也可以把当前这一屏发给它，问“这条怎么回”“帮我记下来”。长按图标的快捷方式（新会话、发送当前屏幕）也能绑定到手机的侧边快捷键。
- **手机里自带 Linux 环境**：Agent 可以跑 Python、处理你发来的文件、运行它自己写的脚本。
- **出门也能用电脑上的 Agent**：在 设置 → 远程主机 填上 IP / 域名、端口和账号密码（或私钥），App 通过 SSH 驱动电脑或服务器上安装的 dsh，对话、轨迹、审批照常在手机上操作，活在电脑上干。

## 界面一览

<img src="docs/screenshots/showcase-dark.webp" width="100%" alt="界面一览：首页、操作手机、轨迹、随处唤起、手机权限、会话列表">

## 快速开始

1. 按 [Linux 构建说明](docs/BUILD-LINUX.md) 生成 ARM64 APK 和 v1 Linux 依赖包。首次安装需要导入依赖，之后使用同一签名覆盖更新通常只需要 APK。
2. 登录 DeepSeek 账号，或者填入 [API key](https://platform.deepseek.com/api_keys)；也可以在 设置 → 模型服务 里添加其他服务商。
3. 直接说要做什么，比如“列出下载目录里最大的 5 个文件”。用到某项权限时，App 会再引导你开启。
4. 可选：在「设置 → 应用授权」查看 Shizuku 或无线调试的授权方式。Shizuku 需另行安装。

## 连接电脑（远程模式）

1. 电脑（Linux / macOS）开着 sshd，并装好 dsh 0.2.2 及以上：`npm i -g @deepseek-ai/dsh`。
2. 手机上打开 设置 → 远程主机 → 添加远程主机：填主机地址（IPv4 / IPv6 / 域名）、端口（默认 22）、用户名，选密码或私钥（可带私钥密码）；可选填工作目录、dsh 命令路径、模型和环境变量。
3. 点「测试连接」，核对弹出的主机指纹（电脑上 `ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub`）后信任，保存。测试会启动并初始化 dsh，测试结束即关闭连接。
4. 在侧栏左下角「…」或设置的远程主机页选择这台主机，再发送一条消息建立实际会话。跨网络时可使用 Tailscale 等私有组网。

远程会话用的是电脑上 dsh 自己的工具和配置。手机能力（读屏、通知、短信等）由本机会话使用。密码和私钥用 Android Keystore 加密保存，主机指纹变化时会拒绝连接并提醒。

## 能做什么

- **文件**：查找、整理、移动、重命名、压缩解压；能读 PDF / Word / Excel / PPT 里的文字。
- **屏幕和 App**：读屏、点击、滑动、输入（基于无障碍服务）；打开 App 或直接跳到指定页面。
- **系统设置**：亮度、音量、勿扰、闹钟、Wi‑Fi、蓝牙、定位；读取和回复通知，控制媒体播放。
- **自动化**：定时执行，或在连上 Wi‑Fi/蓝牙、开始充电、到达某地、收到通知等条件下触发。
- **其他模型服务**：除 DeepSeek 外，可添加 OpenAI、Claude、Gemini、Grok、OpenRouter、Kimi、智谱 GLM、通义千问、火山方舟、MiniMax、硅基流动、阶跃星辰，或任意 OpenAI 兼容接口；填 key、拉取模型列表即可在模型选择器里切换，推理强度按模型记住，只列出该模型支持的档位。
- **本机引擎**：在 Debian 环境运行固定版本的 dsh，通过插件和补丁接入 Android。
- **不需要 root 或 Termux**：首次安装需要 APK 和 Linux 依赖包。Shizuku、无线调试及已有的 Termux 是可选能力。

## 架构

```mermaid
flowchart LR
  subgraph main[":main 进程（Kotlin · Compose）"]
    UI["对话 · 轨迹 · 审批<br/>唤起层 · 设置"]
    CAP["CapabilityHub<br/>设备工具"]
    TRG["TriggerHub<br/>自动化"]
    SVC["无障碍 · 通知监听<br/>系统助手 · 输入法"]
  end
  subgraph engine[":engine 进程（前台服务）"]
    NODE["PRoot · Debian<br/>Linux Node 24"]
    DSH["dsh --profile android<br/>+ device / guard / account 插件"]
  end
  SHZ["Shizuku（可选）"]
  API["DeepSeek API"]

  UI <-- "dsh SDK JSON-RPC（stdio）" --> DSH
  DSH <-- "能力桥 JSON-RPC（socketpair）" --> CAP
  TRG --> DSH
  CAP --- SVC
  CAP -. shell 权限 .-> SHZ
  NODE --- DSH
  DSH -- HTTPS --> API
```

- **本机引擎由应用的 `:engine` 服务管理**：启动器运行 PRoot 和 Debian 中的 Node，聊天、插件和技能共用这套运行环境。
- **dsh 不做 fork**：App 只通过 dsh 的 SDK 协议和它对话；安卓相关的适配都放在插件和少量补丁里。
- **手机能力在 App 侧**：所有设备工具都由 Kotlin 实现，通过一条私有的 socket 通道暴露给 dsh（见 [引擎契约](docs/ENGINE-CONTRACT.md)）。

## 系统要求

Android 10 及以上，ARM64 手机；首次安装建议预留 1.5 GB 可用空间。x86_64 安装包用于模拟器测试。模型请求需要能访问用户所配置的供应商。

## 安装失败怎么办

- **提示“安装包没有签名文件”或“未签名”**：v0.3.5 起安装包同时带 v1、v2、v3 三种签名，请换用 v0.3.5 及以后的版本。之前的版本只有 v2 签名，部分国内手机的安装器、文件管理器和应用商店不认。
- **“解析失败”“解析包出现问题”**：检查文件是否完整及后缀是否为 `.apk`，并核对 `发布/SHA256SUMS.txt`。
- **“与已安装应用签名不一致”**：手机上装的是自己编译的或别处来的版本，签名和正式版不同。先卸载再装（会清除 App 数据）。
- **“不兼容”“与设备不兼容”**：本 App 只支持 Android 10 及以上的 arm64-v8a 手机。
- **提示“已屏蔽有害应用”**：见下一节。

## 安装时提示“已屏蔽有害应用”

DSH-Android 不在 Google Play 上分发，又用到了无障碍、通知读取、短信等能力，Google Play 保护机制可能把它误判为有害应用。核对过下载的 APK 和发布说明里的 SHA-256 一致后，可以这样安装：

- **在手机上安装**：弹窗里点“更多详情”，再点“仍要安装”。不要点“知道了”，那会取消安装。
- **用 `adb install`**：命令会一直没有输出，因为手机上在等你处理上面这个弹窗，看一眼手机屏幕就行。也可以先执行 `adb shell settings put global verifier_verify_adb_installs 0` 跳过对 adb 安装的检查，装完再改回 `1`。

## 当前限制

- **锁屏后不能操作其他 App**：在有安全锁屏的情况下，系统不允许操作其他 App 的界面。这类任务会暂停，提示你解锁后继续。系统 API 类的任务（文件、设置、通知等）锁屏时照常执行。
- **Shizuku 重启后要重新启动**：建议打开 Shizuku 的“开机启动（无线调试）”（需要 Shizuku 13.6 及以上、Android 11 及以上）。
- **国产 ROM**：部分机型需要手动允许“后台弹出界面”和“自启动”，悬浮球和后台自动化才能稳定工作。App 的体检页会提示你。
- **第三方模型**：只支持 OpenAI 兼容的 Chat Completions 接口（HTTPS）；上下文统一按 128K 计；推理强度只对引擎认得的模型家族（Kimi、GLM、Qwen、GPT、Claude、豆包等）列出它们支持的档位，自定义或改名的模型要在 设置 → 模型服务 → 模型设置 里手动声明「推理控制」，否则不显示推理强度、按接口自己的默认来；联网搜索由 DeepSeek 提供，使用第三方模型时需要另外配置 DeepSeek API key。工具调用的效果取决于所选模型。
- **冷启动**：引擎冷启动目前大约 5 秒，还在优化。
- **远程模式**：需要电脑上的 dsh 0.2.2 及以上（Linux / macOS，Windows 的 OpenSSH 暂不支持）。网络断开或切换时，电脑上正在跑的那一轮会被打断，重连后自动续上；远程会话不能附加手机上的文件（图片可以）。
- **后台休眠**：前台预热本机引擎；退到后台且空闲后可以停止。后台持续运行由「引擎常驻」设置控制，仍受手机系统限制。

## 开发者

<details>
<summary><b>从源码构建</b></summary>

统一构建入口是 `tools/build-linux.ps1`。JDK、Android SDK、NDK、依赖包、签名和构建参数见 [Linux 构建说明](docs/BUILD-LINUX.md)。

</details>

<details>
<summary><b>目录结构</b></summary>

```text
app/        Android App（Kotlin · Compose · Hilt · Room）
  core/engine/       Linux 引擎进程、启动与恢复
  core/capability/   设备工具（文件、屏幕、系统、通知、媒体……）
  core/trigger/      自动化规则和事件源
  feature/           界面：对话、轨迹、快捷面板、自动化、设置、登录
js/         dsh 的 android profile、插件、补丁，build-engine.sh → engine.zip
native/linux-launcher/  Android 原生启动器，进入 PRoot / Debian
tools/      Linux 构建、依赖包与发布校验
docs/       架构说明、引擎契约、设计 token、截图
```

</details>

<details>
<summary><b>翻译 / 添加界面语言</b></summary>

`app/src/main/res/values/` 是中文（默认），`values-en/` 是英文。添加一种语言只需两步：

1. 新建 `app/src/main/res/values-<语言代码>/`，复制 `values-en/` 下的全部 `strings*.xml` 并翻译（lint 的 MissingTranslation 会报漏翻的条目）；
2. 在 `app/src/main/res/xml/locales_config.xml` 里加一行 `<locale android:name="<语言代码>" />`。

设置 → 通用 → 语言 的选项和 Android 13+ 系统设置里的“应用语言”都读这份列表，不用改代码；单元测试 `LocalesConfigTest` 会检查两者一致。引擎拿到的语言（`DSH_ANDROID_LOCALE`）跟随 App 语言。

</details>

<details>
<summary><b>设计文档</b></summary>

- [架构](docs/ARCHITECTURE.md)
- [引擎契约（App ↔ dsh）](docs/ENGINE-CONTRACT.md)
- [设计 token](docs/design-tokens.md)
- [Linux 发布与本地更新](docs/RELEASE.md)

</details>

## 致谢

- [DSH-Android](https://github.com/jackwener/DSH-Android)（Apache-2.0）：Android 项目及提交历史的上游。
- [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)：agent 引擎
- [Node.js](https://nodejs.org)；安卓构建参考了 [Termux](https://github.com/termux/termux-packages) 和 [nodejs-mobile](https://github.com/nodejs-mobile/nodejs-mobile) 的做法
- [Shizuku](https://github.com/RikkaApps/Shizuku)（Apache-2.0）：系统增强能力，可选安装
- [ripgrep](https://github.com/BurntSushi/ripgrep)
- [Apache MINA SSHD](https://mina.apache.org/sshd-project/)（Apache-2.0）和 [EdDSA-Java](https://github.com/str4d/ed25519-java)（CC0）：远程模式的 SSH 客户端
- [dsh-llm-service-lite](https://github.com/snnh/dsh-llm-service-lite)（MIT，snnh）：第三方模型适配器，原样内置于 `js/packages/llm-service-lite/`
- [Magpie](https://github.com/yetone/magpie)（MIT）：模型网关与搜索；上游版本和适配说明见 [Magpie 借鉴与上游跟进](docs/MAGPIE-UPSTREAM.md)。

## 声明

本项目是社区项目，与 DeepSeek 官方无关联，也未获其背书。“DeepSeek”及相关商标归其各自所有者所有。

## 许可证

[Apache License 2.0](LICENSE)。Android 应用和 [SugarDot Memory](SugarDot-Memory/) 的项目源码采用 Apache-2.0。内置的 [Magpie](third_party/magpie/LICENSE) 采用 MIT，其他第三方组件遵循各自的许可证，见 [第三方声明](docs/THIRD_PARTY-LINUX.md)。Shizuku 应用由用户从官方发布页单独下载安装。
