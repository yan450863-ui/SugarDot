package io.github.jackwener.dsh.feature.extensions

import io.github.jackwener.dsh.core.extensions.MarketEntry
import io.github.jackwener.dsh.core.extensions.MarketIndex
import java.text.Collator
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class MarketDiscovery internal constructor(internal val document: MarketIndex.Document) {
    private class Row(val entry: MarketEntry) {
        val category = MarketDiscovery.category(entry)
        val title = MarketDiscovery.title(entry)
        val text = buildString {
            appendLine(title)
            appendLine(category)
            appendLine(entry.name)
            entry.author?.let { appendLine(it) }
            entry.repository?.let { appendLine(it.url) }
            entry.metadata.keywords.forEach { appendLine(it) }
            entry.title?.all?.forEach { if (it != title) appendLine(it) }
            entry.description?.all?.let { texts ->
                if (texts.size < 2) texts.forEach { appendLine(it) }
                else texts.distinct().forEach { appendLine(it) }
            }
            shortDescriptions[entry.name]?.let { appendLine(it) }
        }.lowercase()
    }

    private val entries = document.plugins.associateBy { it.name }
    private val rows = document.plugins.map(::Row)
    private val byName by lazy {
        val collator = Collator.getInstance(Locale.SIMPLIFIED_CHINESE).apply { strength = Collator.PRIMARY }
        rows.sortedWith { left, right -> collator.compare(left.title, right.title) }
    }
    internal val availableCategories = if (rows.any { it.category == OTHER }) categories + OTHER else categories

    internal fun entry(name: String): MarketEntry? = entries[name]

    internal suspend fun search(
        query: String,
        category: String,
        hidden: Set<String>,
        sortByName: Boolean,
    ): List<MarketEntry> {
        if (category == RECOMMENDED && verified.isEmpty()) return emptyList()
        if (query.isBlank() && category == ALL && hidden.isEmpty() && !sortByName) return document.plugins
        val matches = MarketIndex.matcher(query)
        val context = currentCoroutineContext()
        return buildList {
            for (row in if (sortByName) byName else rows) {
                context.ensureActive()
                if (category == RECOMMENDED) {
                    if (!isRecommended(row.entry)) continue
                } else if (category != ALL && row.category != category) continue
                if (row.entry.name !in hidden && matches(row.text)) add(row.entry)
            }
        }
    }

    internal data class VerifiedRelease(
        val name: String,
        val version: String,
        val repository: String,
        val commit: String,
        val path: String? = null,
    ) {
        fun matches(entry: MarketEntry): Boolean {
            if (entry.name != name || !repository.startsWith("https://") || !fullCommit.matches(commit)) return false
            val declared = entry.repository ?: return false
            val target = entry.installVersion ?: return false
            val source = target.source ?: return false
            return target.version == version && target.install == null && source.type == "git" &&
                declared.url == repository && source.url == repository && source.commit == commit &&
                source.path == path && (declared.directory == null || declared.directory == path)
        }
    }

    companion object {
        const val ALL = "全部"
        const val RECOMMENDED = "推荐"
        const val PAGE_SIZE = 60
        private const val OTHER = "其他"
        private val fullCommit = Regex("[a-f0-9]{40}")
        private val verified = emptyList<VerifiedRelease>()
        private val categoryNames = mapOf(
            "tools" to "工具", "skill" to "技能包", "workflow" to "工作流", "model" to "模型",
            "notify" to "通知", "ui" to "界面", "theme" to "主题", "client" to "客户端",
            "session" to "会话", "memory" to "记忆", "dev" to "开发", "market" to "插件管理",
            "resource" to "资源", "fun" to "娱乐",
        )
        val categories = listOf(ALL, RECOMMENDED) + categoryNames.values

        private val shortTitles = mapOf(
            "@yunmiao/studymate" to "AI 学习搭档",
            "huashu-design" to "花叔设计",
            "last30days-skill-cn" to "近 30 天热点",
            "dsh-openwrite" to "OpenWrite",
            "@xmanrui/dsh-im" to "多平台消息",
            "dsh-media-desk" to "自媒体工作台",
            "answer-me-with-html" to "用 HTML 回答",
            "dsh-guizang-design" to "归藏设计",
            "@ljwei-stak/dsh-model-route-bot" to "模型路由",
            "billion-context" to "长对话压缩",
            "brooks-lint" to "Brooks 代码审查",
            "dsh-windows-mcp" to "Windows 桌面自动化",
            "dsh-startup-screen" to "启动界面与动画",
        )
        private val shortDescriptions = mapOf(
            "@yunmiao/studymate" to "制定学习路线，边学边做项目",
            "huashu-design" to "生成网页、应用原型和宣传图",
            "last30days-skill-cn" to "追踪热点，生成带来源的报告",
            "dsh-openwrite" to "规划小说大纲、写作与审稿",
            "@xmanrui/dsh-im" to "接入微信、飞书和钉钉机器人",
            "dsh-media-desk" to "从灵感生成脚本、封面与分镜",
            "answer-me-with-html" to "把复杂问题整理成单页网页",
            "dsh-guizang-design" to "制作演示文稿和图文卡片",
            "@ljwei-stak/dsh-model-route-bot" to "按任务选择模型与机器人",
            "billion-context" to "为长时间对话压缩上下文",
            "brooks-lint" to "检查代码质量，整理修改建议",
            "dsh-windows-mcp" to "让智能助手操作桌面应用",
            "dsh-startup-screen" to "调整 DSH 的启动画面",
        )

        fun title(entry: MarketEntry): String = shortTitles[entry.name] ?: entry.title("zh-CN")
        fun description(entry: MarketEntry): String = shortDescriptions[entry.name] ?: entry.description?.get("zh-CN").orEmpty()
        fun category(entry: MarketEntry): String = categoryNames[entry.metadata.category] ?: OTHER
        fun isRecommended(entry: MarketEntry): Boolean = verified.any { it.matches(entry) }
    }
}
