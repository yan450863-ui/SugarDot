package io.github.jackwener.dsh.core.image

import io.github.jackwener.dsh.core.magpie.MAGPIE_API
import io.github.jackwener.dsh.core.magpie.MAGPIE_PRESET
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.provider.ProviderCredential
import io.github.jackwener.dsh.core.provider.ProviderHeader
import io.github.jackwener.dsh.core.provider.activeCredential
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ImageRoutingSettingsTest {
    @Test fun permitsOnlyTheExactManagedMagpieRouteOnThePrivateTransport() {
        val managed = ProviderConfig("magpie-core-images", MAGPIE_PRESET, "Magpie", MAGPIE_API, emptyList())
        val custom = managed.copy(id = "custom", preset = "custom")
        val altered = managed.copy(id = "altered", baseUrl = "$MAGPIE_API/other")
        val providers = listOf(managed, custom, altered)
        val model = "vendor/image-with/slash"
        val config = ImageRoutingSettings(
            providers = providers.associate { it.id to ImageProviderRoute("", listOf(model)) },
            defaultModel = "${managed.id}/$model",
        )
        val payload = imageRoutingPayload(config, providers, { null }, { null }, null)
        val route = payload.getValue("routes").jsonArray.single().jsonObject
        assertEquals("${managed.id}/$model", route["id"]?.jsonPrimitive?.content)
        assertEquals(model, route["model"]?.jsonPrimitive?.content)
        assertEquals(MAGPIE_API, route["baseUrl"]?.jsonPrimitive?.content)
        assertFalse(route.containsKey("key"))
        assertNull(normalizedImageBaseUrl(MAGPIE_API))
    }

    @Test fun picksOnlyTheActiveCredentialAndPreservesTheUpstreamModelId() {
        val first = ProviderConfig("alpha", "custom", "Alpha", "https://relay.test/v1", emptyList(),
            headers = listOf(ProviderHeader("X-Relay", secret = true)),
            credentials = listOf(ProviderCredential("a", "A"), ProviderCredential("b", "B")), selectedCredentialId = "b")
        val stopped = first.copy(id = "stopped", enabled = false)
        val unselected = first.copy(id = "unselected", selectedCredentialId = "")
        val config = ImageRoutingSettings(
            providers = listOf(first, stopped, unselected).associate { it.id to ImageProviderRoute("", listOf("vendor/image")) },
            defaultModel = "alpha/vendor/image",
        )
        val payload = imageRoutingPayload(config, listOf(first, stopped, unselected),
            { it.activeCredential?.id?.let { id -> "test-$id" } }, { "test-header" }, "gateway-secret")
        val route = payload.getValue("routes").jsonArray.single().jsonObject
        assertEquals("alpha/vendor/image", route["id"]?.jsonPrimitive?.content)
        assertEquals("vendor/image", route["model"]?.jsonPrimitive?.content)
        assertEquals("test-b", route["key"]?.jsonPrimitive?.content)
        assertEquals("test-header", route["headers"]?.jsonObject?.get("X-Relay")?.jsonPrimitive?.content)
        assertFalse(payload.containsKey("gatewayKey"))
    }

    @Test fun acceptsLanMagpieAndRejectsCredentialUrlsAndTheLocalImageGateway() {
        assertEquals("http://192.168.1.5:3425/v1", normalizedImageBaseUrl("http://192.168.1.5:3425/v1/images/generations/"))
        assertNull(normalizedImageBaseUrl("http://127.0.0.1:3081/v1"))
        assertNull(normalizedImageBaseUrl("https://user:secret@relay.test/v1"))
        assertNull(normalizedImageBaseUrl("http://relay.test/v1"))
    }
}
