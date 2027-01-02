package io.github.jackwener.dsh.feature.settings

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.nav.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "zh-rCN")
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Suppress("DEPRECATION") @SQLiteMode(SQLiteMode.Mode.LEGACY)
class SettingsDestinationsTest {
    private val items get() = settingsDestinations(ApplicationProvider.getApplicationContext(), Settings(), true)
    private fun best(query: String) = items.maxBy { SettingTerms(it.title, it.path, it.aliases).score(SettingTerms.words(query)) }
    @Test fun storageManagementSearchOpensPageWithoutTakingAction() {
        for (query in listOf("归档对话", "删除对话")) {
            assertEquals(query, SectionRoute(SettingsSection.Storage, panel = "archived"), best(query).route)
        }
        for (query in listOf("软件大小", "自动清理")) {
            assertEquals(query, SectionRoute(SettingsSection.Storage), best(query).route)
        }
    }

    @Test fun browserAndAccountSearchOpenTheirOwnPages() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val data = context.getString(R.string.browser_site_data)
        val repo = context.getString(R.string.conn_repo)
        assertEquals(SectionRoute(SettingsSection.Keychain), best("本机钥匙串").route)
        assertEquals(SectionRoute(SettingsSection.Privacy, target = data), best(data).route)
        assertEquals(SectionRoute(SettingsSection.Keychain), best(repo).route)
        assertEquals(SectionRoute(SettingsSection.Keychain), best("GitHub 登录").route)
    }

    @Test fun deepLinksAndAliases() {
        assertEquals(SectionRoute(SettingsSection.AppUpdate), best("应用升级").route)
        assertEquals(SectionRoute(SettingsSection.FunctionModels, "Search"), best("联网搜索").route)
        assertEquals(NotifAppsRoute, best("通知黑名单").route)
        assertEquals(true, best("导出目录").externalFolder)
        assertEquals(false, best("内部文件夹").externalFolder)
        assertEquals(SectionRoute(SettingsSection.About, target = "生成诊断报告"), best("查看诊断报告").route)
        val voiceTitle = ApplicationProvider.getApplicationContext<Application>().getString(R.string.read_aloud_voice)
        assertEquals("系统音色", voiceTitle)
        for (query in listOf("tts", "朗读音色", "系统音色", "系统语音设置")) {
            assertEquals(SectionRoute(SettingsSection.VisualReplies, target = voiceTitle), best(query).route)
        }
        assertEquals("后台保活", (best("引擎常驻").route as SectionRoute).panel)
        assertEquals(SectionRoute(SettingsSection.Phone, target = "文件与剪贴板"), best("剪贴板").route)
        assertEquals("管理授权", (best("公开附件下载").route as SectionRoute).panel)
    }
    @Test fun diagnosticsSearchOnlyHighlightsTheGenerateRow() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val report = SectionRoute(SettingsSection.About, target = "生成诊断报告")
        val oldTitles = listOf("查看诊断报告", "复制诊断信息", "自检", "引擎日志")
        for (title in oldTitles) {
            assertEquals(report, best(title).route)
            assertEquals(report, aboutSearchRoute(context, title, null))
            assertEquals(report, aboutSearchRoute(context, null, title))
        }
        assertEquals(report, best("生成诊断报告").route)
        assertEquals(report, best("导出诊断报告").route)
        assertEquals(1, items.count { it.route == report })
        assertTrue(items.none { it.title in oldTitles || (it.route as? SectionRoute)?.section == "Maintenance" })
        assertEquals(SectionRoute(SettingsSection.NetworkDiagnosis), best("网络诊断").route)
        assertEquals(SectionRoute(SettingsSection.OptimizationFeedback), best("问题反馈").route)
    }
    @Test fun engineVersionAndRecoveryTargets() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val about = SettingsSection.About
        val version = SectionRoute(about, target = "引擎版本")
        assertEquals("v2.0", context.getString(R.string.engine_public_version))
        assertEquals(version, best("引擎版本").route)
        assertEquals(version, best("v2.0").route)
        assertEquals(version, aboutSearchRoute(context, "引擎版本", "智能体引擎"))
        assertEquals(SectionRoute(about, target = "重启", panel = "智能体引擎"), best("重启引擎").route)
        assertEquals(SectionRoute(about, target = "安全模式启动", panel = "智能体引擎"), best("安全模式启动").route)
        val keepAlive = SectionRoute(about, target = "引擎常驻", panel = "后台保活")
        assertEquals(keepAlive, best("引擎常驻").route)
        assertEquals(keepAlive, aboutSearchRoute(context, keepAlive.target, keepAlive.panel))
    }
    @Test fun phoneAccessTargets() {
        val phone = SettingsSection.Phone
        assertEquals(SectionRoute(phone, target = ApplicationProvider.getApplicationContext<Application>().getString(R.string.phone_screen_access)), best("基础能力").route)
        assertEquals(SectionRoute(phone, target = ApplicationProvider.getApplicationContext<Application>().getString(R.string.phone_screen_access)), best("高级能力").route)
        assertEquals(SectionRoute(phone, target = "通知"), best("通知").route)
        assertEquals(SectionRoute(phone, target = "通知使用权"), best("通知使用权").route)
        assertEquals(NotifAppsRoute, best("读取通知").route)
        assertEquals(SectionRoute(phone, target = "无障碍（屏幕操作）"), best("无障碍服务").route)
        assertEquals(SectionRoute(phone, target = "Shizuku"), best("Shizuku").route)
        assertEquals(SectionRoute(phone, target = ApplicationProvider.getApplicationContext<Application>().getString(R.string.adb_card_title)), best("无线调试").route)
        assertEquals(SectionRoute(phone, target = "在后台屏操作 App"), best("后台操作").route)
    }
    @Test fun actualChinesePinyin() {
        val result = pinyinTerms(listOf("系统音色", "朗读音色", "悬浮球"))
        assertEquals("xitongyinse xtys", result["系统音色"])
        assertEquals("langduyinse ldys", result["朗读音色"])
        assertEquals("xuanfuqiu xfq", result["悬浮球"])
    }
    @Test fun onlyRealDestinations() {
        assertTrue(items.size > 60)
        assertEquals(items.size,items.distinctBy { it.title to it.path }.size)
        val history = ApplicationProvider.getApplicationContext<Application>().getString(R.string.release_history_title)
        assertEquals(listOf(history), items.filter { it.route == null && it.externalFolder == null }.map { it.title })
        assertTrue(items.none { it.route != null && it.externalFolder != null })
        assertTrue(items.none { it.route == SectionRoute(SettingsSection.Backup) || it.route == SectionRoute(SettingsSection.ExportFolders) })
    }
    @Test fun retiredPluginPagesAreNotSearchDestinations() {
        val destinations = items
        assertTrue(destinations.none { it.route == MagpiePluginsRoute || it.route == IndexesRoute })
        assertTrue(destinations.none { it.title in setOf("Magpie 插件", "管理索引") })
        assertEquals(SectionRoute(SettingsSection.FunctionModels, "Search"), best("搜索源").route)
    }
}
