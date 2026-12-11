# Linux 版构建

基线为 `jackwener/DSH-Android` 的 `283a6eafeba171f744951c0d4f3182e47f8f197f`。当前构建使用 JDK 21、Gradle 9.8.2、Android SDK 37.2 和 NDK r28c，最低 Android 10，目标 API 36。

## 构建工具

- 准备项目专用工具链目录，并按脚本约定将 Android SDK 放在 `sdk/`、Git for Windows 放在 `git-for-windows/`、Python 3.13 放在 `python/`。NDK 可通过 `-NdkHome` 指定。
- 安装 JDK 21、Go 1.26.8 和 Node.js 24。Node.js 放入 PATH；npm CLI 可从 Node.js 安装目录中的 `node_modules/npm/bin/npm-cli.js` 取得。

Windows 的 AIDL 工具对中文路径存在编码问题。构建使用两个 ASCII 盘符映射，映射前确认盘符未被其他用途占用。

```powershell
subst R: "C:\dev\SugarDot"
subst T: "C:\dev\SugarDot-toolchains"
Set-Location R:\
.\tools\build-linux.ps1 -Architecture arm64 -Toolchains T:\ `
  -JavaHome 'C:\dev\jdk-21' `
  -NpmCli 'C:\Program Files\nodejs\node_modules\npm\bin\npm-cli.js' `
  -GoExe 'C:\Program Files\Go\bin\go.exe' `
  -OutputDirectory 'C:\dev\SugarDot-artifacts'
```

MuMu 使用相同版本的 x86_64 包，将 `-Architecture arm64` 改为 `-Architecture x64`。构建默认使用 `-BuildType Release`，用于正常安装与交互性能验收。需要 `run-as` 等调试专项时显式加 `-BuildType Debug`。首次完成引擎和镜像准备后，纯 Kotlin/Java 调整可加 `-SkipEngine -SkipRuntime`。`-SkipEngine` 会检查缓存的 JavaScript 来源摘要，缺少摘要或源码变化时需重建引擎。Java、npm、Gradle 临时数据均放在本项目工具链目录。

普通构建输出 APK 与同名 `.build.json` 记录，默认放入项目 `候选版本/builds/<版本>/<ABI>/<release或debug>/<时间>/`，也可指定任务目录。APK 只带 Android 原生组件、与应用同步的 `engine.zip` 及三个校验清单。Debian 和 Python 离线依赖包在工具链中校验并复用，添加 `-IncludeDependencies` 才复制到输出目录。普通 APK 更新不要求重新下载依赖包。

## 固定签名

发行构建固定使用 SugarDot 2.7 的既有证书，指纹位于 `tools/signing-certificate.sha256`。`tools/enable-release-signing.ps1` 只读取工具链的现有签名材料。缺少材料时应恢复已有备份，构建入口会终止。

## 多对话统一构建

主对话记忆原生库由 [SugarDot-Memory](../SugarDot-Memory/) 构建。将该目录映射到 `M:`，使用 `scripts/setup-rust.ps1` 准备工具链，再用 `rustup target add --toolchain 1.92.0 aarch64-linux-android` 安装 ARM64 目标（模拟器用 `x86_64-linux-android`），运行 `scripts/build-android.ps1`。Android 构建入口自动拾取工具链的 `out/memory-native/<ABI>/`，也可用 `-MemoryNativeOut` 指定。未提供时仍可构建 Android 应用，产物不包含记忆原生库。


版本唯一来源是 `tools/release.properties`，由 Gradle 和 PowerShell 构建入口共同读取。新一轮发布提高 `versionCode`；仅当运行环境发生实质变化时提高依赖版本。

集成人员在 `协作.md` 确认本轮任务完成后，执行相同构建命令并添加 `-Publish`，默认输出到项目 `发布/`。正式 APK 使用版本名及构建类型，例如 `DSH-Android-Linux-1.0-<abi>-release.apk`。脚本拒绝覆盖已有同版本同架构同构建类型的正式包。向 `发布/` 输出必须明确带 `-Publish`。

构建持有源码目录 `.gradle/linux-build.lock` 的独占文件锁，ARM64 与 x86_64 共用 Gradle 输出时串行执行。使用原路径和映射盘符启动的构建也会竞争同一锁。其他对话可以继续编辑，但构建结束时若源码摘要变化，脚本停止交付该包，待编辑完成后重新构建。

每个 `.build.json` 保存版本、ABI、buildType、Git 基线、已跟踪差异 SHA-256、含未提交新文件的全源码 SHA-256、引擎 ZIP 摘要、依赖包摘要及 APK 摘要。文件内容或 Git 基线变化都会生成不同来源记录，便于辨认各个测试包。

APK 交付前会检查实际内嵌的 `engine.zip`、校验标记和暂存引擎是否一致，并核对内嵌画布工具及提示与对应源码的摘要（兼容 Windows CRLF 换行）。`.build.json` 的 `canvasBundle` 保存这两份源码的规范化 SHA-256。不匹配时先去掉 `-SkipEngine` 重建，不要用文件名判断包的版本。

如果手机复测画布没给出预期提示，使用实测 APK 与对应源码检查，不要把另一版本的 APK 当作实测包：

```powershell
python .\tools\verify-canvas-bundle.py --apk <APK路径> --source-root <对应源码目录> --build-record <可选的同名.build.json路径>
```

没有同名构建记录时可去掉 `--build-record`。该检查不会运行 APK，也不能证明设备实际加载了哪个包。另留存应用显示的版本号与 build number、原始 `canvas_update` 入参及工具回执；`canvas_read` 返回的是元素，不返回布局警告。回执中的 `bounds` 是逻辑坐标，文字和穿框提示为启发式估计，不等于手机截图的像素边界。

如果复用了早期中文临时路径生成的 AIDL 缓存，先用相同环境执行一次 `gradlew.bat :app:compileDebugAidl --rerun-tasks --no-build-cache`，再构建 APK。

## 固定来源与校验

- `tools/fetch-linux-runtime.py` 固定 `sorsama/dsh-mobile-runtime` 的 `2026.11.26-2`。下载清单 SHA-256 为 `41444c9881b6d9deee935db40999da0d05d7c2adb3410b7a92e895cf3515a345`，签名文件 SHA-256 为 `3c2611595f764fe978c67763d31ec9fc9bab5321d612839d8c292ba6e6671a7f`。基础镜像和 PRoot 逐个按该清单检查大小与 SHA-256。安装器再次验证 Ed25519 签名。
- DSH 固定为 `0.2.2-rc.5`，npm 依赖由 `js/engine/package-lock.json` 锁定。架构专用模块下载后校验锁文件的 SHA-512。
- NDK 原包为 Google 的 `android-ndk-r28c-windows.zip`，SHA-1 为 SDK 清单提供的 `086bba43ff2f5eb0e387b15c8278bb4e0d89ba1d`。`libdshlinux.so` 由 `native/linux-launcher/main.c` 编译，ELF 按 16 KiB 页对齐。
- Shizuku 改由用户从官方渠道自行下载安装，构建不再捆绑安装包。
- 第三方许可与对应源码位置见 [THIRD_PARTY-LINUX.md](THIRD_PARTY-LINUX.md)。

## Python 离线层

Python 使用 Debian trixie `python3`、`python3-venv` 及其缺失依赖，共 15 个包。原始基础镜像保持上游签名内容。Python 层仅装载 `.deb` 文件，首次安装在 PRoot 中依照依赖顺序逐包执行 `dpkg --install`，由 Debian 的安装脚本完成配置并登记包管理状态。

构建记录保存在 `toolchains/out/python-layer-build`，包括已通过 Debian archive keyring 验签的 `InRelease`、两种架构的 `Packages.xz`、APT 生成的 `plan-*.txt` 和 `uris-*.txt`。索引 SHA-256 与 `InRelease` 一致，每个 `.deb` 再按索引的 SHA-256 校验。依赖包名与安装顺序在 `tools/python-packages.json`，可重复生成资源。

```powershell
T:\python\python.exe R:\tools\build-python-layers.py `
  --cache T:\out\python-layer-build `
  --selection R:\tools\python-packages.json `
  --out T:\out\python-layers `
  --tar C:\Windows\System32\tar.exe
```

`python-layers.json` SHA-256 为 `244c2119ba36c969944a7881d2a52b2b600c1070ca985a147866b85889898174`，固定在安装器中。`package-linux-dependencies.py` 把每种架构的两层和三个清单打成 `ZIP_STORED` 压缩方法的 ZIP，避免再次压缩已经压缩的镜像。

## APK 与签名

SugarDot 2.0.2 包名为 `io.github.jackwener.dsh.linux.standalone`，可与上游包并排安装。应用版本与输出名称由 `tools/release.properties` 决定，依赖包为 `DSH-Linux-Dependencies-v1-<abi>.zip`。

本机实验包使用 Android Debug RSA 2048 签名，并启用 v1、v2、v3。证书 SHA-256 为 `7733d5dc51949ba56fb4981bc493dabffbe2043450113b34d19c2ba94a933910`。密钥保存在 `toolchains/android-user/debug.keystore`。再次编译安装时应继续使用同一个密钥。签名验证可以执行 SDK 的 `apksigner.jar verify --verbose --print-certs <APK>`。

Release 构建在未设置独立发布签名时沿用上述密钥，可覆盖安装现有 Debug 版本。Release 的应用调试标记关闭，当前 R8 与资源压缩仍关闭。Debug 与 Release 文件名、输出目录和构建记录分别标注类型；需要读取应用私有目录的 `run-as` 测试应使用 Debug 包。

安装和首个对话结果以项目测试记录为准。构建成功仅代表可编译、打包和签名。
