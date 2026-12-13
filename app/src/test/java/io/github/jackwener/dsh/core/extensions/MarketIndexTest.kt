package io.github.jackwener.dsh.core.extensions

import io.github.jackwener.dsh.core.engine.RpcJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MarketIndexTest {
    private val url = "https://market.example/dsh/index.json"

    @Test fun `the historical index in the repository is a valid format 1 index`() {
        val file = listOf(File("../plugins/index.json"), File("plugins/index.json")).first { it.isFile }
        val doc = MarketIndex.parse(file.readText(), "https://cdn.jsdelivr.net/gh/jackwener/DSH-Android@main/plugins/index.json")
        assertEquals("DSH-Android 精选", doc.title.get("zh-CN"))
        assertTrue(doc.plugins.isNotEmpty())
        doc.plugins.forEach { p ->
            val v = p.installVersion
            assertTrue("${p.name} has an installable latest", v != null)
            assertTrue("${p.name} declares engines.dsh", v!!.engines["dsh"]!!.isNotBlank())
            assertEquals("npm", v.source?.type)
            assertEquals("${p.name}@${v.version}", MarketIndex.installSpec(p.name, v))
        }
    }

    private fun doc(plugins: String, metadata: String = "{}") = """{"format":1,"title":{"en":"M","zh":"市场"},"metadata":$metadata,"plugins":[$plugins]}"""
    private fun plugin(name: String = "dsh-x", extra: String = "", version: String = """{"version":"1.0.0","publishTimestamp":1,"source":{"type":"npm"},"engines":{"dsh":"*"}}""") =
        """{"name":"$name"$extra,"versions":[$version]}"""

    @Test fun `format 1 example parses with tags, metadata and resolved icons`() {
        val d = MarketIndex.parse(doc(
            plugin(extra = ""","title":{"en":"X","zh":"某"},"icon":"icons/x.svg","metadata":{"category":"c","labels":["l"],"sortKeys":{"downloads":3}},"dist-tags":{"latest":"1.0.0"}"""),
            """{"categories":{"c":{"title":"C"}},"labels":{"l":{"title":{"en":"L"}}},"sortKeys":{"downloads":{"title":"D","order":"desc"}}}"""), url)
        val p = d.plugins.single()
        assertEquals("某", p.title("zh"))
        assertEquals("X", p.title("fr"))
        assertEquals("https://market.example/dsh/icons/x.svg", p.icon)
        assertEquals("1.0.0", p.installVersion?.version)
        assertEquals(3.0, p.metadata.sortKeys["downloads"])
    }

    @Test fun `bundled DSH Desk page is immediately browseable with pinned install targets`() {
        val asset = sequenceOf(File("src/main/assets/market/dsh-desk.json"), File("app/src/main/assets/market/dsh-desk.json"))
            .first { it.isFile }
        val index = MarketIndex.parse(asset.readText(), MarketIndex.DEFAULT_URL)
        assertEquals("DSH Desk 插件目录", index.title.get("zh"))
        assertEquals(30, index.plugins.size)
        assertEquals(index.plugins.size, index.plugins.map { it.name }.toSet().size)
        index.plugins.forEach { entry ->
            val version = requireNotNull(entry.installVersion) { "${entry.name} has no install target" }
            assertEquals("git", version.source?.type)
            assertTrue(MarketIndex.installSpec(entry.name, version).matches(Regex("git\\+https://[^#]+#[a-f0-9]{40}(?:&path:/[^#]+)?")))
        }
    }

    @Test fun `streamed rows validate against metadata after the array and report late errors`() {
        val items = (0..125).joinToString(",") { number ->
            plugin("item-$number", extra = ""","metadata":{"category":"tools","keywords":["资料"],"labels":["recommended"]}""")
        }
        val document = """{"plugins":[$items],"title":"Desk","format":1,
            "metadata":{"categories":{"tools":{"title":"Tools"}},"labels":{"recommended":{"title":"推荐"}}}}"""
        val parsed = document.byteInputStream().use { MarketIndex.parse(it, url) }
        assertEquals(126, parsed.plugins.size)
        assertEquals("item-125", parsed.plugins.last().name)
        assertEquals(listOf("资料"), parsed.plugins.last().metadata.keywords)
        val duplicate = document.replace("item-125", "item-0")
        val error = assertThrows(MarketIndex.InvalidIndex::class.java) { MarketIndex.parse(duplicate, url) }
        assertEquals("$.plugins[125].name", error.path)
    }

    @Test fun `engine requirements are optional for an index version`() {
        val omitted = plugin("dsh-omitted", version = """{"version":"1.2.0","publishTimestamp":1,"source":{"type":"npm"}}""")
        val empty = plugin("dsh-empty", version = """{"version":"1.2.0","publishTimestamp":1,"source":{"type":"npm"},"engines":{}}""")
        val index = MarketIndex.parse(doc("$omitted,$empty"), url)
        assertEquals(listOf("dsh-omitted@1.2.0", "dsh-empty@1.2.0"), index.plugins.map { entry ->
            MarketIndex.installSpec(entry.name, requireNotNull(entry.installVersion))
        })
    }

    @Test fun `public indexes cannot supply internal install overrides or mark entries installed`() {
        val entry = MarketIndex.parse(doc(plugin(
            extra = ""","defaultVersion":"2.0.0-beta.1","installation":{"status":"installed"},"webOnly":{"services":["fake"],"labels":"fake"}""",
            version = """{"version":"1.2.0","publishTimestamp":2,"source":{"type":"npm"},"install":{"spec":"other-package"},"compatibility":{"compatible":false}},
                {"version":"2.0.0-beta.1","publishTimestamp":3,"source":{"type":"npm"}},
                {"version":"1.1.0","publishTimestamp":1,"source":{"type":"npm"}}""",
        )), url).plugins.single()

        assertEquals("dsh-x@1.2.0", MarketIndex.installSpec(entry.name, requireNotNull(entry.installVersion)))
        assertFalse(entry.installed)
        assertEquals(null, entry.webOnly)
        assertEquals(null, entry.installVersion?.compatibility)
    }

    @Test fun `reader rules reject the whole index with a path`() {
        fun bad(text: String, path: String) {
            val e = assertThrows(MarketIndex.InvalidIndex::class.java) { MarketIndex.parse(text, url) }
            assertTrue("${e.message} names $path", e.path.startsWith(path))
        }
        bad("""{"format":2,"title":"M","plugins":[]}""", "$.format")
        bad("""{"format":1,"plugins":[]}""", "$.title")
        bad("""{"format":1,"title":{"zh":"仅中文"},"plugins":[]}""", "$.title")
        bad(doc(plugin("Bad Name")), "$.plugins[0].name")
        bad(doc(plugin() + "," + plugin()), "$.plugins[1].name")
        bad(doc(plugin(extra = ""","dist-tags":{"latest":"9.9.9"}""")), "$.plugins[0].dist-tags")
        bad(doc(plugin(extra = ""","metadata":{"category":"nope"}""")), "$.plugins[0].metadata.category")
        bad(doc(plugin(version = """{"version":"1.0.0","publishTimestamp":1,"source":{"type":"npm"},"engines":{"dsh":""}}""")), "$.plugins[0].versions[0].engines.dsh")
        bad(doc(plugin(version = """{"version":"1.0.0","publishTimestamp":1,"source":{"type":"npm"},"engines":{"dsh":3}}""")), "$.plugins[0].versions[0].engines.dsh")
        bad(doc(plugin(version = """{"version":"latest","publishTimestamp":1,"source":{"type":"npm"},"engines":{"dsh":"*"}}""")), "$.plugins[0].versions[0].version")
        bad(doc(plugin(version = """{"version":"1.0.0","publishTimestamp":1,"source":{"type":"svn"},"engines":{"dsh":"*"}}""")), "$.plugins[0].versions[0].source.type")
        bad(doc(plugin(version = """{"version":"1.0.0","publishTimestamp":1,"source":{"type":"git","url":"https://github.com/o/r","commit":"abc"},"engines":{"dsh":"*"}}""")), "$.plugins[0].versions[0].source.commit")
        bad(doc(plugin(extra = ""","icon":"http://other.example/x.png"""")), "$.plugins[0].icon")
        bad(doc(plugin(), metadata = "[]"), "$.metadata")
    }

    @Test fun `git versions install by pinned commit`() {
        val v = MarketVersion("1.0.0", 1, MarketVersionSource("git", url = "https://github.com/o/r", commit = "3f9c2e1d8a4b6c0e7f1a2b3c4d5e6f708192a3b4", path = "packages/foo"))
        assertEquals("git+https://github.com/o/r.git#3f9c2e1d8a4b6c0e7f1a2b3c4d5e6f708192a3b4&path:/packages/foo", MarketIndex.installSpec("foo", v))
        assertEquals("x@2", MarketIndex.installSpec("foo", v.copy(install = MarketInstallTarget("x@2"))))
    }

    @Test fun `local search matches words and Chinese pieces`() {
        val hay = listOf("dsh-web-search", "fangchenghao", "免密钥的网页搜索与网页抓取")
        assertTrue(MarketIndex.matches("web search", hay))
        assertTrue(MarketIndex.matches("网页搜索", hay))
        assertTrue(MarketIndex.matches("搜索 网页", hay))
        assertTrue(MarketIndex.matches("网页抓取", hay))
        assertFalse(MarketIndex.matches("ollama", hay))
        assertTrue(MarketIndex.matches("  ", hay))
    }

    @Test fun `engine search results decode with listing fields`() {
        val r = RpcJson.decodeFromString(MarketSearchResult.serializer(), """
            {"url":"$url","title":"M","metadata":{},"fetchedAt":1,"total":1,"nextOffset":null,"entries":[
              {"name":"a","title":"A","dist-tags":{"latest":"1.0.0"},"defaultVersion":"1.0.0","installation":{"status":"update-available","installedVersion":"0.9.0"},
               "versions":[{"version":"1.0.0","publishTimestamp":1,"source":{"type":"npm"},"engines":{"dsh":">=0.3"},
                 "install":{"spec":"a@1.0.0"},"compatibility":{"compatible":false,"runtimeVersion":"0.2.1","requirements":{"engines.dsh":">=0.3"},"exempted":false}}]}]}
        """)
        val e = r.entries.single()
        assertTrue(e.installed)
        assertEquals(false, e.installVersion?.compatibility?.compatible)
        assertEquals("a@1.0.0", MarketIndex.installSpec(e.name, e.installVersion!!))
    }
}
