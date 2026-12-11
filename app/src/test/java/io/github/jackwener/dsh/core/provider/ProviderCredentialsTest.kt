package io.github.jackwener.dsh.core.provider

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderCredentialsTest {
    private val original = ProviderConfig("custom", "custom", "Gateway", "https://example.test/v1", listOf("m1", "m2"),
        hasKey = true, verified = listOf("m1"))

    @Test fun oldSingleKeySettingsKeepTheExistingSlot() {
        val provider = Json.decodeFromString(ProviderConfig.serializer(),
            """{"id":"custom","preset":"custom","name":"Gateway","baseUrl":"https://example.test/v1","models":["m1"],"hasKey":true,"verified":["m1"]}""")
        assertEquals(LEGACY_CREDENTIAL, provider.activeCredential?.id)
        assertEquals(listOf("m1"), provider.activeCredential?.verified)
        assertEquals("provider-custom", provider.credentialSecretName(LEGACY_CREDENTIAL))
        assertEquals("named:provider-custom", selectedProviderKey(provider, { "legacy" }, { "named:$it" }))
    }

    @Test fun nativeLegacyKeyAndNewKeyUseSeparateStores() {
        val native = nativeDeepSeekProvider(null, true)
        assertEquals("old-native-key", selectedProviderKey(native, { "old-native-key" }, { error("wrong store") }))
        val current = native.copy(credentials = listOf(ProviderCredential("second", "Second")), selectedCredentialId = "second")
        assertEquals("provider-deepseek-native-key-second", selectedProviderKey(current, { error("wrong store") }, { it }))
        assertEquals("second", current.activeCredential?.id)
    }

    @Test fun nativeModelsRequireTheActiveAuthenticationMethod() {
        assertFalse(hasNativeDeepSeekAccess(null, "auto", hasKey = false, signedIn = false))
        assertTrue(hasNativeDeepSeekAccess(null, "auto", hasKey = true, signedIn = false))
        assertTrue(hasNativeDeepSeekAccess(null, "auto", hasKey = false, signedIn = true))
        assertFalse(hasNativeDeepSeekAccess(null, "key", hasKey = false, signedIn = true))
        assertFalse(hasNativeDeepSeekAccess(null, "account", hasKey = true, signedIn = false))
        assertTrue(hasNativeDeepSeekAccess(null, "key", hasKey = true, signedIn = false))
        assertTrue(hasNativeDeepSeekAccess(null, "account", hasKey = false, signedIn = true))
    }

    @Test fun savedNativeSettingsDoNotMakeModelsAvailableByThemselves() {
        val native = nativeDeepSeekProvider(null, false).copy(compactionPercent = 75)
        assertFalse(hasNativeDeepSeekAccess(native, "auto", hasKey = false, signedIn = false))
        assertFalse(hasNativeDeepSeekAccess(native.copy(enabled = false), "auto", hasKey = true, signedIn = true))
    }

    @Test fun selectingAKeyUsesOnlyItsVerificationAndKeepsModelSelection() {
        val provider = original.copy(credentials = original.credentialEntries + ProviderCredential("second", "Second",
            models = listOf("m2"), verified = listOf("m2", "not-selected"), listed = true))
        val selected = provider.selectCredential("second")
        assertEquals(listOf("m1", "m2"), selected.models)
        assertEquals(listOf("m2"), selected.verified)
        assertEquals("provider-custom-key-second", selectedProviderKey(selected, { error("wrong store") }, { it }))
        assertTrue(selected.hasKey)
    }

    @Test fun noKeyChosenDoesNotFallBackToAnotherSavedKey() {
        val provider = original.copy(credentials = original.credentialEntries + ProviderCredential("second", "Second"))
            .selectCredential(null)
        var reads = 0
        assertNull(selectedProviderKey(provider, { reads++; "old" }, { reads++; "saved" }))
        assertEquals(0, reads)
        assertFalse(provider.hasKey)
        assertTrue(provider.verified.isEmpty())
        assertEquals(2, provider.credentialEntries.size)
    }

    @Test fun disabledAndRemovedSelectionsNeverUseAnotherKey() {
        val provider = original.copy(credentials = listOf(ProviderCredential("first", "First", enabled = false),
            ProviderCredential("second", "Second")), selectedCredentialId = "first")
        assertNull(provider.activeCredential)
        assertNull(selectedProviderKey(provider, { "old" }, { "saved" }))
        assertTrue(runCatching { provider.selectCredential("first") }.isFailure)
        assertNull(provider.copy(selectedCredentialId = "removed").activeCredential)
    }

    @Test fun keylessProvidersStayKeylessAndMetadataRoundTrips() {
        val keyless = original.copy(hasKey = false, verified = emptyList())
        assertTrue(keyless.credentialEntries.isEmpty())
        assertNull(selectedProviderKey(keyless, { "old" }, { "saved" }))
        val selected = original.copy(credentials = original.credentialEntries.map { it.copy(revision = 2) }).selectCredential(LEGACY_CREDENTIAL)
        val decoded = Json.decodeFromString(ProviderConfig.serializer(), Json.encodeToString(ProviderConfig.serializer(), selected))
        assertEquals(selected, decoded)
        assertEquals(LEGACY_CREDENTIAL, decoded.activeCredential?.id)
        assertEquals(2, decoded.activeCredential?.revision)
    }
}
