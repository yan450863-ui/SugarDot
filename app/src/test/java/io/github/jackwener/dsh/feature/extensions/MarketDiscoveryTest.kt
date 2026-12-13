package io.github.jackwener.dsh.feature.extensions

import io.github.jackwener.dsh.core.extensions.LocalizedText
import io.github.jackwener.dsh.core.extensions.MarketEntry
import io.github.jackwener.dsh.core.extensions.MarketIndex
import io.github.jackwener.dsh.core.extensions.MarketIndexMetadata
import io.github.jackwener.dsh.core.extensions.MarketInstallTarget
import io.github.jackwener.dsh.core.extensions.MarketPluginMetadata
import io.github.jackwener.dsh.core.extensions.MarketRepository
import io.github.jackwener.dsh.core.extensions.MarketVersion
import io.github.jackwener.dsh.core.extensions.MarketVersionSource
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarketDiscoveryTest {
    /** Optional captured catalog, so normal test runs stay offline. */
    @Test fun `a full Desk download can be parsed searched and pinned without executing packages`() = runBlocking {
        val path = System.getenv("SUGARDOT_DESK_SAMPLE")
        org.junit.Assume.assumeTrue(!path.isNullOrBlank())
        val directory = File(requireNotNull(path)).inputStream().buffered().use { MarketIndex.parse(it, MarketIndex.DEFAULT_URL) }
        val discovery = MarketDiscovery(directory)
        val rows = discovery.search("", "全部", emptySet(), false)
        assertTrue(rows.size > MarketDiscovery.PAGE_SIZE)
        assertEquals(directory.plugins.size, rows.size)
        val supported = rows.count { io.github.jackwener.dsh.core.extensions.MarketInstall.blocked(it) == null }
        println("Desk snapshot: ${rows.size} entries, $supported valid pinned targets, ${directory.metadata.categories.size} categories")
        assertTrue(supported > 0)
        assertTrue(discovery.search("花叔设计", "全部", emptySet(), false).any { it.name == "huashu-design" })
        assertTrue(discovery.search("", "推荐", emptySet(), false).all(MarketDiscovery::isRecommended))
    }

    @Test fun `the offline seed supports the prototype names authors and feature keywords`() = runBlocking {
        val seed = sequenceOf(File("src/main/assets/market/dsh-desk.json"), File("app/src/main/assets/market/dsh-desk.json"))
            .first { it.isFile }
        val directory = seed.inputStream().use { MarketIndex.parse(it, MarketIndex.DEFAULT_URL) }
        val discovery = MarketDiscovery(directory)
        assertEquals(listOf("全部", "推荐", "工具", "技能包", "工作流", "模型"), discovery.availableCategories.take(6))
        assertEquals(14, directory.metadata.categories.size)
        assertTrue(directory.plugins.none { MarketDiscovery.isRecommended(it) })
        assertEquals("AI 学习搭档", MarketDiscovery.title(requireNotNull(discovery.entry("@yunmiao/studymate"))))
        assertEquals("@yunmiao/studymate", discovery.search("MIAOTOFU01　学习搭档", "工具", emptySet(), false).single().name)
        assertEquals("@xmanrui/dsh-im", discovery.search("微信 机器人", "通知", emptySet(), false).single().name)
        assertEquals("dsh-openwrite", discovery.search("LiPu-jpg 审稿", "全部", emptySet(), false).single().name)
        assertTrue(discovery.search("花叔设计", "工作流", emptySet(), false).isEmpty())
        assertTrue(discovery.search("花叔设计", "技能包", setOf("huashu-design"), false).isEmpty())
    }

    @Test fun `categories come from local mapping and labels cannot claim a recommendation`() = runBlocking {
        val plugin = MarketEntry(
            name = "@desk/abc", author = "Ava",
            title = LocalizedText(mapOf("zh" to "飞鸟笔记", "en" to "Bird Journal")),
            metadata = MarketPluginMetadata("tools", labels = listOf("recommended", "推荐"), keywords = listOf("Markdown")),
        )
        val other = MarketEntry(name = "zebra", metadata = MarketPluginMetadata("推荐"))
        val discovery = MarketDiscovery(MarketIndex.Document(LocalizedText.of("M"), null, MarketIndexMetadata(), listOf(other, plugin)))
        assertEquals(listOf(plugin), discovery.search("AVA 飞鸟 markdown journal", "工具", emptySet(), false))
        assertEquals(listOf(plugin), discovery.search("@DESK/ABC", "全部", emptySet(), false))
        assertEquals(listOf(other), discovery.search("", "其他", emptySet(), false))
        assertTrue(discovery.search("", "推荐", emptySet(), false).isEmpty())
        assertFalse(MarketDiscovery.isRecommended(plugin))
        assertFalse(MarketDiscovery.isRecommended(other))
    }

    @Test fun `only an exact reviewed install target and matching repository can qualify`() {
        val repository = "https://github.com/owner/repo"
        val commit = "a".repeat(40)
        val pin = MarketDiscovery.VerifiedRelease("@desk/abc", "1.2.3", repository, commit)
        val source = MarketVersionSource("git", url = repository, commit = commit)
        val target = MarketVersion(pin.version, source = source)
        val plugin = MarketEntry(pin.name, repository = MarketRepository(repository), versions = listOf(target), defaultVersion = target.version)
        assertTrue(pin.matches(plugin))
        assertFalse(MarketDiscovery.isRecommended(plugin))
        assertFalse(pin.matches(plugin.copy(name = "@other/abc")))
        assertFalse(pin.matches(plugin.copy(repository = null)))
        assertFalse(pin.matches(plugin.copy(repository = MarketRepository("$repository-fork"))))
        assertFalse(pin.matches(plugin.copy(repository = MarketRepository(repository, "other"))))
        assertFalse(pin.matches(plugin.copy(versions = listOf(target, target.copy(version = "1.2.4")), defaultVersion = "1.2.4")))
        assertFalse(pin.matches(plugin.copy(versions = listOf(target.copy(install = MarketInstallTarget("other"))))))
        for (alternative in listOf(
            source.copy(type = "npm"), source.copy(commit = "b".repeat(40)), source.copy(commit = null),
            source.copy(url = "$repository-fork"), source.copy(path = "plugins/other"),
        )) {
            assertFalse(pin.matches(plugin.copy(versions = listOf(target.copy(source = alternative)))))
        }
        val abbreviated = commit.take(8)
        val shortTarget = target.copy(source = source.copy(commit = abbreviated))
        assertFalse(pin.copy(commit = abbreviated).matches(plugin.copy(versions = listOf(shortTarget))))
    }
}
