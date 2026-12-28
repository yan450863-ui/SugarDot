package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.core.data.Effort
import io.github.jackwener.dsh.core.data.SessionEntity
import io.github.jackwener.dsh.core.data.followsRecentModel
import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.core.engine.EngineRoute
import io.github.jackwener.dsh.core.provider.ModelReasoning
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.provider.ReasoningLevel
import io.github.jackwener.dsh.core.provider.renderProfilePatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Each conversation keeps its model and uses the current setting for reasoning. */
class SessionModelTest {
    private val kimi = ProviderConfig("kimi", "kimi", "Kimi", "https://api.moonshot.cn/v1", listOf("kimi-k3", "kimi-k2.6"))
    private val catalog = mapOf(
        "kimi/kimi-k3" to ModelReasoning(listOf(ReasoningLevel("low", "Low"), ReasoningLevel("high", "High"), ReasoningLevel("max", "Max")), "max"),
    )
    /** Default: DeepSeek flash on Low; Kimi K3 remembers Max (#46). */
    private val st = Settings(provider = "", model = "deepseek-flash", effort = Effort.Low, providers = listOf(kimi),
        reasoningChoices = mapOf("kimi/kimi-k3" to "max"), reasoningCatalog = catalog)

    @Test fun newInstallFollowsRecentOnlyForNewLocalChats() {
        val recent = st.copy(lastConversationProvider = kimi.id, lastConversationModel = "kimi-k3")
        assertTrue(recent.followLastConversationModel)
        val chat = SessionLive("new")
        assertEquals("kimi-k3", SessionModels.resolveConversation(chat, recent).selection.model)
        assertEquals("deepseek-flash", SessionModels.resolveConversation(chat.copy(exists = true), recent).selection.model)
        assertEquals("deepseek-flash", SessionModels.resolveConversation(chat, recent.copy(followLastConversationModel = false)).selection.model)
        assertEquals("deepseek-flash", SessionModels.resolveConversation(chat, recent.copy(providers = emptyList())).selection.model)
    }

    @Test fun legacyFixedAndExplicitChoicesSurviveUpgrade() {
        assertTrue(followsRecentModel(null, null, null))
        assertFalse(followsRecentModel(null, "", "deepseek-flash"))
        assertFalse(followsRecentModel(null, "kimi", "kimi-k3"))
        assertTrue(followsRecentModel(true, "kimi", "kimi-k3"))
        assertFalse(followsRecentModel(false, null, null))
    }

    @Test fun retiredGroupDoesNotFollowAPaidDefaultOrReplaceAnExplicitDirectModel() {
        val old = SessionModel("magpie-core-group", "group/old")
        val paid = st.copy(provider = kimi.id, model = "kimi-k3", lastConversationProvider = old.provider,
            lastConversationModel = old.model, providers = st.providers + kimi.copy(id = old.provider, models = listOf(old.model)))
        val row = SessionEntity("s", "t", 0, 0, modelProvider = old.provider, modelId = old.model)
        val blocked = listOf(SessionModels.resolveConversation(SessionLive("new"), paid),
            SessionModels.resolve(old.withReasoningOverride("low", true), paid),
            SessionModels.resolve(SessionModels.of(row), paid),
            SessionModels.resolve(null, paid.copy(provider = old.provider, model = old.model)))
        for (result in blocked) {
            assertFalse(result.fellBack)
            assertEquals("magpie-unavailable", result.selection.provider)
            assertFalse(SessionModels.available(result.selection, paid))
        }
        assertFalse(SessionModels.available(old, paid))
        assertEquals(kimi.id, SessionModels.resolveConversation(SessionLive("new", model = SessionModel(kimi.id, "kimi-k3")), paid).selection.provider)
        assertEquals(kimi.id, SessionModels.resolveConversation(SessionLive("new"), paid.copy(followLastConversationModel = false)).selection.provider)
    }

    @Test fun defaultIsTheSettingsSelection() {
        assertEquals(SessionModel("", "deepseek-flash", "low"), SessionModels.default(st))
        assertEquals(SessionModel("kimi", "kimi-k3", "max"), SessionModels.default(st.copy(provider = "kimi", model = "kimi-k3")))
        // A third-party default without a saved level sends none (the model's default).
        assertEquals(SessionModel("kimi", "kimi-k2.6", null), SessionModels.default(st.copy(provider = "kimi", model = "kimi-k2.6")))
    }

    @Test fun aConversationWithoutItsOwnModelFollowsTheDefault() {
        val r = SessionModels.resolve(null, st)
        assertTrue(r.followsDefault); assertFalse(r.fellBack)
        assertEquals(SessionModels.default(st), r.selection)
        assertTrue(r.choice.isDeepSeek); assertEquals(Effort.Low, r.effort)
        // Changing the default changes it (rows from before #53, automation runs).
        assertEquals("deepseek-v4-pro", SessionModels.resolve(null, st.copy(model = "deepseek-v4-pro")).choice.model)
    }

    @Test fun aConversationKeepsItsOwnModelWhateverTheDefaultBecomes() {
        val own = SessionModel("kimi", "kimi-k3", "high")
        for (default in listOf(st, st.copy(model = "deepseek-v4-pro", effort = Effort.Max), st.copy(provider = "kimi", model = "kimi-k2.6"))) {
            val r = SessionModels.resolve(own, default)
            assertEquals(own.copy(effort = "max"), r.selection); assertFalse(r.fellBack); assertFalse(r.followsDefault)
            assertEquals("kimi", r.choice.provider?.id); assertEquals("kimi-k3", r.choice.model)
            assertEquals("max", r.reasoningChoice)
            assertEquals(catalog["kimi/kimi-k3"], r.reasoning(default.reasoningCatalog))
        }
        val ds = SessionModels.resolve(SessionModel("", "deepseek-v4-pro", "max"), st)
        // The embedded gateway leaves an unavailable native route intact for manual reselection.
        assertEquals(if (BuildConfig.HAS_MAGPIE) Effort.Max else Effort.Low, ds.effort)
        assertNull(ds.reasoningChoice); assertNull(ds.reasoning(catalog))
    }

    @Test fun unavailableModelSelectionRespectsTheConfiguredBackend() {
        val own = SessionModel("kimi", "kimi-k3", "high")
        for (gone in listOf(
            st.copy(providers = emptyList()),                                  // provider removed
            st.copy(providers = listOf(kimi.copy(enabled = false))),           // disabled
            st.copy(providers = listOf(kimi.copy(models = listOf("kimi-k2.6")))), // model dropped
        )) {
            val r = SessionModels.resolve(own, gone)
            assertFalse(r.followsDefault)
            if (BuildConfig.HAS_MAGPIE) {
                assertFalse(r.fellBack)
                assertEquals(own, r.selection)
                assertEquals(own.model, r.choice.model)
            } else {
                assertTrue(r.fellBack)
                assertEquals(SessionModels.default(gone), r.selection)
                assertTrue(r.choice.isDeepSeek)
            }
        }
        // A DeepSeek model id the app no longer offers.
        assertEquals(!BuildConfig.HAS_MAGPIE, SessionModels.resolve(SessionModel("", "deepseek-v3", "high"), st).fellBack)
    }

    @Test fun changingOrClearingTheConfiguredEffortAppliesToExistingConversations() {
        val k3 = SessionModel("kimi", "kimi-k3", "low")
        assertEquals("max", SessionModels.resolve(k3, st).selection.effort)
        assertEquals("high", SessionModels.resolve(k3, st.copy(reasoningChoices = mapOf("kimi/kimi-k3" to "high"))).selection.effort)
        assertNull(SessionModels.resolve(k3, st.copy(reasoningChoices = emptyMap())).selection.effort)
    }

    @Test fun engineRoutes() {
        assertEquals(EngineRoute("deepseek-account", "deepseek-flash", "max"), SessionModels.route(SessionModel("", "deepseek-flash", "max"), st, catalog, "deepseek-account"))
        // An unknown stored DeepSeek effort reads as the default level (Effort.of).
        assertEquals("high", SessionModels.route(SessionModel("", "deepseek-flash", null), st, catalog, "deepseek-official").effort)
        assertEquals(EngineRoute("kimi", "kimi-k3", "low"), SessionModels.route(SessionModel("kimi", "kimi-k3", "low"), st, catalog, "deepseek-official"))
        // A level the engine does not list for the model is not sent (dsh would refuse it).
        assertEquals(EngineRoute("kimi", "kimi-k3", ""), SessionModels.route(SessionModel("kimi", "kimi-k3", "xhigh"), st, catalog, "deepseek-official"))
        // Levels not known yet: none sent.
        assertEquals("", SessionModels.route(SessionModel("kimi", "kimi-k2.6", "high"), st, catalog, "deepseek-official").effort)
    }

    @Test fun aConversationOverrideIsSentWithoutChangingTheDefaultModel() {
        val defaults = st.copy(provider = "kimi", model = "kimi-k3")
        val own = SessionModel("kimi", "kimi-k3").withReasoningOverride("low", followsDefault = true)
        val resolved = SessionModels.resolve(own, defaults)
        assertTrue(resolved.followsDefault)
        assertEquals("low", SessionModels.route(resolved.selection, defaults, catalog, "").effort)
        assertEquals("max", SessionModels.resolve(null, defaults).reasoningChoice)
        assertEquals("max", SessionModels.resolve(own.withReasoningOverride(null, true), defaults).reasoningChoice)
        val switched = defaults.copy(model = "kimi-k2.6")
        assertEquals("kimi-k2.6", SessionModels.resolve(own, switched).selection.model)
        assertNull(SessionModels.resolve(own, switched).reasoningChoice)
    }

    @Test fun rowsCarryTheModel() {
        val row = SessionEntity("s", "t", 0, 0)
        assertNull(SessionModels.of(row)); assertNull(SessionModels.of(null))
        assertEquals(SessionModel("kimi", "kimi-k3", null), SessionModels.of(row.copy(modelProvider = "kimi", modelId = "kimi-k3")))
        assertEquals(SessionModel("", "deepseek-flash", "off"), SessionModels.of(row.copy(modelProvider = "", modelId = "deepseek-flash", modelEffort = "off")))
        assertNull(SessionModels.of(row.copy(modelProvider = "kimi", modelId = null)))
    }

    @Test fun pluginsSessionsGetTheDefaultThroughTheAgentDefaultModelRow() {
        val yml = renderProfilePatch(listOf(kimi), webSearch = true, defaultModel = EngineRoute("deepseek-official", "deepseek-flash", "low"))
        assertTrue(yml, yml.contains("- id: agent-default-model\n  config: {\"provider\":\"deepseek-official\",\"model\":\"deepseek-flash\",\"reasoningEffort\":\"low\"}\n"))
        val noLevel = renderProfilePatch(emptyList(), webSearch = true, defaultModel = EngineRoute("kimi", "kimi-k2.6", ""))
        assertTrue(noLevel, noLevel.endsWith("- id: agent-default-model\n  config: {\"provider\":\"kimi\",\"model\":\"kimi-k2.6\"}\n"))
        assertFalse(renderProfilePatch(emptyList(), webSearch = true).contains("agent-default-model"))
    }
}
