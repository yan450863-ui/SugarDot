package io.github.jackwener.dsh.core.backup

import androidx.datastore.preferences.core.*
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class PreferencesBackupTest {
    @Test fun `typed settings survive backup and validation is atomic`() {
        val original = mutablePreferencesOf(stringPreferencesKey("model") to "synthetic-model",
            booleanPreferencesKey("enabled") to true, longPreferencesKey("budget") to 512_000L,
            stringSetPreferencesKey("groups") to setOf("files", "browser"))
        val target = mutablePreferencesOf(stringPreferencesKey("old") to "keep until validated")
        val saved = PreferencesBackup.capture(original)
        val broken = saved + SavedPreference("unknown", "not-supported", JsonPrimitive(1))
        assertThrows(IllegalStateException::class.java) { PreferencesBackup.apply(target, broken) }
        assertEquals("keep until validated", target[stringPreferencesKey("old")])
        PreferencesBackup.apply(target, saved)
        assertEquals(original.asMap(), target.asMap())
    }
}
