package io.github.jackwener.dsh.feature.conversation

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.github.jackwener.dsh.core.extensions.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [36])
class MarketCardTest {
    @Test fun pasteSendRestoreAndRemove() {
        val source = MarketVersionSource("git", url = "https://github.com/demo/tools", commit = "a".repeat(40), path = "plugins/demo")
        val version = MarketVersion("1.2.3", source = source, engines = mapOf("dsh" to ">=0.3.0"))
        val entry = MarketEntry("demo", versions = listOf(version), defaultVersion = version.version)
        val card = requireNotNull(MarketCard.from(entry, "示例", "0.2.2-rc.5"))
        val state = ComposerState()
        state.editorValue = TextFieldValue("帮我看", TextRange(2))
        state.changeInput(TextFieldValue("帮我" + card.text() + "看"))
        assertEquals("帮我看", state.text)
        assertEquals(TextRange(2), state.editorValue.selection)
        assertEquals(card.attachment(), state.components.single())
        val sent = state.outgoingText(RuntimeEnvironment.getApplication())
        assertEquals("帮我看" to listOf(card.attachment()), splitMarketCards(sent))
        state.clear()
        state.restoreMessage(sent)
        assertEquals(card, MarketCard.parse(state.components.single().body))
        state.removeComponent(state.components.single())
        assertEquals("帮我看", state.outgoingText(RuntimeEnvironment.getApplication()))
        state.clear()
        state.changeInput(TextFieldValue(card.text()))
        assertFalse(state.isEmpty)
        assertTrue(state.text.isEmpty())
    }

    @Test fun ordinaryPasteStaysText() {
        val state = ComposerState()
        val input = MarketCard.PREFIX + "plain text"
        state.changeInput(TextFieldValue(input))
        assertEquals(input, state.text)
        assertTrue(state.components.isEmpty())
    }
}
