# SugarDot 4.0 原生引擎与 Linux v2 第三方来源

2026-12-13 按 4.0.0（118）ARM64 构建输入、引擎包和 Linux v2 归档核对。SugarDot 基于 [jackwener/DSH-Android](https://github.com/jackwener/DSH-Android/tree/283a6eafeba171f744951c0d4f3182e47f8f197f)，项目与 SugarDot Memory 使用 Apache-2.0，详见 [LICENSE](../LICENSE) 和 [NOTICE](../NOTICE)。各第三方组件保留各自的许可与署名。构建命令、成品摘要及旧环境处理见 [BUILD-LINUX.md](BUILD-LINUX.md)。

## APK 内的原生引擎和模型服务

主引擎运行于 Android 的 `:engine` 进程。模型服务由 Android 直接启动。二者均可在未安装 Linux 扩展时使用。

[android-node.py](../tools/android-node.py) 从 [DSH-Android 原生组件发行版](https://github.com/jackwener/DSH-Android/releases/tag/native-node24.22.1-c5b68634a6) 读取 `native-node24.22.1-c5b68634a6.tar.gz`，本地缓存位于工具链 `downloads/`。归档 SHA-256 为 `0296ea617f56333bde16bf152806ac624605dd18142fb92b94f7f196723cde76`。脚本先校验归档，再按其中的 `SHA256SUMS` 核对下列七个 ARM64 文件。上游原生构建说明见 [native/README.md](../native/README.md)。

| APK 原生文件 | 来源与许可 |
|---|---|
| `libnode.so` | Android Node.js 24.22.1。Node.js 使用 MIT，所含 V8、OpenSSL 等组件的条款见 [Node.js 许可汇编](https://github.com/nodejs/node/blob/v24.22.1/LICENSE)。[原生构建脚本](../native/build.sh)记录源码包摘要与补丁。 |
| `libdshengine.so`、`libdshnode.so` | DSH-Android 的 [JNI 入口](../native/engine-jni/dshengine.cc)和 [Node 子进程启动器](../native/dshnode/main.cc)，参见项目 LICENSE、NOTICE。 |
| `libc++_shared.so` | 上游预编译包来自 NDK r29 的 libc++，见 [LLVM 许可及例外条款](https://github.com/llvm/llvm-project/blob/main/libcxx/LICENSE.TXT)。本地另用 NDK r28c 编译 Magpie 和 Linux 启动器。 |
| `libdsh_pty.so`、`libdsh_flock.so` | 分别来自 `node-pty` 1.2.0-beta.15（MIT）和 `@deepseek-ai/node-addon-system` 0.1.2（BSD-3-Clause）。引擎 ZIP 中对应 npm 包保留 `LICENSE`。 |
| `librg.so` | 由原生预编译包携带的 [ripgrep](https://github.com/BurntSushi/ripgrep/blob/master/COPYING)，可选 MIT 或 Unlicense。 |

[引擎制作脚本](../js/build-engine.sh) 按 [npm 锁文件](../js/engine/package-lock.json) 安装生产依赖、应用补丁并裁剪。`engine.zip` 中的 `@deepseek-ai/dsh` 0.2.2-rc.5 和 pnpm 11.28.9 均声明 MIT。随源码保留的 [@snnh/dsh-llm-service-lite 0.2.1](../js/packages/llm-service-lite/package.json) 使用 [MIT](../js/packages/llm-service-lite/LICENSE)。图片处理使用 sharp 0.35.5（Apache-2.0），`@img/sharp-wasm32` 同版本声明 `Apache-2.0 AND LGPL-3.0-or-later AND MIT`。具体条款见 ZIP 内各包的 `package.json` 和 `LICENSE`。

Magpie 基于 [yetone/magpie v0.1.5168 对应提交](https://github.com/yetone/magpie/tree/6479b22951e2e84e742492c3f7bc96c0e646ab39)。本项目从 [tangdian-magpie](../third_party/magpie/cmd/tangdian-magpie/) 编译 Android ARM64 可执行文件 `libmagpie.so`。APK 的 `assets/magpie/` 保留 [MIT 许可](../third_party/magpie/LICENSE)、[第三方声明](../third_party/magpie/THIRD_PARTY_NOTICES)和二进制摘要。APK 在 assets/magpie/licenses/ 附带 Qoder、YAML 和 JSON Schema 许可与 YAML 声明。本仓库仅维护 Android 网关、相关依赖与测试。上游桌面 GUI、TUI、CLI、插件注册表和官网静态站已移出。原来在 PRoot 内启动 Linux 版 Magpie 的方式已停用。

Magpie 插件使用 [Bun 1.4.2 官方 Android ARM64 发行版](https://github.com/oven-sh/bun/releases/tag/bun-v1.4.2)，版本与 [Magpie 的 BunVersion](../third_party/magpie/internal/plugin/bun.go) 一致。`android-node.py` 把 `bun-linux-aarch64-android.zip` 缓存为 `downloads/bun-v1.4.2-linux-aarch64-android.zip`，按[上游清单](https://github.com/oven-sh/bun/releases/download/bun-v1.4.2/SHASUMS256.txt)固定 SHA-256 `a1c7e2983f1bb65146beb256a4d72449f23042412bc2cf278aa6397ba27e0274`。原样提取的 `bun` 以 `libbun.so` 随 APK 安装，SHA-256 为 `f2970336bfccf36e4e8a408b25c627122f210e941672f184198c31f4dbd377a0`。Magpie 启动时通过 `MAGPIE_BUN` 获取原生库目录中的可执行文件绝对路径。Bun 本体使用 MIT，静态链接的 JavaScriptCore 和 WebKit 涉及 LGPL，详见[上游许可、源码与重新链接说明](https://github.com/oven-sh/bun/blob/bun-v1.4.2/LICENSE.md)。

## Android 安装代码

下列文件沿用或改编了 DSH Mobile 的文件操作、GNU tar 解包及上游签名验证实现。v2 将上游签名校验移至 `LinuxV2Manifest.kt`。

- `app/src/main/java/io/github/jackwener/dsh/core/engine/TarExtractor.kt`
- `app/src/main/java/io/github/jackwener/dsh/core/engine/LinuxFsOps.kt`
- `app/src/main/java/io/github/jackwener/dsh/core/engine/LinuxRuntimeInstaller.kt`
- `app/src/main/java/io/github/jackwener/dsh/core/engine/LinuxV2Manifest.kt`

Ed25519 验签使用 `net.i2p.crypto:eddsa:0.3.0`，许可为 [EdDSA-Java 的 CC0-1.0](https://github.com/str4d/ed25519-java/blob/master/LICENSE.txt)。

来源为 [sorsama/deepseek-harness-mobile v0.25.0](https://github.com/sorsama/deepseek-harness-mobile/tree/v0.25.0)，提交 `d387cc53b93923c2bb39bd903aa79992540c5f2d`。相关原文件位于 `app/src/main/java/com/labteto/dshmobile/runtime/`。该项目的 MIT 许可证正文如下。

```text
MIT License

Copyright (c) 2026 DSH Mobile contributors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Zstandard 解压库

Android 安装器使用 `com.github.luben:zstd-jni:1.5.7-12` 的 AAR。发布 POM 声明 BSD-2-Clause 许可证，以下正文来自该版本的 [LICENSE](https://github.com/luben/zstd-jni/blob/v1.5.7-12/LICENSE)。

```text
Copyright (c) 2015-present, Luben Karavelov/ All rights reserved.

BSD-2-Clause License https://opensource.org/license/bsd-2-clause

Redistribution and use in source and binary forms, with or without modification,
are permitted provided that the following conditions are met:

* Redistributions of source code must retain the above copyright notice, this
  list of conditions and the following disclaimer.

* Redistributions in binary form must reproduce the above copyright notice, this
  list of conditions and the following disclaimer in the documentation and/or
  other materials provided with the distribution.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR
ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
(INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON
ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
(INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
```

## SVG 预览库

会话文件预览使用 `com.caverock:androidsvg-aar:1.4`，在本机绘制经过清理的 SVG。来源为 [AndroidSVG](https://github.com/BigBadaboom/androidsvg)，[许可证为 Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)。依赖位于 APK 内。

## Linux v2 的 Debian 基础层和 PRoot

本版使用 [sorsama/dsh-mobile-runtime 2026.11.26-2](https://github.com/sorsama/dsh-mobile-runtime/releases/tag/2026.11.26-2) 发布的 `base` 镜像、PRoot 和加载器。原始资源由 `tools/fetch-linux-runtime.py` 下载并检查固定清单哈希及各资源的 SHA-256，Android 安装器还检查清单的 Ed25519 签名。

APK 携带 `libproot.so`、`libproot-loader.so` 和本项目从 [main.c](../native/linux-launcher/main.c) 编译的 `libdshlinux.so`。可选扩展 ZIP 保留上游 `manifest.json`、`manifest.json.sig` 与未修改的基础层，另含项目签名的 `layers.json` 和预展开 Python 层。APK 还保存绑定整包摘要的 `download.json`。上游 Ed25519 签名覆盖基础清单，SugarDot 的两份 RSA 签名分别覆盖层清单与下载信息。

| 项目 | 发布清单记录 |
|---|---|
| Debian | trixie，snapshot `20261110T000000Z` |
| Linux Node.js | `24.22.3`，安装在 `/opt/node`，MIT 及所含第三方条款见 `/opt/node/LICENSE` |
| Linux pnpm | `12.23.0`，`/opt/corepack/v1/pnpm/12.23.0/package.json` 声明 MIT |
| PRoot | `termux/proot` 提交 `52d65a4dc140ca554d241a1438ddd4f6b00c9813`，版本 `5.1.107.102` |
| talloc | `2.5.0` |
| PRoot 许可证 | GPL-2.0-or-later |
| talloc 许可证 | LGPL-3.0-or-later，静态链接进 PRoot |
| PRoot 构建参数 | Android NDK `28.2.13676358`，API 26 |
| 清单 SHA-256 | `41444c9881b6d9deee935db40999da0d05d7c2adb3410b7a92e895cf3515a345` |
| 上游签名文件 SHA-256 | `3c2611595f764fe978c67763d31ec9fc9bab5321d612839d8c292ba6e6671a7f` |

[fetch-linux-runtime.py](../tools/fetch-linux-runtime.py) 依据 `manifest.json` 中的 `proot.sources` 获取以下对应源码。已核对工具链 `out/linux-runtime-sources/` 内的两份本地归档。它们与用户导入的两层依赖 ZIP 分开保存。

| 对应源码归档 | SHA-256 |
|---|---|
| `proot-source-52d65a4dc140ca554d241a1438ddd4f6b00c9813.tar.gz` | `895867fce973f050e51f09b949f8a995ce62f4a28be119c791ff0fef3b2cf2b0` |
| `talloc-source-2.5.0.tar.gz` | `912afa237510ae542a7733998eb18a12bcda35ab6729c8e2ddb43e8d0ebab007` |

PRoot 的许可证正文位于源码归档的 `proot-52d65a4dc140ca554d241a1438ddd4f6b00c9813/COPYING`。talloc 的许可证正文位于 `talloc-2.5.0/LICENSE`。构建脚本位于运行时仓库的 `scripts/build-proot-android.sh`，发布清单同时记录了源码归档和二进制的哈希。Debian 各软件包的版权资料保存在镜像的 `/usr/share/doc/<包名>/copyright`，Node.js 发行包包含 `/opt/node/LICENSE`。

运行时仓库的构建脚本采用 MIT 许可证，已核对的提交为 `e5112e158954aea64ee542823bff1876f34abbd3`。其许可证正文如下。

```text
MIT License

Copyright (c) 2026 sorsama

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Linux v2 的 Python 预展开层

输入来自 Debian 13.8 trixie 的 `main/binary-arm64/Packages.xz`，发行清单日期为 2026-11-21。工具链 `out/python-layer-build/` 保留此前验签的 `InRelease`、`Packages-arm64.xz`、`arm64/*.deb` 及 `uris-arm64.txt`。可用索引的 `Filename` 字段在 [Debian 镜像](https://deb.debian.org/debian/) 定位原始包，历史源码可按包名和版本查阅 [Debian Snapshot](https://snapshot.debian.org/)。

[制层脚本](../tools/build-python-layers.py) 固定 `InRelease` 的 SHA-256 为 `bfacad4ca61899ce20d4a0d439f29339f66541561b67506364efb88e27dee870`，再核对索引与每个包的长度和 SHA-256。[选包列表](../tools/python-packages.json)中仅使用 ARM64 一组，兼收架构为 `all` 的包。`out/python-v2/python-layers.json` 在开发机记录包名、版本、架构、文件名、大小和摘要。

| Debian 输入包 | 版本 |
|---|---|
| `libpython3.13-minimal`、`python3.13-minimal`、`libpython3.13-stdlib`、`python3.13`、`python3.13-venv` | `3.13.5-2+deb13u5` |
| `python3-minimal`、`libpython3-stdlib`、`python3`、`python3-venv` | `3.13.5-1` |
| `readline-common`、`libreadline8t64` | `8.2-6` |
| `media-types`、`netbase` | 分别为 `13.0.0`、`6.5` |
| `python3-pip-whl`、`python3-setuptools-whl` | 分别为 `25.1.1+dfsg-1`、`78.1.1-0.1` |

开发机仅提取这 15 个 `.deb` 的 `data.tar.xz`。层内保留 `/usr/share/python-wheels/` 中的两个 wheel、12 份 `/usr/share/doc/<包名>/copyright` 和 3 个共享文档目录链接。Python 版权文件包含 PSF License Version 2 和其他组件条款。Readline 声明 GPL-3+，netbase 声明 GPL-2，pip 与 setuptools 的 Debian 版权文件分别列出所含组件的许可。通用许可证正文位于基础层 `/usr/share/common-licenses/`。

v2 ZIP 不携带原始 `.deb` 或构建侧 `python-layers.json`。手机按签名层清单解包，不执行 Debian 维护脚本，也不向基础层的 dpkg 数据库登记这 15 个包。旧 v1 根文件系统的导出归档仅用于保存个人文件。
