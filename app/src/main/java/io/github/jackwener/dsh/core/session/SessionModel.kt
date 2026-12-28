package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.data.Effort
import io.github.jackwener.dsh.core.data.SessionEntity
import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.core.engine.EngineRoute
import io.github.jackwener.dsh.core.magpie.UNAVAILABLE_MODEL
import io.github.jackwener.dsh.core.magpie.UNAVAILABLE_PROVIDER
import io.github.jackwener.dsh.core.magpie.retiredMagpieRoute
import io.github.jackwener.dsh.core.model.ruleIdOfSession
import io.github.jackwener.dsh.core.provider.DEEPSEEK_MODELS
import io.github.jackwener.dsh.core.provider.ModelChoice
import io.github.jackwener.dsh.core.provider.ModelReasoning
import io.github.jackwener.dsh.core.provider.ReasoningLevels
import io.github.jackwener.dsh.core.provider.resolveChoice

/**
 * One conversation's own model (#53): [provider] "" = DeepSeek (key or account), else a third-party
 * provider's route id; [model] its model id; [effort] the DeepSeek Effort id, or the third-party
 * level (null = the model's default, nothing sent).
 *
 * A conversation keeps its model and can override the current model settings for reasoning.
 * Newly chosen overrides are marked in the stored effort column. Plugins'
 * background sessions never go through the app: the engine's `agent-default-model` row (the app's
 * settings layer) gives them the default.
 */
data class SessionModel(val provider: String, val model: String, val effort: String? = null) {
    val isDeepSeek: Boolean get() = provider.isEmpty()
    val reasoningOnly: Boolean get() = effort?.startsWith(DEFAULT_MODEL_PREFIX) == true
    val reasoningOverride: String? get() = when {
        reasoningOnly -> effort?.removePrefix(DEFAULT_MODEL_PREFIX)?.ifEmpty { null }
        effort?.startsWith(OVERRIDE_PREFIX) == true -> effort.removePrefix(OVERRIDE_PREFIX)
        else -> null
    }

    fun withReasoningOverride(level: String?, followsDefault: Boolean = false): SessionModel =
        copy(effort = if (followsDefault) DEFAULT_MODEL_PREFIX + level.orEmpty() else level?.let { OVERRIDE_PREFIX + it })

    private companion object {
        const val OVERRIDE_PREFIX = "override:"
        const val DEFAULT_MODEL_PREFIX = "follow-default:"
    }
}

/** The model a conversation runs now: its own [selection], or the default when it has none or [fellBack]. */
data class ResolvedModel(
    val selection: SessionModel,
    val choice: ModelChoice,
    /** The conversation's own model is no longer available (provider removed / disabled, model dropped): this is the default. */
    val fellBack: Boolean = false,
    /** The conversation has no model of its own (follows the default). */
    val followsDefault: Boolean = false,
) {
    /** DeepSeek effort (the chip and the menu; meaningless for a third-party model). */
    val effort: Effort get() = Effort.of(selection.reasoningOverride ?: selection.effort)
    /** The third-party level the conversation saved (null = the model's default). */
    val reasoningChoice: String? get() = (selection.reasoningOverride ?: selection.effort).takeUnless { selection.isDeepSeek }
    /** The third-party model's reasoning selector from [catalog] (null for DeepSeek, or while unknown). */
    fun reasoning(catalog: Map<String, ModelReasoning>): ModelReasoning? = choice.provider?.let { ReasoningLevels.of(it, choice.model, catalog) }
}

object SessionModels {
    private val unavailable = SessionModel(UNAVAILABLE_PROVIDER, UNAVAILABLE_MODEL)

    /** The settings default as a conversation's model. */
    fun default(st: Settings): SessionModel {
        if (retiredMagpieRoute(st.provider, st.model)) return unavailable
        if (st.provider.isNotEmpty()) return configuredEffort(SessionModel(st.provider, st.model), st)
        val c = st.choice
        return c.provider?.let { SessionModel(it.id, c.model, st.reasoningChoice) } ?: SessionModel("", c.model, st.effort.id)
    }

    fun acceptsRecentChoice(live: SessionLive): Boolean =
        live.hostId == null && '/' !in live.sessionId && ruleIdOfSession(live.sessionId) == null

    fun lastChoice(st: Settings): SessionModel? {
        if (retiredMagpieRoute(st.lastConversationProvider, st.lastConversationModel) ||
            st.lastConversationProvider == UNAVAILABLE_PROVIDER) return unavailable
        val provider = st.lastConversationProvider ?: return null
        val model = st.lastConversationModel ?: return null
        return SessionModel(provider, model).takeIf { available(it, st) }
    }

    fun prefersLastModel(live: SessionLive, st: Settings): Boolean =
        st.followLastConversationModel && !live.exists && acceptsRecentChoice(live)

    fun resolveConversation(live: SessionLive, st: Settings): ResolvedModel =
        resolve(live.model ?: lastChoice(st).takeIf { prefersLastModel(live, st) }, st)

    /** The row's model, or null (follows the default). */
    fun of(row: SessionEntity?): SessionModel? {
        if (row == null) return null
        if (row.hostId == null && retiredMagpieRoute(row.modelProvider, row.modelId)) return unavailable
        return row.modelProvider?.let { p -> row.modelId?.takeIf { it.isNotEmpty() }?.let { SessionModel(p, it, row.modelEffort) } }
    }

    /** Whether [m] can still run: a DeepSeek model the app offers, or an enabled provider that still lists the model. */
    fun available(m: SessionModel, st: Settings): Boolean =
        if (m.provider == UNAVAILABLE_PROVIDER || retiredMagpieRoute(m.provider, m.model)) false
        else if (m.isDeepSeek) DEEPSEEK_MODELS.any { it.first == m.model }
        else st.providers.any { it.id == m.provider && it.enabled && m.model in it.models }

    /** What a conversation with [saved] (null = none of its own) runs as with [st]. */
    fun resolve(saved: SessionModel?, st: Settings): ResolvedModel {
        val current = saved
        if (current != null && (current.provider == UNAVAILABLE_PROVIDER || retiredMagpieRoute(current.provider, current.model))) {
            return ResolvedModel(unavailable, ModelChoice(null, UNAVAILABLE_MODEL))
        }
        if (current?.reasoningOnly == true) {
            val fallback = default(st)
            val matchesDefault = current.provider == fallback.provider && current.model == fallback.model
            val selection = if (matchesDefault && current.reasoningOverride != null) current else fallback
            return ResolvedModel(selection, st.choice, followsDefault = true)
        }
        if (current != null && available(current, st)) {
            return ResolvedModel(configuredEffort(current, st), resolveChoice(current.provider, current.model, st.providers))
        }
        if (current != null && io.github.jackwener.dsh.BuildConfig.HAS_MAGPIE) {
            return ResolvedModel(current, ModelChoice(null, current.model))
        }
        return ResolvedModel(default(st), st.choice, fellBack = saved != null, followsDefault = saved == null)
    }

    /**
     * Use the settings default for the selected model, including an explicit provider default (null).
     */
    fun configuredEffort(m: SessionModel, st: Settings): SessionModel = if (m.reasoningOverride != null) m else m.copy(effort =
        if (m.isDeepSeek) st.effort.id else st.reasoningChoices[ReasoningLevels.key(m.provider, m.model)])

    /**
     * The engine route of [m] (an available model, see [resolve]): DeepSeek on [deepSeekRoute]
     * (`deepseek-official` / `deepseek-account`) with its Effort id; a third-party model with its saved
     * level only while [catalog] says the model offers it, else none (dsh refuses any other level).
     */
    fun route(m: SessionModel, st: Settings, catalog: Map<String, ModelReasoning>, deepSeekRoute: String): EngineRoute {
        val level = m.reasoningOverride ?: m.effort
        if (m.isDeepSeek) return EngineRoute(deepSeekRoute, m.model, Effort.of(level).id)
        val reasoning = st.providers.firstOrNull { it.id == m.provider }?.let { ReasoningLevels.of(it, m.model, catalog) }
        return EngineRoute(m.provider, m.model, ReasoningLevels.effective(reasoning, level).orEmpty())
    }
}
