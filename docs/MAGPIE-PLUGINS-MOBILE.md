# Magpie 手机请求插件

SugarDot 内置 Magpie 支持本地请求插件：异步请求钩子（`magpie.hooks`）、同步中间件（`magpie.middleware` 或别名 `magpie.gateway`），也可同时声明两者。它们接入模型请求的代理链路，不属于 DSH 插件体系，也不进入 Magpie 桌面供应商插件注册表。

## 入口与包格式

- 一个 ZIP 在根目录或唯一一层外层目录内包含 `package.json`。压缩包不超过 8 MiB、512 项，解压后不超过 32 MiB，`package.json` 不超过 256 KiB。
- `package.json` 声明 npm 兼容的 `name` 和 `version`，以及 `magpie.hooks` 和/或 `magpie.middleware`（或 `magpie.gateway`）。`middleware` 优先于 `gateway`。
- `magpie.hooks` 支持 `.js`、`.mjs`、`.ts`、`.mts`、`.cjs`；中间件支持 `.js`、`.mjs`。入口文件必须是包内常规文件。
- 包内不能有任何名为 `index.js`、`index.mjs`、`index.cjs`、`index.ts`、`index.tsx` 的文件。入口文件可命名为 `hooks.ts`、`middleware.js` 等。
- 拒绝 `main`、`exports`、`provider`、`providers`、`pi`、`module`、`magpie.agent`、`magpie.provider`、`magpie.providers`、`magpie.privacyModels`、`magpie.main` 和内置保留包名，因此桌面供应商插件、Agent/Pi 插件不能作为本地请求插件安装。
- 不读取桌面配置网页和包管理脚本；安装前静态校验不执行包内代码，也不安装依赖。

## 运行时契约

### 钩子

在 Bun 中运行，导出异步函数：

- `onRequest(body, ctx)`：路由前执行。返回对象替换请求体，返回 `undefined` 保持原样。抛错、超时或改写 `model`、`stream`、工具声明、`tool_choice` 时回滚该钩子的改动，并视为失败。钩子不能拒绝请求或注册工具。
- `onResponse(reply, ctx)`：可选，尽力通知完成回复，不能改写客户端输出；流式请求合并副本后回调，`ctx.request` 为已接受的请求，`ctx.success` 表示是否完整成功。
- `onSignIn(event, ctx)`：可选，订阅账号需要重新登录或即将到期时通知。

`ctx` 含 `protocol`、`model`、`stream`、`path`、`origin`、`agent`、`caller`、`session`、`cwd`、`query`、`kind`、`options`、请求内共享 `state`、`signal`、`report`。`ctx.options.gatewayTimeoutMs` 可取 100–30000 毫秒（默认 1000）。钩子可读文件和联网，只启用可信代码。

### 中间件

同步执行，导出 `onRequest(body, ctx)`，可选 `events`、`onEvent`、`onProvider`、`onAccount`、`onResponse`。

- `onRequest` 返回对象替换请求体，可用 `ctx.reject(status, message)` 在选供应商前拒绝。`onProvider` 在每次尝试某个供应商前执行，返回 `null` 或 `ctx.reject` 不会拒绝已选路由。`onAccount` 返回 `{skip: true}` 可跳过订阅账号。`onEvent` 对 `events` 声明的 SSE 事件返回对象、或 `null` 丢弃、或 `undefined` 保留原样。
- 只支持相对路径导入，npm 依赖必须打包进文件。`sharp` 等原生模块和动态外部包导入不可用。
- 时限：`onRequest`、`onProvider`、`onAccount`、`onResponse` 各 250 ms，`onEvent` 50 ms。失败默认放行并计入错误统计。
- 仅客户端发往代理的请求经过中间件；标题、分类、搜索补全等内部调用不经过。

### 判断来源与身份

- `origin` 由宿主根据连接判定：`local`、`magpie-key`、`gateway-key` 或 `remote`。
- `agent` 是直接调用方，`caller` 是 `{agent, name, via}`，表示经中转链传来的原始客户端。User-Agent 预设不等于 `caller` 身份。
- 协议、模型和实际供应商是不同维度；`onProvider` 的 `ctx.provider` 表示本次尝试的供应商。

## 管理与配置

手机界面入口在「扩展」的 Magpie 本地插件区域。内部私有管理接口为 `/android/plugins/local`（GET 列表、`POST /inspect` 预览、`POST /install` 安装、`POST /manage` 管理）。每次安装写入新的私有目录，同名更新保留原选项和列表位置。

对话内工具约定（工具层封装上述能力）：

| 操作 | 调用 |
|---|---|
| 识别本地包 | `extension_query`：`action="inspect"`、`kind="plugin"`、`input`（本地 ZIP/TGZ/SKILL.md/.skill 路径，按返回的 `kind` 继续管理） |
| 列表 | `extension_query`：`kind="magpie"`、`action="list"` |
| 安装 | `extension_manage`：`kind="magpie"`、`action="install"`、`name`、`version`、`input`（ZIP 绝对路径） |
| 更新 | `extension_manage`：`kind="magpie"`、`action="update"`、`name`、`version`、`previousVersion`（来自列表）、`input` |
| 启停 / 移除 | `extension_manage`：`kind="magpie"`、`action="enable"` / `"disable"` / `"remove"`、`name` |

对话中的安装和更新经过一次授权后自动启用，完成后用 `extension_query kind=magpie action=list` 核对版本和 `enabled`。插件 JSON 选项由用户在已安装卡片上编辑（底层 `manage` 的 `action="configure"` 携带 `options` 对象），工具暂不修改配置。启停和配置修改对后续请求生效，无需重启网关。

## 适配与升级检查

用户发来桌面插件时，在对话工作区的副本上小改：改入口文件名避开 `index.*`、移除 `main`/`exports`/供应商字段、用纯 JS 依赖替换原生模块或桌面导入、把包内依赖打进单文件。无法小改的供应商插件或强依赖原生/桌面服务的包直接说明原因。修改后升级 `version` 再安装或更新，不覆盖原包。

升级 Magpie 或上游代码时核对：ZIP 限额与保留文件名规则、`onRequest` 保护字段回滚、中间件 250 ms 超时、相对导入与重载、同名更新保留 options、私有接口与 UI 展示一致。
