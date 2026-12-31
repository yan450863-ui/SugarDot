package io.github.jackwener.dsh.feature.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.account.AccountRepository
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.magpie.MagpieGateway
import io.github.jackwener.dsh.core.provider.CUSTOM
import io.github.jackwener.dsh.core.provider.DEEPSEEK_MODELS
import io.github.jackwener.dsh.core.provider.normalizeBaseUrl
import io.github.jackwener.dsh.core.provider.presetOf
import io.github.jackwener.dsh.core.session.SessionModel
import io.github.jackwener.dsh.core.session.SessionModels
import io.github.jackwener.dsh.core.session.SessionStore
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

@Serializable enum class SetupService { ChatGPT, DeepSeek, Api }

internal const val SETUP_CHATGPT = "chatgpt-api"
internal data class SetupChoice(val id: String, val label: String = id)

internal fun chatCandidates(ids: List<String>, abilities: Map<String, Set<String>>) = ids.distinct().filter { id ->
    val tags = abilities[id].orEmpty()
    id.isNotBlank() && "image" !in tags && "video" !in tags &&
        ("chat" in tags || tags.all { it == "vision" || it == "tools" || it == "search" })
}

internal fun initialSetupListing(preset: String, canFetch: Boolean): JSONObject? =
    if (canFetch && preset == "xhyapi") servicePresetDraft(preset) else null

/** Only this destination's ViewModel holds the draft key. Never put it into a route or saved state. */
@HiltViewModel
internal class SetupViewModel @Inject constructor(
    val account: AccountRepository,
    private val settings: SettingsRepository,
    private val gateway: MagpieGateway,
    private val sessions: SessionStore,
) : ViewModel() {
    val catalog = gateway.catalog
    var preset by mutableStateOf("deepseek")
        private set
    var address by mutableStateOf(presetOf(preset)!!.baseUrl)
        private set
    var key by mutableStateOf("")
        private set
    private var listing by mutableStateOf<JSONObject?>(null)
    private var providerId = newProviderId()
    private fun newProviderId() = "setup-${UUID.randomUUID()}"
    var choices by mutableStateOf(listOf<SetupChoice>())
        private set
    var selected by mutableStateOf("")
        private set
    var service by mutableStateOf<SetupService?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<Int?>(null)
        private set
    var finished by mutableStateOf(false)
        private set
    private var fetchJob: Job? = null
    val canCancelFetch get() = fetchJob?.isActive == true
    val ready get() = choices.any { it.id == selected }
    val canFetch get() = key.isNotBlank() && normalizeBaseUrl(address).toHttpUrlOrNull()?.let {
        it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
    } == true

    fun enter(next: SetupService) {
        if (service == next) return
        resetListing()
        key = ""
        service = next
    }

    fun updateAccountChoices() {
        val available = when (service) {
            SetupService.DeepSeek -> if (account.signedIn) DEEPSEEK_MODELS.map { SetupChoice(it.first, it.second) } else emptyList()
            SetupService.ChatGPT -> catalog.value.firstOrNull { it.id == "magpie-core-$SETUP_CHATGPT" }?.let { p ->
                p.models.map { SetupChoice(it, p.modelNames[it] ?: it) }
            }.orEmpty()
            else -> return
        }
        choices = available
        if (!ready) selected = available.firstOrNull()?.id.orEmpty()
    }

    fun select(model: String) { if (!busy) selected = model }

    private fun resetListing() {
        fetchJob?.cancel()
        listing = null
        choices = emptyList()
        selected = ""
        error = null
        providerId = newProviderId()
    }

    fun choosePreset(id: String) {
        if (id == preset || busy) return
        val item = presetOf(id) ?: return
        preset = id
        address = item.baseUrl
        key = ""
        resetListing()
    }

    fun editAddress(value: String) {
        if (value == address || busy) return
        address = value
        key = ""
        resetListing()
    }

    fun editKey(value: String) {
        if (key == value || busy) return
        key = value
        resetListing()
        // The preset has a known enabled model. A relay need not expose GET /models.
        initialSetupListing(preset, canFetch)?.let { draft ->
            listing = draft
            choices = draft.strings("enabledModels").map { SetupChoice(it) }
            selected = choices.firstOrNull()?.id.orEmpty()
        }
    }

    private fun request(): JSONObject {
        val base = normalizeBaseUrl(address)
        val name = if (preset == CUSTOM) checkNotNull(base.toHttpUrlOrNull()).host else presetOf(preset)!!.name
        val endpoint = newServiceEndpoint(preset)
        return JSONObject().put("id", providerId).put("name", name).put(endpoint, base).put("base", base)
            .put("icon", if (preset == CUSTOM) "" else serviceBrand(checkNotNull(base.toHttpUrlOrNull()).host) ?: preset).put("key", key.trim())
    }

    fun fetch() {
        if (busy || !canFetch) return
        busy = true
        error = null
        fetchJob = viewModelScope.launch {
            try {
                val reply = gateway.listModels(request())
                val ids = chatCandidates(reply.strings("models"), listedAbilities(reply))
                check(ids.isNotEmpty())
                listing = reply
                choices = ids.map { SetupChoice(it) }
                selected = ids.first()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = R.string.magpie_listing_failed
            } finally { busy = false }
        }
    }

    fun cancelFetch() {
        if (!canCancelFetch) return
        fetchJob?.cancel()
        fetchJob = null
        busy = false
    }

    private suspend fun saveApi(): SessionModel {
        val reply = checkNotNull(listing)
        val body = request().put("models", JSONArray(reply.strings("models")))
            .put("enabledModels", JSONArray(listOf(selected)))
            .put("modelLimits", reply.optJSONObject("modelLimits"))
        val snapshot = gateway.saveProvider(body)
        val entry = snapshot.rows("entries").first { it.optString("owner") == providerId && it.optString("model") == selected }
        return SessionModel("magpie-core-$providerId", entry.getString("id"))
    }

    fun skip() = complete { settings.skipSetup() }

    fun save(sessionId: String) = complete {
        check(ready)
        val model = when (service) {
            SetupService.DeepSeek -> { check(account.signedIn); SessionModel("", selected) }
            SetupService.ChatGPT -> SessionModel("magpie-core-$SETUP_CHATGPT", selected)
            SetupService.Api -> saveApi()
            null -> error("No service selected")
        }
        check(SessionModels.available(model, settings.current()))
        settings.saveSetupModel(model.provider, model.model)
        val live = sessions.state(sessionId).value
        // New chats follow the saved default. Only replace an existing local override.
        if (live.model != null && !live.running && SessionModels.acceptsRecentChoice(live)) {
            sessions.setModel(sessionId, model)
        }
    }

    private fun complete(action: suspend () -> Unit) {
        if (busy || finished) return
        busy = true
        error = null
        viewModelScope.launch {
            try {
                action()
                key = ""
                finished = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = R.string.magpie_failed
            } finally { busy = false }
        }
    }
}
