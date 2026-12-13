package io.github.jackwener.dsh.service

import io.github.jackwener.dsh.feature.conversation.ToolPresentation

/** Keep arguments, questions and screen contents out of the top-of-screen overlay. */
internal fun CapsuleStatus.islandLabel(title: (Int) -> String): String = when (this) {
    is CapsuleStatus.Working -> step?.let { "糖点 · ${title(ToolPresentation.info(it.name).title)}" } ?: "糖点 · 思考中"
    is CapsuleStatus.NeedsYou -> when (need) {
        CapsuleStatus.Need.Approval -> "糖点 · 等待确认"
        CapsuleStatus.Need.Permission -> "糖点 · 等待授权"
        CapsuleStatus.Need.Takeover -> "糖点 · 请接手操作"
        CapsuleStatus.Need.Question -> "糖点 · 等待回复"
    }
    is CapsuleStatus.Ended -> when (end) {
        CapsuleStatus.End.Done -> "糖点 · 已完成"
        CapsuleStatus.End.Stopped -> "糖点 · 已停止"
        CapsuleStatus.End.Failed -> "糖点 · 任务失败"
    }
}
