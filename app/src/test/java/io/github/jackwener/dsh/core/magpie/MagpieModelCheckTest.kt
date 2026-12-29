package io.github.jackwener.dsh.core.magpie

import io.github.jackwener.dsh.core.provider.VerifyFailure
import io.github.jackwener.dsh.core.provider.acceptsImages
import io.github.jackwener.dsh.core.provider.renderProfilePatch
import io.github.jackwener.dsh.feature.settings.ServiceAbility
import io.github.jackwener.dsh.feature.settings.serviceKinds
import io.github.jackwener.dsh.feature.settings.serviceAbilities
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.core.data.SecretStore
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class MagpieModelCheckTest {
    @Test fun visionRouteAllowsTextModelsWithoutChangingTheirNativeCapability() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val gateway = MagpieGateway(context, SecretStore(context))
        val snapshot = JSONObject("""{
            "providers":[{"id":"relay","name":"Relay"}],
            "entries":[{"owner":"relay","model":"text","id":"relay/text","images":false,"imageInput":false,"limits":{"images":false}}],
            "features":{"vision":{"disabled":false}}
        }""")
        fun verify(expected: Boolean) {
            gateway.updateCatalog(snapshot)
            val p = gateway.catalog.value.single()
            val id = p.models.single()
            assertEquals(expected, io.github.jackwener.dsh.core.provider.resolveChoice("", "deepseek-v4-pro", listOf(p)).acceptsImages)
            assertEquals(false, p.limits.getValue(id).images)
            assertEquals(expected, io.github.jackwener.dsh.core.provider.ModelChoice(p, id).acceptsImages)
            assertEquals(expected, renderProfilePatch(listOf(p), true).contains("""["text","image"]"""))
            assertFalse(p.copy(preset = "custom").acceptsImages(id))
        }
        verify(false)
        snapshot.put("visionReady", true)
        verify(true)
        snapshot.getJSONObject("features").getJSONObject("vision").put("disabled", true)
        verify(false)
        snapshot.getJSONObject("features").getJSONObject("vision").put("disabled", false)
        verify(true)
        snapshot.put("visionReady", false)
        verify(false)
    }

    @Test fun imageDefaultsReachComposerAndEngineWithoutToggling() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val id = "relay/openai/gpt-6.3-astra"
        val snapshot = JSONObject("""{
            "providers":[{"id":"relay","name":"Relay"}],
            "entries":[{"owner":"relay","model":"openai/gpt-6.3-astra","id":"$id","images":false,"limits":{}}]
        }""")
        val entry = snapshot.getJSONArray("entries").getJSONObject(0)
        val limit = entry.getJSONObject("limits")
        fun checkImages(expected: Boolean) {
            val gateway = MagpieGateway(context, SecretStore(context))
            val reloaded = JSONObject(snapshot.toString())
            gateway.updateCatalog(reloaded)
            val p = gateway.catalog.value.single()
            val features = serviceAbilities(reloaded.getJSONArray("providers").getJSONObject(0), reloaded)
            assertEquals(expected, ServiceAbility.Vision in serviceKinds(entry.getString("model"), features, emptySet(), limit.magpieModelLimit()))
            assertEquals(expected, p.acceptsImages(id))
            assertEquals(expected, renderProfilePatch(listOf(p), true).contains("""["text","image"]"""))
        }
        checkImages(true)
        checkImages(true)
        limit.put("images", false)
        checkImages(false)
        limit.put("images", true)
        checkImages(true)
        limit.remove("images")
        entry.put("imageInput", false)
        checkImages(false)
        entry.remove("imageInput")
        limit.put("detectedImages", false)
        checkImages(false)
        entry.put("imageInput", true)
        checkImages(true)
        limit.put("images", false)
        checkImages(false)
        limit.remove("images")
        limit.put("detectedImages", true)
        entry.put("imageInput", false)
        checkImages(false)
        entry.remove("imageInput")
        checkImages(true)
    }

    @Test fun retiredPresetsLeaveCustomProvidersUntouched() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val gateway = MagpieGateway(context, SecretStore(context))
        val snapshot = JSONObject("""{"providers":[{"id":"old","icon":"ollama"},{"id":"other","icon":"lmstudio"},{"id":"custom","name":"custom","chat":"http://localhost:1234/v1"}],
            "entries":[{"owner":"old","id":"old/x"},{"owner":"custom","id":"custom/x","model":"x"}],
            "models":["old/x","other/x","custom/x"],"features":{"vision":{"vendors":[{"id":"old","on":true,"models":[{"id":"old/x","on":true}]}]}}}""")
        gateway.updateCatalog(snapshot)
        assertEquals(1, snapshot.getJSONArray("providers").length())
        assertEquals(1, snapshot.getJSONArray("models").length())
        assertTrue(snapshot.getJSONObject("features").getJSONObject("vision").getBoolean("disabled"))
        assertEquals("magpie-core-custom", gateway.catalog.value.single().id)
    }

    @Test fun legacyGroupRowsNeverReachTheModelCatalogOrManagementSnapshot() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val gateway = MagpieGateway(context, SecretStore(context))
        val snapshot = JSONObject("""{
            "groups":[{"id":"old"}],"providers":[{"id":"group"},{"id":"direct","name":"Direct"}],
            "models":["group/old","direct/group/one"],"drawers":["direct/image"],
            "entries":[{"owner":"group","id":"group/old"},{"owner":"direct","id":"group/old"},
                {"owner":"direct","id":"direct/group/one","model":"group/one"}],
            "features":{"vision":{"vendors":[{"id":"group","on":true,"models":[{"id":"group/old","on":true}]}]}}
        }""")
        gateway.updateCatalog(snapshot)
        assertFalse(snapshot.has("groups"))
        assertFalse(snapshot.toString().contains("group/old"))
        assertTrue(snapshot.getJSONObject("features").getJSONObject("vision").getBoolean("disabled"))
        assertEquals(1, snapshot.getJSONArray("entries").length())
        val direct = gateway.catalog.value.single()
        assertEquals("magpie-core-direct", direct.id)
        assertEquals(listOf("direct/group/one"), direct.models)
        assertTrue(gateway.imageChanges.value.contains("direct/image"))
    }

    @Test fun `discovered account models replace the empty catalog without changing accounts`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val gateway = MagpieGateway(context, SecretStore(context))
        val snapshot = JSONObject("""{"providers":[{"id":"codex","name":"ChatGPT","account":true}],"entries":[],"drawers":["codex/gpt-image-2"],"accountModelsPending":true}""")
        gateway.updateCatalog(snapshot)
        assertTrue(gateway.catalog.value.isEmpty())
        snapshot.put("entries", org.json.JSONArray("""[{"id":"codex/gpt-fixture","model":"gpt-fixture","owner":"codex","context":128000,"efforts":["low"]}]"""))
            .put("accountModelsPending", false)
        gateway.updateCatalog(snapshot)
        val provider = gateway.catalog.value.single()
        assertEquals("magpie-core-codex", provider.id)
        assertEquals(listOf("codex/gpt-fixture"), provider.models)
        assertTrue(gateway.imageChanges.value.contains("codex/gpt-image-2"))
    }

    @Test fun `a generation without the requested tool is reported separately`() {
        val reply = JSONObject("""{"choices":[{"message":{"content":"synthetic reply"}}]}""")
        val failure = magpieModelCheck(reply)
        assertTrue(failure is VerifyFailure.NoToolCall)
        assertEquals("synthetic reply", (failure as VerifyFailure.NoToolCall).reply)
    }

    @Test fun `only the requested tool confirms capability`() {
        assertNull(magpieModelCheck(JSONObject("""{"choices":[{"message":{"tool_calls":[{"function":{"name":"dsh_connection_check","arguments":"{}"}}]}}]}""")))
        assertTrue(magpieModelCheck(JSONObject("""{"choices":[{"message":{"tool_calls":[{"function":{"name":"unrelated"}}]}}]}""")) is VerifyFailure.NoToolCall)
        assertTrue(magpieModelCheck(JSONObject("""{"error":{"message":"unavailable"}}""")) is VerifyFailure.Server)
    }

    @Test fun `upstream error details are redacted before they reach settings`() {
        val error = MagpieHttpException(401, "Authorization: Bearer synthetic-secret-token-abcdefghijklmnopqrstuvwxyz")
        assertTrue(error.message!!.contains("401"))
        assertFalse(error.message!!.contains("synthetic-secret-token"))
    }
}
