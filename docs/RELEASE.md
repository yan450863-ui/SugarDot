# 发布与更新

三款应用只维护一套版本，统一使用 SugarDot 2.7 已有的签名。证书 SHA-256 固定在 `tools/signing-certificate.sha256`，签名材料保留在现有本地工具链中。构建入口只读取已有材料并核对证书。

版本由 `tools/release.properties` 管理。每次发布提高 `versionCode`，在 `ReleaseHistorySection.kt` 顶部新增版本并在 `values` 添加中文更新记录。运行 `ReleaseHistoryTest` 核对首条记录、版本和顺序。公开发行只构建 ARM64 Release，x86_64 仅用于内部验收。

1. 通过 `tools/build-linux.ps1` 构建。脚本检查现有签名材料和成品证书，生成 APK 与 `.build.json`。
2. 核对应用 ID、版本、架构、APK 摘要、固定签名及依赖摘要，完成本次修改相关检查。
3. 手机更新默认只上传 ARM64 APK 和应用更新清单，摘要写入发布说明。其他组件只在变更时上传，沿用各自的固定下载地址。Windows 助手发版时同步 tools/bridge-release.json、README 和官网的助手链接。保留被引用的历史附件。

ARM64 更新清单通过现有工具生成，工具从成品 APK 读取版本、签名、大小与文件摘要。

```powershell
python tools/make-update-manifest.py <APK> --notes-zh <本次更新说明.md> -o sugardot-update-arm64.json
```

发布后核对 [最新正式发行](https://github.com/yan450863-ui/SugarDot/releases/latest) 的跳转目标和[在线清单](https://github.com/yan450863-ui/SugarDot/releases/latest/download/sugardot-update-arm64.json)。按清单实际下载 APK，核对版本码、文件名、大小及 SHA-256。单独的引擎和配套包使用 `--latest=false`，保留应用的最新发行入口。

已安装 SugarDot 2.7 或其他相同证书版本的用户，在「设置 → 关于 → 应用更新」覆盖升级。应用核对包名、签名、版本、架构和 Android 版本后，交由系统确认。v1 Linux 依赖继续复用。

此前其他签名的简应用、简浏览器及旧生态包与这一签名不同。首次切换前须通过各应用现有导出功能保留重要文件和配置，按该应用发行页说明完成迁移。Android 无法直接覆盖不同证书的相同包名，实际数据迁移尚待逐设备验证。自动卸载和清除数据不属于更新流程。

## 应用与引擎的备用查询

默认从 GitHub 最新正式发行读取清单。请求失败或 2 秒内未返回时尝试下一条线路，保留仍在运行的主请求。GitHub API 备用请求只接受正式发行，按附件 ID 获取清单，核对标签、清单及 APK 的大小与 SHA-256。应用查询共用 25 秒上限。GitHub 两条线路都可能跳转到同一附件域名。

项目可将应用和引擎的签名索引存放在独立的 HTTPS 静态站点。未配置时不会访问该站点。上线时按以下步骤操作。

1. 在已启用发行签名的构建机上使用 Python 3.11 或更新版本执行 `python tools/make-update-index.py <正式包目录> -o <新目录>/sugardot.json`。工具核对 GitHub latest、本地正式清单、APK 和构建记录，再读取独立引擎索引。只有官方原地址直接返回 404 才能写入 `engine: null`。生成过程不上传文件。
2. 向自有站点仅同步 `sugardot.json`，使用短缓存或 `Cache-Control: no-cache`。发布新应用或独立引擎时立即更新，平时在七天有效期内重新生成。签名只在构建机完成。核对公开地址返回的内容与本地文件逐字节一致。
3. 在 `tools/release.properties` 添加 `updateIndexUrl`，值为上述固定 HTTPS JSON 地址，再构建客户端。先让现有正式版的清单在站点可用，再发布新客户端。客户端会在主地址和 GitHub API 之间尝试该地址。验收时分别检查签名失效、过期、旧版本、国内直连和完整下载。
4. 这个地址只提供查询。APK、引擎 ZIP 和 Linux 依赖仍由原渠道提供。若需要独立下载线路，另行部署对应文件并核对来源、摘要和安装签名。

应用会记住已知的最高版本码。低于已安装、跳过或已知版本的清单不能触发下载。已缓存的更新在下载或重试时重新核对，附件或更新说明变动时重新交由用户确认。仅能访问独立站点时，结果取决于最近一次成功同步，过期后回到 GitHub 查询。
