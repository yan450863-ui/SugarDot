package io.github.jackwener.dsh.feature.settings

import android.app.Application
import androidx.test.core.app.ApplicationProvider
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
    @Test fun deepLinksAndAliases() {
        assertEquals(SectionRoute(SettingsSection.EngineUpdate), best("引擎更新").route)
        assertEquals(SectionRoute(SettingsSection.EngineUpdate), best("引擎更心").route)
        assertEquals(SectionRoute(SettingsSection.FunctionModels, "Search"), best("联网搜索").route)
        assertEquals(NotifAppsRoute, best("通知黑名单").route)
        assertEquals(true, best("导出目录").externalFolder)
        assertEquals(false, best("内部文件夹").externalFolder)
        assertEquals("朗读音色", (best("tts").route as SectionRoute).target)
        assertEquals("后台保活", (best("引擎常驻").route as SectionRoute).panel)
        assertEquals("手机能力", (best("剪贴板").route as SectionRoute).panel)
        assertEquals("管理授权", (best("公开附件下载").route as SectionRoute).panel)
    }
    @Test fun actualChinesePinyin() {
        val result = pinyinTerms(listOf("朗读音色", "引擎更新", "悬浮球"))
        assertEquals("langduyinse ldys", result["朗读音色"])
        assertEquals("yinqinggengxin yqgx", result["引擎更新"])
        assertEquals("xuanfuqiu xfq", result["悬浮球"])
    }
    @Test fun onlyRealDestinations() {
        assertTrue(items.size > 60)
        assertEquals(items.size,items.distinctBy { it.title to it.path }.size)
        assertTrue(items.all { (it.route != null) xor (it.externalFolder != null) })
        assertTrue(items.none { it.route == SectionRoute(SettingsSection.Backup) || it.route == SectionRoute(SettingsSection.ExportFolders) })
    }
    @Test fun retiredPluginPagesAreNotSearchDestinations() {
        val destinations = items
        assertTrue(destinations.none { it.route == MagpiePluginsRoute || it.route == IndexesRoute })
        assertTrue(destinations.none { it.title in setOf("Magpie 插件", "管理索引") })
        assertEquals(SectionRoute(SettingsSection.FunctionModels, "Search"), best("搜索源").route)
    }
}
