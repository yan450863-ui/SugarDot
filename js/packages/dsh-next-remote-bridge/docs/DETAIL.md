# SugarDot 局域网连接

## 功能

插件只在本机私有 IPv4 接口监听 SSH。SugarDot 使用保存在 DSH 凭据库中的随机密码连接，首次连接时核对主机指纹。插件不执行 SSH 客户端传入的命令。配对后可通过 DSH SDK 使用桌面端工具，仅与可信设备配对。

## 本地安装

DSH NEXT 通过 `link:` 引用源码时不会安装目录内的依赖。先在本目录运行 `pnpm install --prod --frozen-lockfile`，再在桌面端启用插件。使用 pnpm 11，跳过可选原生加速编译。DSH NEXT 提供 SDK、凭据和配置模块，本次适配 SDK 0.2.2-rc.5。

## 配置

按本机实际路径设置 `cordis.patch.yml` 的 `allowedRoot`，本项目使用 `D:\工作间\DSH-Android-Linux`。此设置限制握手目录和 SDK 切换目录，工具权限仍由桌面端控制。手机侧工作目录可留空。插件启动后会在当前用户临时目录写入 `sugardot-remote-bridge.pairing.json`。按该文件填写主机、端口、用户名、密码并核对指纹，关闭手机上的 API 密钥共享。文件含可重复使用的密码，请勿转发，保存后可删除。正常停用会清理此文件。若异常退出后文件残留，确认旧实例已停止后移除残留文件再启用。

## 连接限制

服务只绑定当前私有 IPv4 地址，使用 SSH 加密和密码认证。它随 DSH NEXT 进程运行。Windows 防火墙必须允许该私有网络的入站连接。远程会话使用 DSH NEXT 配置的模型、工具和权限，手机端不附带 API 密钥。
