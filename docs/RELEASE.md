# 发布与更新

三款应用只维护一套版本，统一使用 SugarDot 2.7 已有的签名。证书 SHA-256 固定在 `tools/signing-certificate.sha256`，签名材料保留在现有本地工具链中。构建入口只读取已有材料并核对证书。

版本由 `tools/release.properties` 管理，每次发布提高 `versionCode`，在应用内更新记录中记录用户可见改动。公开发行只构建 ARM64 Release；x86_64 仅在确需模拟器专项验收时内部构建。

1. 通过 `tools/build-linux.ps1` 构建。脚本检查现有签名材料和成品证书，生成 APK 与 `.build.json`。
2. 核对应用 ID、版本、架构、APK 摘要、固定签名及依赖摘要，完成本次修改相关检查。
3. 将 APK、`sugardot-update-arm64.json`、SHA-256 和对应源码上传到 `v<版本号>` 发行页。核对公开附件后设置为最新版本，并更新配套应用链接。

ARM64 更新清单通过现有工具生成，工具从成品 APK 读取版本、签名、大小与文件摘要。

```powershell
python tools/make-update-manifest.py <APK> --notes-zh <更新说明.md> --notes-en <Release-notes.en.md> --previous-manifest <上一版清单> -o sugardot-update-arm64.json
```

已安装 SugarDot 2.7 或其他相同证书版本的用户，在「设置 → 高级 → 应用更新」覆盖升级。应用核对包名、签名、版本、架构和 Android 版本后，交由系统确认。v1 Linux 依赖继续复用。

此前其他签名的简应用、简浏览器及旧生态包与这一签名不同。首次切换前须通过各应用现有导出功能保留重要文件和配置，按该应用发行页说明完成迁移。Android 无法直接覆盖不同证书的相同包名，实际数据迁移尚待逐设备验证。自动卸载和清除数据不属于更新流程。
