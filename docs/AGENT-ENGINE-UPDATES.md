# SugarDot 4.0 原生 Agent 引擎独立更新

入口为「设置 → 关于 → 引擎更新」。手动检查后查看本次改动、下载，沿用应用更新的断点下载、进度和 SHA-256 校验。后台下载和等待不依赖设置页面存活。下载中可取消，重试继续已有下载。

独立包只更新 `engine.zip` 内的 Agent JS、工具、提示词和 SDK。Android Node 24、原生扩展、Magpie 和能力桥接由 APK 提供。可选的 Linux 工具环境独立维护，检查、下载和启用引擎均不依赖它。

## 签名与宿主绑定

新引擎清单采用 `format=2`。手机使用已安装 APK 的签名证书，通过 SHA256withRSA 验证 `{payload, signature}` 信封。两个字段都是 Base64，签名覆盖原始 payload 字节。旧 Linux 客户端只识别格式 1，新客户端拒绝格式 1、缺少运行时或携带历史 Linux 版本的包。

| 签名字段 | 校验规则 |
|---|---|
| `runtime` | 与宿主构建记录的 `engineRuntime` 一致，固定为 `android-node24-v1` |
| `version` | `0.2.2-rc.5-android-arm64-` 后跟 10 位小写十六进制。APK 内置版本也必须符合该格式，两个源码摘要可以不同 |
| `packageName`、`hostVersionCode`、`abi` | 与当前安装的 `io.github.jackwener.dsh.linux.standalone`、版本代码和 `arm64-v8a` 完全一致。并装测试包不参与正式更新 |
| `baseEngineSha256` | 对应宿主 APK 的 `engine.sha256`，取自同版 `.build.json` 的 `engineSha256`，转为 64 位小写十六进制 |
| `revision`、`notes` | 正整数发布序号和按语言提供的本次更新说明。每次发布均递增序号 |
| `sha256`、`size` | 核对下载内容，最多 128 MiB，拒绝与内置或当前引擎相同的 ZIP |
| `url` | 只接受 `https://github.com/yan450863-ui/SugarDot/releases/download/agent-engine-<revision>/SugarDot-Agent-<revision>-arm64-v8a.zip` |

## 索引与下载

更新索引固定为 `yan450863-ui/SugarDot` 的 `main` 分支下的 `updates/sugardot-engine-arm64-v8a.json`。先访问 `raw.githubusercontent.com`。遇到网络故障时依次尝试 GitHub Contents API 的原始文件响应和 `github.com` 的 Raw 入口。每个地址最多等待 6 秒。原地址直接返回 404 时显示「暂无独立更新」。所有入口均无法访问时，显示主请求的错误类别或 HTTP 状态码。收到内容后仅验证该内容，签名失败或文件超限立即停止检查。

如果已配置[独立托管的签名索引](RELEASE.md#应用与引擎的备用查询)，主请求遇到网络错误后先尝试该站点。备用站点自身的 404 不能证明暂无更新。外层 `sugardot-release-v1` 和应用清单格式保持不变。外层签名、有效期、应用版本均通过验证后，`engine` 为显式 `null` 才表示暂无独立包。其他情况下该字段须为完整引擎信封的 JSON 字符串，客户端再独立验证内层签名及全部兼容条件。

下载和重试前重新读取索引。用户确认的内容发生变化时需重新查看。每个宿主用 `highest.json` 保存已验证的最高序号及对应签名清单。即使重启，较低序号和同序号不同内容都无法替换已知新版。相同清单可继续下载。下载缓存使用 `downloads/<sha256>.part`，校验通过后改名为 `<sha256>.zip`。

## 缓存和切换

应用私有目录为 `files/engine-updates/<runtime>/<hostVersionCode>/<abi>/<baseEngineSha256>/`。每个宿主独立存放下载、最高序号、待启用记录和当前选择。升级时忽略旧根目录的 `current.json`、`pending.json`、解包目录和下载残片，不迁移旧包。

1. 在文件锁内复核签名、宿主、序号和 ZIP 摘要。完整解包后核对 `engine-version.txt` 与入口，拒绝路径别名、重复条目、`.node` 和 `.so` 原生库。解包上限为 512 MiB 和 100,000 项。
2. 完整包移到 `<sha256>/` 后才原子写入 `pending.json`。进程重建后重验待启用记录、最高序号、安装标记、包内版本和入口。
3. 等待本机任务结束，在 `EngineManager` 启动锁内停止旧引擎，或由新引擎进程在启动时切换。原子写入 `current.json` 后清理待启用记录和旧独立包。若此时进程退出，重启可完成清理。已启用包损坏或启动失败时报告错误，不自动回退。

## 后续发布

1. 使用目标原生 ARM64 Release APK 对应的 `.build.json`。核对固定证书、干净源码、`engineRuntime` 和 `engineSha256`。历史 Linux 构建记录不能用作基线。
2. 针对该宿主重建原生 JS 引擎，使用 `toolchains/out/engine-native-arm64/` 中配套的 `engine.zip` 与 `engine-version.txt`。先完成回归，核对已有最高 `revision`，选择更大且未使用的序号。
3. 通过 `tools/enable-release-signing.ps1` 加载已有签名环境（JDK 21），用下列命令生成发布文件。

```powershell
python tools/make-engine-update.py --host-build <宿主.build.json> --engine-out <ARM64引擎输出> --revision <递增整数> --notes-zh <仅本次改动.md> --out <新的引擎发布目录>
```

4. 核对输出，将 ZIP 作为 `agent-engine-<revision>` Release 附件发布。该 Release 使用 `--latest=false`，保持应用更新 latest。将签名索引提交到 main 的 `updates/sugardot-engine-arm64-v8a.json`，核对公开下载、索引与摘要。密钥、口令不写入命令行、源码或发行附件。
5. 若配置了独立托管，重新运行 `tools/make-update-index.py` 生成外层签名索引，保留内层引擎信封和 GitHub 下载路径。
