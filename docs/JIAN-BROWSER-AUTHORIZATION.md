# 简浏览器任务与权限

2026-12-08。SugarDot与简浏览器生态桥接配套修改，沿用现有 AIDL 顺序和三端固定签名。没有新增依赖。

默认新开后台任务标签，使用 Gecko 普通网站数据，沿用 Cookie 和站点存储。任务标识放在标签 ID，独立于数据容器。既有普通标签仍保留，任务页不进入会话快照；用户接管保留原页面。没有导出或复制 Cookie、密码和登录令牌。

需要特定已有标签时，用户首次选择目标。后续读取同一任务复用控制令牌，读取、滚动和成功点击续期；控制按 5 分钟空闲到期，一次性选页邀请仍为 60 秒。未活动、关页、引擎会话变化、跨站跳转、用户接管和撤销不会自动重新授权。同站跳转只保留标签授权，旧文档快照和点击目标失效，重新获取稳定页面后才能操作。

兼容能力新增 `browser.background.shared`、`browser.control.renewable`，不改变协议版本与方法事务序号。新SugarDot在旧浏览器缺少能力时明确提示更新，不静默退回隔离登录或一分钟控制。浏览器旧签名、关闭联通和权限拒绝仍按原流程处理。

## 权限检查

| 入口 | 本轮处理 |
|---|---|
| 默认权限 | 未单独设置的本机对话继续跟随实时默认值 |
| 当前对话 | 两种输入栏补齐“跟随默认”；单独设置仍独立保存 |
| 引擎 | 发送、恢复及运行时切换沿用原权限同步；实际模式加入模型上下文 |
| 普通工具审批 | 复用统一策略；Full 自动，Ask 确认，只读拒绝改动；已等候普通卡片随切换结算 |
| 简浏览器 | 首次选页后复用；点击目标解析后只在 Android 按当前模式审批一次 |
| 文件导出 | Full 直接导出到已经授权的目录；Ask 逐文件确认；目录未授权仍需系统授权 |
| 简下载器 | 已有授权的后台下载沿用 Full 自动流程，缺少对端授权仍走对端授权，不被普通卡片的自动结算替代 |
| 系统权限 | Full 不伪造 Android、Shizuku 或配套应用授权；等待后再执行时复查只读状态 |
| 短信/通知回复 | 保留单独确认 |
| 远程/规则/子会话 | 继承边界保留，不因浏览器修改新增自动化授权 |
| 硬拦截、取消和接管 | 保留拒绝；旧点击目标不重试；取消时释放尚未执行的点击 |

验证记录见项目 `验收资料/浏览器与权限修复-20261208/验收.md`。真实手机的登录兼容、跨站登录跳转及长期任务需要配套版本试用；合成策略检查不能代替真实账号登录验收。

## 后台视口与滚动回执（2026-12-11）

SugarDot 保留正文与操作目标的区别：`textScope=page` 表示正文是整篇过滤文本，`elementScope=viewport` 表示元素仅为可见安全链接/独立按钮（最多 24 个）。纯文本、表单与跨站链接不会因为正文可读而成为点击目标，滚动后的全文也不一定改变。

快照的 `targetState`、`status` 区分 `viewport_unavailable`、`document_not_ready` 和成功读取但无安全可见目标。前两者不生成可用点击 ID，不建议滚动或重开页面；同一授权页可以继续读取以等待恢复。若上次状态不可布局，滚动工具先重读原标签一次；仍不可布局时 `scroll.dispatched=false`，不下发滚动。传输超时/忙碌清空旧目标但保留授权，不自动重复可能已执行的滚动。

两端原 AIDL 方法与事务顺序保持。简浏览器新增能力 `browser.scroll.report`，通过 Bundle 追加有限且非负的 CSS 像素观测值：

| 回执 | 字段 |
| --- | --- |
| `getSnapshot` | `viewportWidth`、`viewportHeight`、`scrollX`、`scrollY`、`scrollMaxX`、`scrollMaxY` |
| `scroll` | `scrollState=moved/at_boundary/no_movement/viewport_unavailable/document_not_ready`；`beforeX`、`beforeY`、`afterX`、`afterY`、`maxX`、`maxY`、`viewportWidth`、`viewportHeight` |

SugarDot 对快照输出 `viewport={width,height}`、`scrollPosition={x,y,maxX,maxY}`。滚动输出 `scroll={state,verified,dispatched,requestedDeltaY,before,after,range,actualDeltaY}`，缺失观测不伪造为零。`moved` 需实测方向和位移一致；`at_boundary` 需无位移且位于该方向边界。老浏览器只回 `status=OK` 时为 `unverified`，不宣称滚动成功。边界、无位移和视口异常分别给出后续动作，避免诱发反复滚动。

本次仅修改源码，暂未出新包。简浏览器端负责实际 Gecko 渲染表面与位移核验，SugarDot 负责状态转换、保留授权和回执展示。相关单测只能验证协议与判断逻辑；实际后台视口、滚动和两端联调以配套设备验收为准。
