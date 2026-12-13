package io.github.jackwener.dsh.service

enum class TeachingPhase { Idle, Waiting, Recording, Paused, Review }

data class TeachingState(
    val phase: TeachingPhase = TeachingPhase.Idle,
    val packageName: String = "",
    val stepCount: Int = 0,
    val steps: List<String> = emptyList(),
    val message: String = "",
    val missedAfter: Map<Int, Int> = emptyMap(),
) {
    val active: Boolean get() = phase == TeachingPhase.Waiting || phase == TeachingPhase.Recording || phase == TeachingPhase.Paused
    val missedCount: Int get() = missedAfter.values.sum()

    internal fun selectedSteps(omitted: Set<Int>, acceptMissing: Boolean = false): List<String>? {
        if (phase != TeachingPhase.Review || stepCount != steps.size || (missedAfter.isNotEmpty() && !acceptMissing)) return null
        return steps.filterIndexed { index, _ -> index !in omitted }.takeIf { it.isNotEmpty() }
    }
}

object TeachingSteps {
    private val entries = listOf(
        "首页", "主页", "我的", "个人中心", "发现", "推荐", "分类", "全部", "更多", "菜单", "搜索",
        "设置", "通用", "外观", "主题", "显示", "字体", "语言", "通知", "帮助", "关于", "返回",
        "收藏", "我的收藏", "历史记录", "浏览记录", "最近使用", "下载", "下载管理", "文件", "相册",
        "订单", "我的订单", "全部订单", "详情", "列表", "目录", "筛选", "排序", "书签", "工具",
        "排行榜", "榜单", "销量", "销量排行", "销量榜", "热榜", "月榜", "年榜",
        "订单详情", "发票", "我的发票", "发票管理", "开票记录", "发票详情",
    ).associateWith { "点击「$it」" }

    fun isSafe(step: String): Boolean = step in entries.values

    internal fun click(text: CharSequence?, description: CharSequence?): String? {
        val label = if (text.isNullOrEmpty()) description else text
        if (label.isNullOrEmpty() || label.length > 6) return null
        if (!description.isNullOrEmpty() && !label.contentEquals(description)) return null
        return entries.entries.firstOrNull { it.key.contentEquals(label) }?.value
    }
}

internal class TeachingSession {
    var state = TeachingState()
        private set
    private val clicks = mutableListOf<String>()
    private var startedAt = 0L
    private var acceptAfter = 0L
    private var targetWindow: Int? = null
    private var lostFocusAt: Long? = null

    fun start(packageName: String, consent: Boolean, now: Long): String? {
        if (!consent) return "请先同意本次示范"
        if (state.phase != TeachingPhase.Idle) return "请先结束或放弃上次示范"
        if (packageName.isBlank()) return "请先选择一个应用"
        startedAt = now
        state = TeachingState(TeachingPhase.Waiting, packageName, message = "请在 20 秒内手动切换到所选应用")
        return null
    }

    fun checkTime(now: Long) {
        if (!state.active) return
        val elapsed = now - startedAt
        if (state.phase == TeachingPhase.Waiting && elapsed >= 20_000L) cancel("未进入所选应用，示范已取消")
        else if (elapsed >= 90_000L) cancel("示范超时，已清空本次记录")
        else if (lostFocusAt?.let { now - it >= 500L } == true) leave()
    }

    fun windowChanged(window: Int, focused: Int?, owner: CharSequence?, now: Long) {
        checkTime(now)
        if (!state.active) return
        when {
            window >= 0 && window == focused && state.packageName.contentEquals(owner) -> {
                targetWindow = window
                lostFocusAt = null
                if (state.phase == TeachingPhase.Waiting) record(now)
            }
            targetWindow == null -> return
            window == focused && !owner.isNullOrEmpty() -> leave()
            else -> checkFocus(focused, now)
        }
    }

    fun checkFocus(focused: Int?, now: Long) {
        checkTime(now)
        if (!state.active || targetWindow == null) return
        lostFocusAt = if (focused == targetWindow) null else lostFocusAt ?: now
    }

    private fun leave() = stop("已离开所选应用，请核对示范步骤")

    fun inTarget(focused: Int?) = targetWindow != null && lostFocusAt == null && focused == targetWindow

    fun pause() {
        if (state.phase == TeachingPhase.Recording) state = state.copy(phase = TeachingPhase.Paused, message = "示范已暂停")
    }

    fun resume(inTarget: Boolean, now: Long) {
        checkTime(now)
        if (state.phase != TeachingPhase.Paused) return
        if (inTarget) record(now) else leave()
    }

    private fun record(now: Long) {
        acceptAfter = now
        state = state.copy(phase = TeachingPhase.Recording, message = "正在记录点击入口")
    }

    fun click(packageName: CharSequence?, eventTime: Long, now: Long, readStep: () -> String?) {
        checkTime(now)
        if (state.phase != TeachingPhase.Recording || targetWindow == null || lostFocusAt != null ||
            !state.packageName.contentEquals(packageName)) return
        if (eventTime <= acceptAfter || eventTime > now) return
        acceptAfter = eventTime
        val step = readStep()?.takeIf(TeachingSteps::isSafe)
        if (step == null) {
            val count = (state.missedAfter[clicks.size] ?: 0) + 1
            state = state.copy(missedAfter = state.missedAfter + (clicks.size to count))
            return
        }
        clicks += step
        if (clicks.size >= 12) stop("已记录 12 步，请核对示范步骤")
        else state = state.copy(stepCount = clicks.size)
    }

    fun stop(message: String = "示范已停止，请核对示范步骤") {
        if (!state.active) return
        val missed = state.missedCount
        if (clicks.isEmpty()) {
            return cancel(if (missed > 0) "$missed 次点击均未识别，没有可保存的步骤。请重新示范。" else "未记录到可用的点击入口")
        }
        val review = if (missed > 0) "$message。有 $missed 次点击未识别，路线可能不完整。" else message
        state = state.copy(phase = TeachingPhase.Review, stepCount = clicks.size, steps = clicks.toList(), message = review)
        clearCapture()
    }

    fun cancel(message: String = "") {
        clearCapture()
        state = TeachingState(message = message)
    }

    private fun clearCapture() {
        clicks.clear()
        targetWindow = null
        lostFocusAt = null
        startedAt = 0L
        acceptAfter = 0L
    }
}
