package io.github.jackwener.dsh.core.capability

import kotlin.math.abs

/** Require both a live draft and its visible row. Message bubbles cannot authorize a send. */
internal object VisualChat {
    fun voice(lines: List<OcrLine>, width: Int, height: Int) = lines.singleOrNull {
        it.text.filterNot(Char::isWhitespace) in voiceLabels && it.x in width / 4..width * 3 / 4 && it.y > height / 2
    }

    fun keyboard(lines: List<OcrLine>, width: Int, height: Int): OcrLine? {
        val voice = voice(lines, width, height) ?: return null
        return lines.singleOrNull { it.text.filterNot(Char::isWhitespace) in setOf("键盘", "切换键盘") && it.x < voice.x && abs(it.y - voice.y) <= width / 22 }
    }

    fun composer(lines: List<OcrLine>, width: Int, height: Int): OcrLine? {
        val send = lines.singleOrNull { ScreenDecision.plainSend(it.text) && it.x > width * 3 / 4 && it.y > height / 2 } ?: return null
        return lines.singleOrNull { it.x in width / 5..width * 2 / 3 && abs(it.y - send.y) <= width / 22 &&
            ScreenDecision.takeover(it.text) == null }
    }

    fun check(lines: List<OcrLine>, width: Int, height: Int, x: Int, y: Int, body: String,
              app: String, request: String): DirectMessage.Issue? {
        val send = lines.singleOrNull { ScreenDecision.plainSend(it.text) && it.x > width * 3 / 4 && it.y > height / 3 }
            ?: return DirectMessage.Issue.BUTTON
        if (!send.bounds.contains(x, y)) return DirectMessage.Issue.BUTTON_POSITION
        val row = lines.filter { it !== send && abs(it.y - send.y) <= width / 22 && it.x < send.x && it.x >= width / 5 }
        val visible = row.singleOrNull()?.text ?: return DirectMessage.Issue.DRAFT
        // The blinking insertion caret is sometimes recognized as a trailing vertical stroke.
        // The full live editor value must independently equal the authorized text below.
        if (visible != body && !(visible.dropLast(1) == body && visible.lastOrNull() in listOf('|', '丨', '｜')))
            return DirectMessage.Issue.DRAFT
        val title = lines.singleOrNull { it.x in width / 12..width * 2 / 3 && it.y in height / 27..height / 8 && it.text !in setOf("返回", "Back") }
            ?: return DirectMessage.Issue.TITLE
        return DirectMessage.checkMessage(request, app, title.text, body)
    }
}
