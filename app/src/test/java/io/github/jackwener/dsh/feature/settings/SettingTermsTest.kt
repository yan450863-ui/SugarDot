package io.github.jackwener.dsh.feature.settings

import org.junit.Assert.*
import org.junit.Test

class SettingTermsTest {
    private val voice = SettingTerms("朗读音色", "唤起方式", "语音 播报 TTS", "langduyinse ldys")
    private fun score(text: String) = voice.score(SettingTerms.words(text))
    @Test fun directMatchesWin() {
        assertTrue(score("朗读音色") > score("朗读"))
        assertTrue(score("朗读") > score("语音"))
        assertTrue(score("语音") > score("朗色"))
    }
    @Test fun wordOrderAndPath() {
        assertTrue(score("音色   唤起") > 0)
        assertTrue(score("ＴＴＳ-唤起") > 0)
        assertEquals(0, score("音色 手机"))
        assertEquals(0, score("！"))
    }
    @Test fun fuzzy() {
        for (q in listOf("朗音", "朗读色", "朗毒音色", "朗读色音", "朗读的音色", "LDYS", "langdu", "langduynse")) assertTrue(q, score(q) > 0)
        assertEquals(0, score("朗毒"))
        assertEquals(0, score("哈哈哈"))
    }
    @Test fun preserveNumberedAndEnglishNames() {
        assertTrue(SettingTerms("GitHub查看本项目", "关于", "3.1.16").score(SettingTerms.words("gitHub 3.1.16")) > 0)
    }
    @Test fun extensionSearchKeepsLocalManagementAndDsh() {
        val extensions = SettingTerms("扩展", "能力", "插件 技能 扩展市场 MCP skills $EXTENSION_SEARCH_ALIASES")
        for (query in listOf("DSH 市场", "DSH市场", "已安装", "插件管理", "旧版插件")) {
            assertTrue(query, extensions.score(SettingTerms.words(query)) > 0)
        }
        for (query in listOf("Magpie 插件", "Magpie 市场", "管理索引", "添加索引", "索引源")) {
            assertEquals(query, 0, extensions.score(SettingTerms.words(query)))
        }
    }
}
