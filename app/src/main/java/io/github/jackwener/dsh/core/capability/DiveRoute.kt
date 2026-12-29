package io.github.jackwener.dsh.core.capability

import io.github.jackwener.dsh.service.TeachingSteps
import kotlinx.serialization.json.JsonObject

/** Ephemeral observation from the accessibility tree. Never inferred from model-facing text. */
data class NavigationSample(
    val pkg: String, val display: Int, val window: Int, val label: String? = null, val arrived: Boolean = false,
    val stroke: JsonObject? = null,
)

/** Only reversible navigation can be combined. Never play back coordinates, arbitrary text or form actions. */
internal object DiveRoute {
    private val entries = setOf(
        "首页", "主页", "我的", "个人中心", "发现", "推荐", "分类", "菜单", "设置", "通用",
        "外观", "主题", "显示", "字体", "语言", "帮助", "关于", "我的收藏", "历史记录", "浏览记录",
        "最近使用", "下载管理", "文件", "相册", "订单", "我的订单", "全部订单", "目录", "书签", "工具",
        "排行榜", "榜单", "销量排行", "销量榜", "热榜", "月榜", "年榜", "我的发票", "发票管理", "开票记录",
    )

    fun labels(note: AppNotes.Note): List<String>? {
        if (note.kind != AppNotes.Kind.route || !note.approved || !note.enabled) return null
        val labels = if (note.teaching) note.steps.map { it.removeSurrounding("点击「", "」") }
            else note.text.substringAfter("」：").split(" → ")
        if (!note.teaching && (note.text != AppNotes.routeText(labels) || note.goal != labels.last())) return null
        return labels.takeIf { it.size in 2..3 && it.distinct().size == it.size && it.all(entries::contains) }
    }

    fun target(elements: List<UiElement>, label: String): Int? {
        if (label !in entries) return null
        val i = elements.indices.singleOrNull { elements[it].text == label || elements[it].desc == label } ?: return null
        val e = elements[i]
        if (e.system || e.editable || e.flags.any { it in setOf("checked", "unchecked", "disabled", "selected", "wheel") } ||
            TeachingSteps.click(e.text, e.desc) != "点击「$label」" || ScreenDecision.takeover(e.resId) != null) return null
        return i
    }

    /** A newly selected tab or new heading is evidence. A timer, toast or layout movement alone isn't. */
    fun arrived(before: Frame, after: Frame, label: String): Boolean {
        if (before.packageName == null || before.packageName != after.packageName || before.windowId == null ||
            before.windowId != after.windowId || before.systemUiChanged(after) || LimitNotice.find(before, after) != null) return false
        fun marker(e: UiElement) = !e.system && !e.editable && "disabled" !in e.flags &&
            (e.text == label || e.desc == label) && ("selected" in e.flags || "heading" in e.flags ||
                "click" !in e.flags && e.resId?.substringAfterLast('/') in setOf("toolbar_title", "action_bar_title", "page_title"))
        return before.elements.none(::marker) && after.elements.any(::marker)
    }

    fun verified(before: Frame, after: Frame, label: String, next: String?): Boolean {
        if (sample(before, after, 0, label) == null || SugarDive.samePage(before, after)) return false
        if (next == null) return arrived(before, after, label)
        if (target(after.elements, next) == null) return false
        return arrived(before, after, label) || before.elements.none { it.text == next || it.desc == next }
    }

    fun sample(before: Frame, after: Frame, display: Int, label: String?): NavigationSample? {
        val pkg = before.packageName ?: return null
        val window = before.windowId ?: return null
        if (pkg != after.packageName || window != after.windowId || before.systemUiChanged(after) ||
            LimitNotice.find(before, after) != null || after.readableCount == 0) return null
        return NavigationSample(pkg, display, window, label, label != null && arrived(before, after, label))
    }
}
