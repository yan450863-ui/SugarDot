# Linux 版发布

版本由 [`tools/release.properties`](../tools/release.properties) 统一管理。每次发布提高 `versionCode`，并在关于页的更新记录中添加日期和用户可见的改动。原版 Android 引擎和 APK 更新源不用于本项目。

1. 按 [Linux 构建](BUILD-LINUX.md) 生成 x86_64 验收包和同一源码的 ARM64 Release 包。
2. 核对 APK 包名、签名与前一版一致，确认版本号、APK 和依赖 SHA-256 与构建记录一致。
3. 验收后用 `build-linux.ps1 -Publish` 输出到项目的 `发布/`，更新安装说明、校验清单和项目现状。归档旧包时同时保留构建记录。

用户可以在「设置 → 高级 → 应用更新」选择更新包，或从「关于 → 应用更新」进入同一页。应用会校验包名、签名、版本、架构和 Android 版本，提交后由 Android 确认覆盖安装。

普通 ARM64 版也可在同一页检查 GitHub 更新。发布人将签名后的普通 APK 与 `sugardot-update-arm64.json` 一起上传到同一个 GitHub Release，标签采用 `v<版本名>`。在 APK 与清单都上传并核对后，将该版设为最新正式 Release。应用通过 GitHub 的 `releases/latest/download` 地址获取清单。

```powershell
python tools/make-update-manifest.py <已验签的普通版APK> --notes-zh <更新说明.md> -o sugardot-update-arm64.json
```

生成时用 `--previous-manifest <上一版清单>` 延续更新历史。可重复传入缺失的中间版本。手机按已安装的版本代码过滤，显示跳过的版本以及目标版本的改动。

内测版、调试版和模拟器包不使用公开更新源。新增版本按 `主版本.次版本.修订号` 区分。次版本变化属于完整更新，例如 `2.0.3 → 2.1`；同一主、次版本内修订号增加属于补丁更新，例如 `2.1 → 2.1.1`。两个提醒开关默认开启，前台进入应用时查询。两类更新目前都安装完整 APK。

日常更新包就是与已安装版本同包名、同签名、同架构且 `versionCode` 更高的完整 APK。不要卸载旧版；覆盖安装保留会话和设置。Linux 依赖版本未变化时只发 APK，继续使用已导入的环境；依赖版本变化时才同时分发对应架构的依赖 ZIP。

下一版计划：对话工作过程只显示打开或读取网页的状态，隐藏网页工具的原始 JSON；模型仍可读取和操作网页，正文链接照常可打开。
