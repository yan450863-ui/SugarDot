package io.github.jackwener.dsh.core.feedback

import java.net.URI
import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OptimizationDraftTest {
    @Test fun githubLinkPreservesUnicodeAndCannotAddQueryFields() {
        val draft = requireNotNull(OptimizationDraft.from(" 搜索 & 标签 ", "第一行\r\n# 建议 = 调整&labels=secret"))
        assertTrue(!draft.handoff().copyBody)
        val uri = URI(draft.handoff().url)
        assertEquals("https", uri.scheme)
        assertEquals("github.com", uri.host)
        assertEquals("/yan450863-ui/SugarDot/issues/new", uri.path)
        assertNull(uri.fragment)
        val params = uri.rawQuery.split('&').associate { pair ->
            val (key, value) = pair.split('=', limit = 2)
            key to URLDecoder.decode(value, Charsets.UTF_8.name())
        }
        assertEquals(mapOf("title" to "搜索 & 标签", "body" to "第一行\n# 建议 = 调整&labels=secret"), params)
    }

    @Test fun requiresConciseNonEmptyText() {
        assertNull(OptimizationDraft.from("   ", "Suggestion"))
        assertNull(OptimizationDraft.from("Title\nOther title", "Suggestion"))
        assertNull(OptimizationDraft.from("Improvement", "字".repeat(12001)))
        val limit = OptimizationDraft.from("优化", "字".repeat(12000))
        assertNotNull(limit)
        val saved = requireNotNull(limit)
        assertEquals(12000, saved.body.length)
        assertTrue(saved.handoff().copyBody)
        assertTrue(URI(saved.handoff().url).rawQuery.startsWith("title="))
        assertTrue(!saved.handoff().url.contains("&body="))
    }
}
