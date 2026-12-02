# Linux 实验版第三方来源

最近核对日期为 2026-11-29。

## Android 安装代码

下列文件使用了 DSH Mobile 的文件操作、GNU tar 解包及签名验证实现，并调整为 DSH-Android 的包名、离线 APK 资源和安装目录。

- `app/src/main/java/io/github/jackwener/dsh/core/engine/TarExtractor.kt`
- `app/src/main/java/io/github/jackwener/dsh/core/engine/LinuxFsOps.kt`
- `app/src/main/java/io/github/jackwener/dsh/core/engine/LinuxRuntimeInstaller.kt`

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

## Debian、Node.js 和 PRoot 运行时

本版使用 [sorsama/dsh-mobile-runtime 2026.11.26-2](https://github.com/sorsama/dsh-mobile-runtime/releases/tag/2026.11.26-2) 发布的 `base` 镜像、PRoot 和加载器。原始资源由 `tools/fetch-linux-runtime.py` 下载并检查固定清单哈希及各资源的 SHA-256，Android 安装器还检查清单的 Ed25519 签名。

Debian 基础镜像通过独立依赖 ZIP 导入应用私有目录，APK 内保存可信清单、签名和原生启动组件。导入时逐项核对文件名称、数量、大小及 SHA-256，安装时再次核对镜像哈希。

| 项目 | 发布清单记录 |
|---|---|
| Debian | trixie，snapshot `20261110T000000Z` |
| Node.js | `24.22.3`，安装在 `/opt/node` |
| pnpm | `12.23.0` |
| PRoot | `termux/proot` 提交 `52d65a4dc140ca554d241a1438ddd4f6b00c9813`，版本 `5.1.107.102` |
| talloc | `2.5.0` |
| PRoot 许可证 | GPL-2.0-or-later |
| talloc 许可证 | LGPL-3.0-or-later，静态链接进 PRoot |
| PRoot 构建参数 | Android NDK `28.2.13676358`，API 26 |
| 清单 SHA-256 | `41444c9881b6d9deee935db40999da0d05d7c2adb3410b7a92e895cf3515a345` |

两个对应源码归档已保存至项目的 `toolchains/out/linux-runtime-sources/`。从本文件所在目录访问时，路径为 `../../toolchains/out/linux-runtime-sources/`。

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

## 离线 Python 软件包

Python 层由 `tools/build-python-layers.py` 根据 Debian trixie 的软件包索引生成，版本清单为 `python-2026-11-29-1`。每个 ABI 包含 15 个原始 `.deb` 文件，Python 主程序版本为 `3.13.5-2+deb13u5`，同时包含 `python3-venv` 及其离线 wheel 依赖。依赖 ZIP 的 `python-layers.json` 记录每个 `.deb` 的来源 URL、版本、架构、大小和 SHA-256。

该清单的固定 SHA-256 为 `244c2119ba36c969944a7881d2a52b2b600c1070ca985a147866b85889898174`。安装器先验证整个层，再验证各 `.deb`，按清单顺序使用 Debian 自身的 `dpkg` 离线安装与配置。各软件包携带的版权声明随安装保存在 `/usr/share/doc/<包名>/copyright`。Python 层未修改上游签名的 Debian 基础镜像归档。
