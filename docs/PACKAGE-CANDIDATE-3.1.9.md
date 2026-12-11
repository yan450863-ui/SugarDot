# SugarDot 3.1.9 独立打包候选

基于正式标签 `v3.1.9`（`d09af4e`），沿用 3.1.9 / versionCode 110 与原包名，保留流式收尾修复及 Android Bundle 下载修复。只移动候选分支，不改主线或发布资产。

- 模型面板：思考强度移到顶栏，「管理」左侧，档位名称在滑块下。
- GitHub：设置页右侧直接登录，授权后显示账号名和红色退出。打包保留公开的 `SUGARDOT_GITHUB_FEEDBACK_CLIENT_ID`，否则仅支持网页登录。
- DeepSeek：未登录时右上角登录，登录后原位显示红色退出。保留账号、余额、充值与用量；API Key 收为一行，不再在底部重复显示退出。独立搜索配置从「功能模型 → 联网搜索 → 独立搜索 → DeepSeek」进入，不删除已保存的配置。

Windows 主机：
```powershell
git fetch origin dot/package-3.1.9
git worktree add --detach ..\SugarDot-package-3.1.9 FETCH_HEAD
```
进入新工作目录，按 [Windows 打包说明](BUILD-LINUX.md) 运行 `tools/build-linux.ps1 -Architecture arm64`，首次不要加 `-SkipEngine` 或 `-Publish`。使用原签名方可覆盖安装。打包后分别验证滑块、GitHub 授权回跳、DeepSeek 登录与退出、独立搜索设置入口，以及工具调用后继续输出。
