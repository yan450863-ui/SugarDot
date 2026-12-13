# Agent 引擎独立更新

入口为「设置 → 关于 → 引擎更新」。手动检查后查看本次改动、下载，沿用应用更新的断点下载、进度和 SHA-256 校验。后台下载和等待不依赖设置页面存活。下载中可取消，重试继续已有下载。

下载后先在私有目录校验并完整解包，等本机所有任务结束，在 EngineManager 的启动锁内停止原引擎、启用新包并重新初始化。已持久化的待更新包在进程重建后继续启用。用户明确不要回退：启用后删除旧独立引擎，不保留旧版选择或启动失败自动恢复。启动失败显示错误并可重试启动同一新版。

仅更新 `engine.zip` 内的 Agent JS、工具、提示词和 SDK。Magpie 原生网关、Node/Linux 运行时、Android UI 与能力桥接仍随 APK 更新。没有改动的原始运行环境继续复用。

下载和重试前重新读取、验证索引。只有用户已查看并确认的签名清单仍然有效、兼容且比当前引擎更新时才开始下载。索引变化后需重新查看，无法核实时停止下载并显示原因。

## 包与兼容范围

更新索引固定为 `yan450863-ui/SugarDot` 的 `main` 分支下的 `updates/sugardot-engine-arm64-v8a.json`。先访问 `raw.githubusercontent.com`。遇到网络故障时依次尝试 GitHub Contents API 的原始文件响应和 `github.com` 的 Raw 入口。每个地址最多等待 6 秒。原地址直接返回 404 时显示「暂无独立更新」。所有入口均无法访问时，显示主请求的错误类别或 HTTP 状态码。收到内容后仅验证该内容，签名失败或文件超限立即停止检查。

如果已配置[独立托管的签名索引](RELEASE.md#应用与引擎的备用查询)，ARM64 设备在主请求遇到网络错误后先尝试该站点。备用站点自身的 404 不能证明暂无更新。只有签名有效、未过期、未落后于当前应用且明确包含 `engine: null` 的索引才能报告暂无更新。若包含独立包，仍需验证其原始签名和宿主兼容性。

索引采用 `{payload, signature}` 信封，两者都是 Base64。SHA256withRSA 签名覆盖原始 payload 字节，手机使用已安装 APK 的签名证书验证。下载 URL 固定为本仓库 `agent-engine-<revision>` Release 的 `SugarDot-Agent-<revision>-arm64-v8a.zip`。

payload 包括 format=1、递增 revision、version、packageName、hostVersionCode、abi、baseEngineSha256、size、sha256、url、notes。严格绑定目标 APK 的 versionCode、架构与内置引擎摘要，避免只有 JS 更新却调用了宿主不存在的接口。签名或兼容校验失败不执行；不自动加载任意上游 DSH 包。重新安装更高版本 APK 后，旧独立包因宿主不同不再覆盖新版内置引擎。

只在包完整、摘要正确、版本文件和入口匹配、路径安全、解包大小符合限制后保存待启用记录。完成前的 staging 仅为完整性暂存，不是旧版备份。启用后的包损坏会报错，不自动退回内置引擎。

## 后续发布

3.1.10/code111 开始随 APK 提供此入口，独立引擎索引尚未发布。没有独立更新时保留随 APK 内置的引擎。

1. 使用集成本入口的 3.1.10 或后续 APK 及对应 `.build.json`。3.1.9/code110 没有此独立更新入口，不能靠上传引擎包给旧应用增加 UI。
2. 针对该宿主开发兼容的 Agent 修复，使用现有 `js/build-engine.sh` 重建 ARM64 引擎。复用已发布 APK 的构建记录作为兼容基线，先完成相关回归。
3. 通过 `tools/enable-release-signing.ps1` 加载现有应用签名环境（JDK 21），运行：

```powershell
python tools/make-engine-update.py --host-build <宿主.build.json> --engine-out <ARM64引擎输出> --revision <递增整数> --notes-zh <仅本次改动.md> --out <新的引擎发布目录>
```

4. 核对输出，将 ZIP 作为 `agent-engine-<revision>` Release 附件发布；该 Release 必须使用 `--latest=false`，不改变应用更新 latest。随后将签名索引提交到 main 的 `updates/sugardot-engine-arm64-v8a.json`，核对公开下载、索引与摘要。密钥、口令不写入命令行、源码或发行附件。
5. 引擎与 APK 使用独立的版本和更新说明。发布前先核对云端最新索引及提交，避免重复发布。
