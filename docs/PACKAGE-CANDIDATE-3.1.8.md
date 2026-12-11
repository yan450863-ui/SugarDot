# SugarDot 3.1.8 打包候选分支

- 分支：`dot/package-3.1.8`，包含 `dot/cloud-sync` 截止 `0d72486` 的全部提交。改动清单见 [整合说明](CLOUD-SYNC-3.1.8.md)。
- 没有提高版本号、生成发布清单或替换发布包；候选包仍为 3.1.8 / 109。需要正式发布新版时再处理版本号与更新源。

## Windows 主机

在现有仓库取出独立工作目录，不必切换或合并主线：

```powershell
git fetch origin dot/package-3.1.8
git worktree add --detach ..\SugarDot-package FETCH_HEAD
```

进入该目录，按 [构建文档](BUILD-LINUX.md) 使用现有 JDK 21、SDK、NDK、Go、Python、原签名与工具链路径运行 `tools/build-linux.ps1 -Architecture arm64`。首次从本分支打包不要加 `-SkipEngine`，不要加 `-Publish`；用同一工具链生成本次 APK 和同名 `.build.json`。兼容覆盖安装需使用原签名。简浏览器补丁已在独立仓库，联调要用包含 [2df6d66](https://github.com/yan450863-ui/jian-app/commit/2df6d66ac3147fd055e6486080999a399438d366) 的简浏览器构建。

如需启用 GitHub 登录与建议提交，打包进程需配置 [GitHub App 的公开客户端 ID](github-feedback.md)，不要加入令牌或私钥。未配置时保留手动浏览器流程。

## 验证边界

云端用锁定依赖重建 ARM64 引擎 ZIP、核对引擎摘要和画布来源，并检查改动涉及的 Kotlin 语法、Android XML 和构建脚本。没有生成完整 Android APK，也没有真机联调；主机出包后先验收模型服务、引擎启动和简浏览器联通。

- 有实装引擎依赖的定向回归：211 项通过，1 项跳过；APK 内嵌引擎校验脚本的 5 项测试通过。
