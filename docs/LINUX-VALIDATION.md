# Linux 实验版验收记录

验证日期为 2026-11-29。版本为 `0.3.11-linux.1`，源码基线为 `283a6eafeba171f744951c0d4f3182e47f8f197f`，包含本次尚未提交的 Linux 移植改动。

测试设备为 MuMu Android 15 的独立实例，分配 4 个 CPU 核和 6 GB 内存，屏幕为 1220 × 2712、480 DPI。已实际运行的架构为 x86_64。目标真机为 Redmi K70 至尊版。

## 构建与依赖

- 已生成 arm64 手机 APK、x86_64 模拟器 APK及各自的离线依赖 ZIP，构建与签名核验结果见 [BUILD-LINUX.md](BUILD-LINUX.md)。
- Debian 基础层按上游 Ed25519 签名清单及 SHA-256 校验。Python 的 15 个 Debian 包按已验签的索引校验 SHA-256，并由 APT 求得安装顺序。
- 在模拟器内使用应用 UID、PRoot 和 Linux Node.js v24.22.3 完成软件测试。

## 已通过的软件测试

| 项目 | 实际结果 |
|---|---|
| 私有能力桥 | 两项 abstract socket 测试通过，覆盖连接前请求、通知、断连和缺失端点 |
| SDK 与模拟模型 | 模型列表、账号状态、初始化、多轮工具调用、流式回复正常 |
| Linux 命令 | Bash 执行、文件写入、Python 计算、Git 和 apt 命令输出正常 |
| Android 能力协议 | 模拟能力注册、加载、调用与结果返回正常 |
| 写操作审批 | 能力调用经过 SDK 审批并得到允许后执行 |
| 图片处理 | Linux sharp 成功编码 PNG |
| 正常退出 | SDK shutdown 后引擎返回退出码 0 |
| Python 安装 | 15 个包按顺序逐个 dpkg 安装成功 |
| Python 标准库 | Python 3.13.5、OpenSSL 3.5.7、系统 CA、SQLite 3.46.1 查询通过 |
| Python 虚拟环境 | venv 创建成功，环境内 pip 25.1.1 正常运行 |
| JavaScript 定向回归 | prompt 相关 8 项测试通过，JS/Bash 语法与差异格式检查通过 |

模拟模型测试使用 `js/test/linux-runtime-smoke.mjs` 和 `js/test/fixtures/linux-model.mjs`。能力桥专项使用 `js/test/bridge-socket.test.mjs`。详细合成事件及引擎日志位于项目的 `废弃文件/验证记录/`。

## 应用界面与真实模型

- 新包 `io.github.jackwener.dsh.linux` 通过原生界面导入离线依赖 ZIP，Debian 解包及 Python 离线 dpkg 安装成功。
- 原模型设置界面成功读取 33 个模型，连接与工具调用探测通过。
- 使用真实模型 `api/deepseek-v4.1-flash:free` 从应用界面发起任务，约 9 秒完成 Python 计算、Git 查询和文件写入读回。Python 返回 `42`，Git 为 `2.47.3`，`home/linux-real-test.txt` 由独立 run-as 读取复核为 `42`。
- 测试凭据仅输入应用并由其 Keystore 流程保存，验收记录省略服务地址及凭据。
- 原 `file_search` 经界面发起真实模型调用，使用 Debian ripgrep 搜索共享存储，返回 `/storage/emulated/0/Download/dsh-linux-search.txt`，大小 15 B。模拟模型的相同能力链也返回一致结果。

## 覆盖更新与异常退出

- 覆盖安装同一 APK 后，启动未再次弹出依赖导入界面，模型配置与测试文件保留。
- 覆盖安装前后 `.dsh-base-installed` 的修改时间均为 `1795927097`，已安装的镜像得到复用。
- 真实应用界面发起 `sleep 300`，确认 Bash 和 sleep 已启动后点击停止。三秒内应用引擎进程、PRoot、Bash 与 sleep 全部退出，界面显示已停止。
- 在新包 UID 下启动专用父 shell、原生 guardian、PRoot 和 60 秒 sleep。确认三进程均存活后仅向测试父 shell 发送 SIGKILL。两秒后检查 PRoot 与 sleep 均已退出，未遗留测试进程。真实应用主进程未参与此终止操作。
- 专项证据位于项目 `废弃文件/验证记录/lifecycle-result.json`，执行入口为同目录 `lifecycle-parent.sh`。
- 点击停止后再次发送读取文件请求，引擎重新启动，约 5 秒返回文件内容 `42`，随后真实文件搜索也成功。

## 限制与未验证项

- arm64 产物已完成构建和签名核验，尚未在 Redmi K70 至尊版上安装运行。
- 无障碍、Shizuku、通知、定时任务等原有系统能力尚未完成全量回归。
- 冷启动时间、峰值内存、后台长期运行、持续功耗及 HyperOS 回收行为尚未测量。
- 旧测试包曾出现应用 UID 范围的外网访问失败。新实验包的 DNS 与 TCP 连通测试成功，旧包差异的原因尚未确定。
- 额外执行的 extensions-unit 测试在 Windows 上有两项既有 POSIX 路径假设失败。相关功能代码未因该测试调整。
