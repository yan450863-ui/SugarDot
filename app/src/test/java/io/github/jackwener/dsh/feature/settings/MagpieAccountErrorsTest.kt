package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.R
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class MagpieAccountErrorsTest {
    @Test fun `a directory denial is separate from chat and another account`() {
        val snapshot = JSONObject("""{"accountModelErrors":{"chatgpt-api":"auth","codex":"denied"}}""")
        assertEquals(R.string.chatgpt_models_denied, accountModelsError(snapshot, "codex"))
        assertEquals(R.string.chatgpt_models_auth, accountModelsError(snapshot, "chatgpt-api"))
        assertNull(accountModelsError(JSONObject("""{"accountModelErrors":{"chatgpt-api":"auth"}}"""), "codex"))
    }

    @Test fun `unknown upstream failures use a local message and success clears the issue`() {
        assertEquals(R.string.chatgpt_models_failed,
            accountModelsError(JSONObject("""{"accountModelErrors":{"codex":"unexpected-private-detail"}}"""), "codex"))
        assertNull(accountModelsError(JSONObject("""{"entries":[{"owner":"codex","id":"codex/gpt-fixture"}]}"""), "codex"))
    }
}
