package io.github.jackwener.dsh.core.data

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class RetiredRoutesTest {
    private val old = FunctionVendor("magpie-core-group", models = listOf(FunctionChoice("group/old")))
    private val direct = FunctionVendor("magpie-core-direct", models = listOf(FunctionChoice("direct/paid")))

    @Test fun activeGroupIsBlockedAndUnusedGroupDoesNotChangeDirectSelection() {
        for (auto in listOf(true, false)) {
            val plan = FunctionPlan(auto, listOf(old, direct), preferChat = true,
                order = listOf("magpie-core-group/group/old", "magpie-core-direct/direct/paid"))
            val removed = plan.withoutRetiredRoutes()
            assertFalse(removed.encode().contains("group/old"))
            assertTrue(removed.merge(listOf(direct)).textTargets().isEmpty())
            val kept = plan.copy(vendors = listOf(direct, old)).withoutRetiredRoutes()
            assertEquals(listOf(direct.id to "direct/paid"), kept.targets())
            assertTrue(kept.preferChat)
        }
    }

    @Test fun migrationIsIdempotentAndPreservesUnrelatedPreferences() {
        val p = mutablePreferencesOf()
        val pairs = listOf("provider" to "model", "last_conversation_provider" to "last_conversation_model",
            "title_provider" to "title_model", "compaction_provider" to "compaction_model")
        for ((owner, model) in pairs) {
            p[stringPreferencesKey(owner)] = old.id
            p[stringPreferencesKey(model)] = "group/old"
        }
        val providers = stringPreferencesKey("providers_json")
        val plans = stringPreferencesKey("function_plans")
        val overrides = stringPreferencesKey("session_subagents")
        val follow = booleanPreferencesKey("follow_last_conversation_model")
        p[follow] = false
        p[providers] = """[{"id":"magpie-core-group"},{"id":"custom","models":["group/real"],"future":123}]"""
        val saved = FunctionPlan(true, listOf(old, direct))
        p[plans] = JsonObject(mapOf("chat" to JsonPrimitive(saved.encode()))).toString()
        p[overrides] = """{"s":"group/old","other":"direct/paid"}"""
        SettingsRepository.RetiredRoutes.clean(p)
        val once = p.toPreferences()
        SettingsRepository.RetiredRoutes.clean(p)
        assertEquals(once, p.toPreferences())
        for ((owner, model) in pairs) {
            assertEquals("magpie-unavailable", p[stringPreferencesKey(owner)])
            assertEquals("dsh-no-model-configured", p[stringPreferencesKey(model)])
        }
        assertEquals(false, p[follow])
        assertEquals(Json.parseToJsonElement("""[{"id":"custom","models":["group/real"],"future":123}]"""), Json.parseToJsonElement(p[providers]!!))
        assertNull(FunctionPlan.decode(decodeChoices(p[plans])["chat"])!!.merge(listOf(direct)).first)
        assertEquals("direct/paid", decodeChoices(p[overrides])["other"])
        assertTrue(decodeChoices(p[overrides]).getValue("s").startsWith("@unavailable/"))
    }
}
