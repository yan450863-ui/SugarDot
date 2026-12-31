# SugarDot 4.0 原生引擎与 Linux v2 构建

本文对应 [发行配置](../tools/release.properties) `4.0.0`（`versionCode=118`），包名 `io.github.jackwener.dsh.linux.standalone`，仅支持 ARM64。下文记录本地构建与验收，线上可用性以实际发行附件为准。

**基础对话可直接使用 APK。** `:engine` 进程通过 JNI 启动 Android Node.js 24.22.1，内置模型服务直接运行 `libmagpie.so`。Python、Bash、Git 等工具按需安装 Linux v2，在 Debian 和 PRoot 中运行。模块内的 Linux Node.js 24.22.3 与主引擎分别维护。[Agent 独立更新](AGENT-ENGINE-UPDATES.md)只替换引擎 JS 包。

## Windows 构建环境

使用 [共享入口](../tools/build-linux.ps1)。以下命令从项目根目录运行，示例沿用本机映射，`R:\` 指向 `源码\`，`T:\` 指向项目的 `toolchains\`。其他机器可调整盘符和工具路径。Windows AIDL 工具需要可用的 ASCII 路径，已有盘符先核对指向，不要覆盖其他映射。

- 使用 JDK 21、Android SDK 37.2、NDK r28c、Git for Windows、Python 3.13 和 PATH 中的 Node.js 24。工具链目录包含 `sdk/`、`ndk/android-ndk-r28c/`、`git-for-windows/`、`python/`。可用 `-NdkHome` 指定 NDK。项目沿用 Gradle 9.8.2，最低 Android 10，目标 API 36。
- [Magpie 模块](../third_party/magpie/go.mod)声明 Go 1.26.8，本机使用 Go 1.26.10。入口使用本地 Go 工具链和 NDK 的 Android API 29 编译器构建 ARM64 PIE。`libdshlinux.so` 由 [Linux 启动器](../native/linux-launcher/main.c)编译，两者按 16 KiB 页对齐。
- 准备 SugarDot 2.7 沿用的固定签名材料和 Python v2 输入。完整构建会校验或制作依赖 ZIP，即使用户尚未安装 Linux v2。预展开层和原始缓存的目录见下文。

[SugarDot Memory](../SugarDot-Memory/scripts/build-android.ps1) 有独立的 ARM64 构建脚本，使用 Rust 1.92.0 的 `aarch64-linux-android` 目标，产物位于 `out/memory-native/arm64-v8a/`。当前共享入口不接受旧说明中的 `-MemoryNativeOut` 参数。

## 构建 ARM64 候选

```powershell
$jdk = (Resolve-Path -LiteralPath '.\work\jdk21').Path
$go = 'T:\tmp\relay-gopath\pkg\mod\golang.org\toolchain@v0.0.1-go1.26.10.windows-amd64\bin\go.exe'
$env:GOPATH = 'T:\tmp\sugardot-go'
$env:GOCACHE = 'T:\out\sugardot-go-build'
& 'R:\tools\build-linux.ps1' -Architecture arm64 -BuildType Release `
    -Toolchains 'T:\' -JavaHome $jdk -GoExe $go `
    -NpmCli 'T:\npm-runtime\node_modules\npm\bin\npm-cli.js' `
    -IncludeDependencies
```

默认输出到 `候选版本/builds/4.0.0-standalone/arm64-v8a/release/<时间>/`，也可用 `-OutputDirectory` 指定新的任务目录。APK 为 `DSH-Android-Linux-4.0.0-standalone-arm64-v8a-release.apk`，配有同名 `.build.json`。

| 参数 | 实际作用 |
|---|---|
| `-IncludeDependencies` | 把已制作的 ZIP 复制到交付目录。省略时 ZIP 仍在 `T:\out\dependencies`。 |
| `-SkipRuntime` | 跳过上游镜像、PRoot、加载器及对应源码的获取。仅在这些缓存齐全时使用，仍执行 Android Node 校验、Magpie 编译和 v2 制包。 |
| `-SkipEngine` | 复用 `out/engine-native-arm64`，校验 `out/engine-native-source-arm64.sha256`。JS 来源变动或缓存缺失时去掉该参数重建。 |
| `-PrepareEngineOnly` | 完成原生组件和引擎准备后返回，跳过 v2 制包和 APK 构建。 |
| `-IsolatedTest` | 在包名后加 `.enginecheck`，使用独立应用数据。验证原包覆盖升级时去掉此参数。 |
| `-BuildType Debug` | 用于需要 `run-as` 等调试能力的专项测试。默认构建类型为 Release。 |

入口拒绝 `-Architecture x64`。`-IsolatedTest` 和 `-PrepareEngineOnly` 均不能与 `-Publish` 同用。正式包由主集成核对协作登记后使用 `-Publish` 输出至 `发布/`。入口拒绝覆盖已有同名正式包，写入本地目录不会上传 GitHub。

## 单独制作 Linux v2 依赖包

完整构建已包含以下流程。单独制包时先确认共享输出目录空闲，保留 `out/engine-native-arm64` 中已有的主引擎文件。[制包脚本](../tools/package-linux-dependencies.py)需要 `out/runtime-packages` 下的基础层、`manifest.json` 和 `manifest.json.sig`。若尚未准备这些文件，可先单独获取。

```powershell
& 'T:\python\python.exe' -B 'R:\tools\fetch-linux-runtime.py' `
    --runtime-out T:/out/runtime-packages --native-out T:/out/jniLibs `
    --source-out T:/out/linux-runtime-sources --abi arm64-v8a
```

以下命令使用项目现有签名材料，签名脚本核对 [固定证书指纹](../tools/signing-certificate.sha256)。不要将签名变量、密钥或密码写入日志。

```powershell
$env:PYTHONUTF8 = '1'
$env:JAVA_HOME = (Resolve-Path -LiteralPath '.\work\jdk21').Path
& 'R:\tools\enable-release-signing.ps1' -JavaHome $env:JAVA_HOME -Toolchains 'T:\'
& 'T:\python\python.exe' -B 'R:\tools\package-linux-dependencies.py' `
    --abi arm64-v8a --version v2 --runtime T:/out/runtime-packages `
    --python T:/out/python-v2 --engine-out T:/out/engine-native-arm64 `
    --out T:/out/dependencies
```

`out/python-v2` 中缺少 `python-arm64-v8a.tar.zst` 或 `python-layers.json` 时，制包脚本自动调用 [Python 制层脚本](../tools/build-python-layers.py)。它从同级 `python-layer-build` 读取已校验的 `InRelease`、`Packages-arm64.xz` 和 `arm64/*.deb`，不会联网补齐 Debian 缓存。需要单独重制时执行下行。

```powershell
& 'T:\python\python.exe' -B 'R:\tools\build-python-layers.py' `
    --cache T:/out/python-layer-build --selection R:/tools/python-packages.json `
    --base-archive T:/out/runtime-packages/base-arm64-v8a.tar.zst `
    --out T:/out/python-v2 --tar "$env:SystemRoot\System32\tar.exe"
```

开发机从 15 个 Debian 包的 `data.tar.xz` 读取文件、权限和链接，按基础层 tar 列表去重公共目录，拒绝重名文件和经链接写入的路径。系统 `tar.exe --format=gnutar --zstd` 压缩后再次核对条目列表。手机直接解包，无需逐包运行 `dpkg`。构建侧 `python-layers.json` 的固定 SHA-256 为 `883d4cf9c6a56d56e62b7d2256f4734bbac7d6192e4f0cb95fb089d1558062f5`，该文件只留在工具链中。

## 本地成品与验签

| 本轮产物 | 字节数 | SHA-256 |
|---|---:|---|
| `base-arm64-v8a.tar.zst` | 92,540,272 | `ada3f8ab46275ea9d34e3988b9f7c23e0cf7349404425ab41e6cd71b94e72dec` |
| `python-arm64-v8a.tar.zst` | 10,374,406 | `413c6dc3916eb8e74728ca28d68b2060b82d4bc463cd441c57ef2b8dc0d0312d` |
| `DSH-Linux-Dependencies-v2-arm64-v8a.zip` | 102,925,797 | `5718e2d02e44e62a7d61187dbc23d114ba83e27b8ce9ab7bc158fac6e3ffffe0` |

ZIP 约 98.16 MiB，采用 `ZIP_STORED`。`linux-v2/` 下只有两层和三份清单。APK 的 `assets/linux-v2/` 来自 `out/engine-native-arm64/linux-v2/`，含下列四个小文件。

1. `manifest.json` 与 `manifest.json.sig` 保留上游原件。客户端验证 Ed25519 签名，并对比 ARM64 基础层的摘要、大小和条目数。
2. `layers.json` 由 [EngineUpdateSigner.java](../tools/EngineUpdateSigner.java) 使用项目固定证书对应的密钥签名，绑定 v2、4.0.0、ABI 和双层信息。这三份清单同时写入 ZIP。
3. `download.json` 随 APK 和更新索引分发，位于 ZIP 之外。签名覆盖上述版本和 ABI、`layers.json` 摘要、整包文件名、下载 URL、大小和 SHA-256。

客户端用 `updateSigningKeys` 取得应用签名公钥，并通过 `verifiedUpdatePayload` 验证两份 `SHA256withRSA` 签名。客户端核对两份清单中的发行版本、ZIP 文件名和对应版本的下载地址。离线导入也校验完整 ZIP 和每个条目。

## Linux v2 独立更新

制包脚本在 `--out` 目录中额外生成 `linux-v2.json`，默认位置为 `T:\out\dependencies\linux-v2.json`。索引是最大 96 KiB 的紧凑 JSON 对象，仅含 `manifest.json`、`manifest.json.sig`、`layers.json` 和 `download.json` 四个键。各值为本次制包对应文件原始字节的标准 Base64，保留已有签名，外层不再签名。默认 `--release 4.0.0` 保持已有 ZIP 和 APK 内四份资源的字节不变。

`--version v2` 指定依赖格式。`--release` 指定独立于 APK 的三段数字版本，从 `4.0.0` 起，每段最多六位且无前导零。不同发行沿用同一 ZIP 名，已有同名 ZIP 内容不同时制包会停止。重制新版本时沿用前文签名环境，并分别指定新的 `--out` 和 `--engine-out`，避免覆盖 APK 的内嵌基线。例如制作 `4.0.1` 时运行以下命令。

```powershell
$release = '4.0.1'
& 'T:\python\python.exe' -B 'R:\tools\package-linux-dependencies.py' `
    --abi arm64-v8a --version v2 --release $release --runtime T:/out/runtime-packages `
    --python T:/out/python-v2 --engine-out "T:/out/linux-v2/$release/engine" `
    --out "T:/out/linux-v2/$release/dependencies"
```

制包只写本地文件。首次 `4.0.0` 及以后每个配套发行均按以下顺序同步到 `yan450863-ui/SugarDot`。

1. 将 `DSH-Linux-Dependencies-v2-arm64-v8a.zip` 上传到 `v{RELEASE}` 发行，确认签名清单中的 `https://github.com/yan450863-ui/SugarDot/releases/download/v{RELEASE}/DSH-Linux-Dependencies-v2-arm64-v8a.zip` 可下载且摘要一致。
2. 在固定标签 `linux-v2` 的 Release 中上传或替换同批生成的 `linux-v2.json`。Release 正文写明「SugarDot Linux v2 独立更新索引。此附件随配套发行更新，指向对应版本的 Linux v2 依赖包。」
3. 回读 `https://github.com/yan450863-ui/SugarDot/releases/download/linux-v2/linux-v2.json`，与本地索引逐字节比对。

## 增强模块与本地导入

「设置 → 增强模块」管理内置的联网搜索和可选的 Linux v2、编程工具。联网搜索无需另装。可选模块提供开关、「安装」和「卸载」，安装后「安装」变为「更新」。关闭开关即可暂时停用。

页面共用一个「导入」入口，识别以下配套 ZIP。请先核对来源、版本和 ABI，保留原包及校验信息。

| 模块 | 手工导入文件 | 适用范围 |
| --- | --- | --- |
| Linux v2 | `DSH-Linux-Dependencies-v2-arm64-v8a.zip` | ARM64，依赖格式 v2，按签名清单校验 |
| 编程工具 V1 | `SugarDot-Android-Java-1.zip` | ARM64 Linux v2，Java 8、目标 API 34、无外部依赖的调试包 |
| 编程工具 V2 | `SugarDot-Android-2.zip` | ARM64 Linux v2，保留 Java 工具，增加 Kotlin 2.4.10、Gradle 9.8.2 和 Android SDK |

### 手机编程工具

在「设置 → 增强模块」启用 Linux v2，再点编程工具的「安装」，建议预留 3 GB。发布页的 `android-kit-v2.json` 是下载清单，不能导入。公开附件中的 Linux ZIP 只安装 Linux。已有对应编程工具完整 ZIP 的用户可直接导入，应用按内容校验，文件名可以改为中文。

在线安装 V2 前须由用户同意 SDK 条款。安装程序从 Google SDK、Gradle、Debian 和 GitHub 下载约 488 MB 的组件，校验通过后安装。此下载量不代表导入 ZIP 的大小。已安装匹配的 V2 无需重下。V1 与 V2 分目录保留，V2 位于 `/opt/sugar-android-2`。

用 `linux_exec` 运行 `sugarapp doctor`，按 `modules` 中的状态、命令、`kotlin` 和 `gradle` 判断能力。先核对项目所需的 Gradle、插件及 SDK 版本。运行构建脚本需授权，默认离线，仅在获准联网后使用 `--online`。缺少依赖时保留工程、锁文件和缓存，报告缺少的组件。

`sugarapp release slug 1.0.0` 只生成已对齐的未签名 APK。由用户在「增强模块 → 编程工具」内打开签名操作，手动选择 APK 和自己的证书。私钥、密钥库和密码不得交给模型。更新已有应用时核对证书 SHA-256，不一致就停止。

### Linux v2 安装、卸载与旧环境

Linux v2 可在线安装或从上述入口手工导入。缓存位于 `files/linux-v2/packages`，运行目录为 `files/linux-v2/runtime`。安装前重新校验缓存，在暂存目录解开两层并执行 Bash、Python、Node.js、Git 自检，90 秒超时。两层文件合计 453,205,182 字节，安装检查另留 128 MiB，修复时旧目录仍占空间。

- 状态查询只读。环境损坏时先保存个人文件，再由用户确认更新或重新导入匹配的包。自检通过才切换目录，切换失败时尝试恢复旧目录。修复会替换运行目录。
- 「卸载」需用户确认。Linux 工具仍在运行时，管理层拒绝本次操作。工具空闲时，`LinuxRuntimeInstaller.remove(context)` 持有 `.install-lock`，不跟随符号链接，只清理 v2 运行目录、包缓存及其暂存和备份，保留锁文件。管理层另行清理 `cache/linux-v2-download`。原生引擎、会话和工作区保留。
- Linux v1 已停用，Linux v2 不接受旧安装包，也不自动迁移或删除旧系统。如需清理，请先把旧根文件系统导出为 `SugarDot-Linux-v1.zip`。确认文件已保存后再清理旧环境。导出包用于保存旧文件，无法作为 v2 安装包导入。

## 构建记录与复核

共享入口通过 `.gradle/linux-build.lock` 串行构建。若交付前 Git 基线或源码摘要改变，脚本停止交付。`.build.json` 保存源码与差异摘要、包名、版本、ABI、构建类型、`engineRuntime=android-node24-v1`、引擎、画布、Magpie、依赖包及 APK 摘要。`android-node24-v1` 是原生引擎兼容标识，与已停用的 Linux v1 依赖包分开计版。

Release 交付前由 `apksigner` 复核证书，脚本核对 APK 中的 `libmagpie.so`、引擎 ZIP、校验标记及画布代码。单独复查可将 `$apk` 指向被测 APK，缺少配套构建记录时省略 `--build-record`。

```powershell
& 'T:\python\python.exe' -B 'R:\tools\verify-canvas-bundle.py' `
    --apk $apk --source-root 'R:\' --build-record ([IO.Path]::ChangeExtension($apk, '.build.json'))
Get-FileHash -Algorithm SHA256 -LiteralPath 'T:\out\dependencies\DSH-Linux-Dependencies-v2-arm64-v8a.zip'
& 'T:\python\python.exe' -B 'R:\tools\test_linux_v2.py'
```

`LinuxV2Test` 覆盖导入、修复、目录切换和卸载。真实签名包测试读取 `LINUX_V2_OUT` 与 `LINUX_V2_CERT`（Base64 编码的 DER 公钥证书），真实 Python tar 测试读取 `LINUX_V2_PYTHON_TAR` 指向的未压缩 tar。缺少对应输入时这两项会跳过。设备上的 PRoot 启动和在线下载需要另行验收。组件来源和许可见 [THIRD_PARTY-LINUX.md](THIRD_PARTY-LINUX.md)。
