package io.github.jackwener.dsh.feature.settings

import android.content.Context
import android.icu.text.Transliterator
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.core.designsystem.*
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.core.provider.NATIVE_DEEPSEEK
import io.github.jackwener.dsh.nav.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class SearchDestination(
    val title: String, val path: String, val icon: Int, val aliases: String,
    val route: Route? = null, val externalFolder: Boolean? = null,
)

/** Only link to real controls. Never invoke a permission, download or state change from a search hit. */
internal fun settingsDestinations(context: Context, settings: Settings, zh: Boolean): List<SearchDestination> = buildList {
    fun text(id: Int) = context.getString(id)
    fun page(parent: SettingsSection, title: Int, route: Route, aliases: String = "") {
        add(SearchDestination(text(title), text(parent.label), parent.icon, aliases, route))
    }
    fun row(parent: SettingsSection, id: Int, aliases: String = "", panel: Int? = null, target: Int = id) {
        val sheet = panel?.let(::text)
        val path = listOfNotNull(text(parent.label), sheet?.takeIf { panel != id }).joinToString(" › ")
        add(SearchDestination(text(id), path, parent.icon, aliases,
            SectionRoute(parent, target = text(target), panel = sheet)))
    }
    val model = SettingsSection.Model
    page(model, R.string.deepseek_official_title, ProviderRoute(id = NATIVE_DEEPSEEK), "DeepSeek 深度求索 官方登录 OAuth")
    page(model, R.string.chatgpt_manage_accounts, ProviderRoute(id = CHATGPT_ACCOUNTS_ROUTE), "OpenAI ChatGPT 登录 账户")
    page(model, R.string.magpie_add_provider, SectionRoute(model, panel = "addProvider"), "API Key apikey 接口 地址 密钥 添加模型 供应商 服务商 渠道 自定义 中转站")
    page(model, R.string.settings_model_test, SectionRoute(SettingsSection.CapabilityChecks), "检测模型 检查模型连接 测试连接 连通性 验证 上下文预算")
    if (BuildConfig.HAS_MAGPIE) {
        row(model, R.string.magpie_refresh, "刷新模型 同步供应商")
    }
    val functions = SettingsSection.FunctionModels
    page(functions, R.string.search_settings_title, SectionRoute(functions, FunctionModelGroup.Search.name), "联网搜索 搜索源 内置整合搜索器 搜索条数")
    page(functions, R.string.subagent_model, SectionRoute(functions, FunctionModelGroup.Subagent.name), "子代理 子智能体 Magpie subagent")
    add(SearchDestination(text(R.string.search_settings_title), text(R.string.overview_install), R.drawable.dsw_search_outline, "网页搜索 图片搜索 公开配图 图源 联网查询 websearch", SectionRoute(SettingsSection.WebSearch)))
    page(functions, R.string.fr_image, SectionRoute(functions, FunctionModelGroup.Image.name), "绘画 生图模型 文生图 生图预览")
    page(functions, R.string.fr_video, SectionRoute(functions, FunctionModelGroup.Video.name), "视频 生成视频 文生视频")
    page(functions, R.string.fr_vision, SectionRoute(functions, FunctionModelGroup.Vision.name), "识图 看图 视觉")
    page(functions, R.string.settings_chat_model, SectionRoute(functions, FunctionModelGroup.Chat.name), "默认模型 聊天模型 对话模型 跟随上次")
    page(functions, R.string.function_compaction, SectionRoute(functions, FunctionModelGroup.Compress.name), "压缩模型 上下文压缩模型 摘要")
    page(functions, R.string.title_group, SectionRoute(functions, FunctionModelGroup.Title.name), "自动标题 标题生成 会话标题 标题模型 标题思考强度 推理等级")
    val storage = SettingsSection.Storage
    page(storage, R.string.storage_used, SectionRoute(storage), "软件大小 应用大小 数据占用 缓存明细 自动清理 清理缓存 图片预览缓存 cache")
    page(storage, R.string.storage_archived, SectionRoute(storage, panel = "archived"), "归档对话 删除对话 恢复对话 归档会话 删除会话 archive delete")
    val general = SettingsSection.General
    row(general, R.string.floating_ball, "悬浮球 悬浮按钮 浮窗 悬浮窗 浮球 小窗")
    row(general, R.string.ball_status_setting, "悬浮球状态", target = if (settings.floatingBall && android.provider.Settings.canDrawOverlays(context)) R.string.ball_status_setting else R.string.floating_ball)
    row(general, R.string.task_position, "灵动岛 任务岛 顶部胶囊 悬浮球", target = when {
        !settings.floatingBall || !android.provider.Settings.canDrawOverlays(context) -> R.string.floating_ball
        else -> R.string.task_position
    })
    row(general, R.string.default_assistant, "语音助手 系统助手 默认助手")
    row(general, R.string.allow_external_apps, "外部调用 第三方应用")
    row(SettingsSection.VisualReplies, R.string.read_aloud_voice, "声音 语音 播报 朗读声音 语音朗读 朗读音色 系统音色 系统语音设置 语音合成 文字转语音 tts")
    val privacy = SettingsSection.Privacy
    row(privacy, R.string.privacy_enabled, "隐私 脱敏开关 敏感信息")
    row(privacy, R.string.privacy_level, "保护强度 轻量 均衡 严格")
    if (BuildConfig.HAS_MAGPIE) row(privacy, R.string.privacy_image_toggle, "图片脱敏 截图 OCR 遮盖")
    row(privacy, R.string.privacy_credentials, "脱敏 密码 凭据")
    row(privacy, R.string.privacy_personal, "脱敏 手机号 身份证 邮箱")
    row(privacy, R.string.privacy_notice_title, "短信验证码 通知保护")
    row(privacy, R.string.privacy_scope_title, "脱敏规则", R.string.privacy_scope_title)
    row(privacy, R.string.privacy_browser_sharing, "跨对话 登录共享 隔离 browser sign-in")
    page(SettingsSection.Keychain, R.string.conn_repo, SectionRoute(SettingsSection.Keychain),
        "本机钥匙串 密码与密钥 GitHub 登录 仓库授权 发行版 CLI keychain")
    row(privacy, R.string.browser_site_data, "清理缓存 清除网站数据 cookie 浏览器数据 登录状态")
    row(privacy, R.string.privacy_stats_title, "脱敏次数 清空统计")
    val phone = SettingsSection.Phone
    PermissionCatalog.all.filter { it.available(context) }.forEach { item ->
        val title = item.title(zh)
        val extra = when (item.id) {
            "accessibility" -> "无障碍服务 自动点击 屏幕控制 辅助功能"
            "overlay" -> "浮窗权限"
            "battery" -> "后台耗电 省电 白名单"
            "notif_access" -> "通知权限 读取通知 通知监听"
            "location" -> "定位 GPS"
            else -> ""
        }
        add(SearchDestination(title, text(phone.label), phone.icon, "权限 ${item.titleEn} ${item.titleZh} ${item.why(zh)} $extra", SectionRoute(phone, target = title)))
    }
    phoneCapabilities.forEach { capability ->
        val aliases = capability.groups.joinToString(" ") { group ->
            val (label, description) = groupLabel(group)
            "${text(phoneGroupTitle(group))} ${text(label)} ${text(description)}"
        }
        val legacy = if (capability.screenControls) "SugarDive Dive 手机操控 手机操作 屏幕操作 屏幕控制 无障碍 后台屏 基础能力 高级能力 增强能力 工具开关" else ""
        row(phone, capability.title, "${text(capability.description)} $aliases $legacy")
    }
    page(phone, R.string.notification_apps, NotifAppsRoute, "通知读取范围 屏蔽通知 通知黑名单 通知过滤")
    add(SearchDestination("Shizuku", text(phone.label), phone.icon, "shell 授权", SectionRoute(phone, target = "Shizuku")))
    if (Build.VERSION.SDK_INT >= 30) row(phone, R.string.adb_card_title, "无线调试 配对码 本地ADB")
    row(phone, R.string.agent_screen_setting, "虚拟屏 后台屏幕 后台操作")
    val multi = SettingsSection.MultiApp
    row(multi, R.string.multi_app_enable, "简浏览器 简应用 配套应用 联动 检查连接")
    row(multi, R.string.browser_engine, "简浏览器 Gecko 内置轻量 WebView")
    for ((title, aliases) in listOf("允许简应用调用默认模型" to "模型共享 选区", "公开附件下载" to "授权下载 文件下载")) {
        add(SearchDestination(title, text(multi.label) + " › 管理授权", multi.icon, aliases, SectionRoute(multi, target = title, panel = "管理授权")))
    }
    val folders = SettingsSection.ChatFolders
    add(SearchDestination(text(R.string.agent_internal_tab), text(folders.label), folders.icon, "工作目录 默认目录 内部存储", externalFolder = false))
    add(SearchDestination(text(R.string.agent_external_tab), text(folders.label), folders.icon, "导出目录 文件保存位置 外部存储 下载目录", externalFolder = true))
    val about = SettingsSection.About
    fun aboutPage(section: SettingsSection, synonyms: String) = page(about, section.label, SectionRoute(section), synonyms)
    row(about, R.string.engine_version, "引擎版本号 当前版本 ${text(R.string.engine_public_version)}")
    row(about, R.string.diag_generate, legacyDiagnosticTitles(context).joinToString(" ") +
        " 导出诊断报告 运行检查 故障排查 健康检查 运行日志 错误日志 崩溃记录 异常退出 log diagnostics")
    aboutPage(SettingsSection.GettingStarted, "入门 使用指南 帮助 教程 新手教程")
    add(SearchDestination(text(R.string.release_history_title), text(about.label), R.drawable.dsw_flat_list_outline,
        "更新日志 版本记录 历史版本 版本历史 changelog"))
    aboutPage(SettingsSection.NetworkDiagnosis, "网络检测 网络测试 网络连接 代理")
    aboutPage(SettingsSection.OptimizationFeedback, "提交反馈 问题反馈 建议 bug")
    aboutPage(SettingsSection.AppUpdate, "版本升级 软件更新 应用升级")
    row(SettingsSection.AppUpdate, R.string.upd_check, "检查新版本 检查应用更新")
    row(SettingsSection.AppUpdate, R.string.upd_auto, "自动检查更新 自动更新 更新通知")
    row(SettingsSection.AppUpdate, R.string.upd_patch_reminder, "补丁提醒 增量更新")
    row(SettingsSection.AppUpdate, R.string.upd_local_title, "本地安装 手动更新 apk 离线更新")
    row(about, R.string.engine, "引擎维护 引擎状态 Node", R.string.engine)
    row(about, R.string.restart_engine, "重启引擎 重启服务", R.string.engine)
    row(about, R.string.ext_safe_mode_start, "禁用扩展 安全启动", R.string.engine)
    row(about, R.string.engine_jitless, "JIT 兼容模式 闪退", R.string.engine)
    row(about, R.string.set_engine_options, "Node 参数 内存限制", R.string.engine)
    row(about, R.string.keep_alive, "后台运行 省电策略 锁屏运行", R.string.keep_alive)
    row(about, R.string.engine_keep_alive, "保持运行 常驻后台", R.string.keep_alive)
    row(about, R.string.auto_start_app, "开机启动 允许应用自启动 自启动", R.string.keep_alive)
    row(about, R.string.about_disclaimer_title, "免责声明", R.string.about_disclaimer_title)
}

private data class ResultRow(val title: String, val path: String, val keywords: String, val render: @Composable () -> Unit)

// Android ICU is available from API 29. Build once off the UI thread and keep Chinese matching
// available immediately, including on devices with incomplete transliteration data.
internal fun pinyinTerms(labels: List<String>): Map<String, String> = runCatching {
    val converter = Transliterator.getInstance("Han-Latin; NFD; [:Nonspacing Mark:] Remove; NFC; Lower")
    labels.associateWith { label ->
        val parts = converter.transliterate(label).split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
        parts.joinToString("") + " " + parts.joinToString("") { it.take(1) }
    }
}.getOrDefault(emptyMap())

@Composable
internal fun SettingsResults(
    query: String, groups: List<Pair<Int, List<SettingsIndexEntry>>>, settings: Settings,
    open: (Route) -> Unit, showHistory: () -> Unit, folder: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val zh = isZh()
    val focus = LocalFocusManager.current
    val nested = remember(configuration, settings.autoTitle, settings.floatingBall, settings.ballStatus) {
        settingsDestinations(context, settings, zh)
    }
    val extensions = stringResource(R.string.set_extensions)
    val rows = buildList {
        for ((label, entries) in groups) {
            val path = context.getString(label)
            for (item in entries) {
                val aliases = if (item.title == extensions) EXTENSION_SEARCH_ALIASES else null
                add(ResultRow(item.title, path, listOfNotNull(item.summary, item.keywords, aliases).joinToString(" "), item.content))
            }
        }
        for (item in nested) add(ResultRow(item.title, item.path, item.aliases) {
            SettingsRow(item.title, item.path, divider = false, leading = { SettingsRowIcon(item.icon) },
                onClick = {
                    focus.clearFocus()
                    when {
                        item.route != null -> open(item.route)
                        item.externalFolder != null -> folder(item.externalFolder)
                        else -> showHistory()
                    }
                }, trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 15.dp, tint = Dsh.colors.labelSecondary) })
        })
    }
    val labels = rows.map { it.title }
    val phonetic by produceState(emptyMap<String, String>(), labels) {
        value = withContext(Dispatchers.Default) { pinyinTerms(labels) }
    }
    val terms = remember(rows.map { Triple(it.title, it.path, it.keywords) }, phonetic) {
        rows.map { SettingTerms(it.title, it.path, it.keywords, phonetic[it.title].orEmpty()) }
    }
    val hits = remember(query, terms) {
        val words = SettingTerms.words(query)
        terms.indices.map { it to terms[it].score(words) }.filter { it.second > 0 }.sortedByDescending { it.second }
    }
    Spacer(Modifier.height(8.dp))
    if (hits.isEmpty()) {
        EmptyNote(stringResource(R.string.settings_search_none))
        return
    }
    SettingsCard {
        hits.forEachIndexed { index, (row, _) ->
            val result = rows[row]
            key(result.path, result.title) {
                if (index > 0) HDivider(Modifier.padding(start = 54.dp))
                result.render()
            }
        }
    }
}

private fun legacyDiagnosticTitles(context: Context) = listOf(
    R.string.sugar_diagnostics_report, R.string.diag_entry, R.string.doctor, R.string.engine_log,
).map { context.getString(it) }

internal fun aboutSearchRoute(context: Context, target: String?, panel: String?): SectionRoute {
    val about = SettingsSection.About
    if (target == null && panel == null) return SectionRoute(about)
    val previousTitles = legacyDiagnosticTitles(context)
    return when {
        target in previousTitles || panel in previousTitles -> SectionRoute(about, target = context.getString(R.string.diag_generate))
        target == context.getString(R.string.engine_version) -> SectionRoute(about, target = target)
        else -> SectionRoute(about, target = target, panel = panel)
    }
}
