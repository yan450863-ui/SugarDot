package io.github.jackwener.dsh.feature.extensions

import io.github.jackwener.dsh.core.extensions.ConfigGetResult
import io.github.jackwener.dsh.core.extensions.ExtException
import io.github.jackwener.dsh.core.extensions.ExtensionsClient
import io.github.jackwener.dsh.core.extensions.FieldError
import io.github.jackwener.dsh.core.extensions.FormField
import io.github.jackwener.dsh.core.extensions.MarketCatalog
import io.github.jackwener.dsh.core.extensions.MarketEntry
import io.github.jackwener.dsh.core.extensions.MarketIndex
import io.github.jackwener.dsh.core.extensions.MarketInstall
import io.github.jackwener.dsh.core.extensions.MarketIndexSummary
import io.github.jackwener.dsh.core.extensions.MarketSearchResult
import io.github.jackwener.dsh.core.extensions.SchemaForm
import io.github.jackwener.dsh.core.extensions.SkillInfo
import io.github.jackwener.dsh.core.extensions.SkillPreview
import io.github.jackwener.dsh.core.extensions.UserError
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * One plugin row's settings form (§7.2): fields from the projected schema, the value being edited,
 * and instant save — each change is written through config-editor after a short pause (no restart),
 * with field errors shown under their field.
 */
class ConfigEditor(
    private val client: ExtensionsClient,
    private val scope: CoroutineScope,
    val entryId: String,
    private val language: String,
    private val debounceMs: Long = 600,
) {
    data class State(
        val loading: Boolean = true,
        val fields: List<FormField> = emptyList(),
        val value: JsonElement = JsonObject(emptyMap()),
        val errors: Map<String, String> = emptyMap(),
        val saving: Boolean = false,
        val saved: Boolean = false,
        val loadError: UserError? = null,
        /** The row declares no config schema: [fields] follow its current config (SchemaForm.inferred), nothing checks them. */
        val inferred: Boolean = false,
        /** Bumped when the whole config is replaced (JSON editor): fields drop the text they hold and re-read [value]. */
        val revision: Int = 0,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var saveJob: Job? = null
    private var overridden: List<String> = emptyList()

    fun load() = scope.launch {
        _state.value = try {
            val r: ConfigGetResult = client.configGet(entryId)
            when {
                r.error != null -> State(loading = false, loadError = r.error)
                else -> {
                    val value = r.value ?: JsonObject(emptyMap())
                    overridden = r.overridden + if (r.managedByApp) listOf("*") else emptyList()
                    State(loading = false, value = value, inferred = r.schema == null,
                        fields = r.schema?.let { SchemaForm.fields(it, language, overridden) } ?: SchemaForm.inferred(value, overridden))
                }
            }
        } catch (e: ExtException) {
            State(loading = false, loadError = e.error)
        }
    }

    /** Sets one field ([value] null = back to its default) and saves after [debounceMs]. */
    fun set(path: List<String>, value: JsonElement?) {
        _state.update {
            val next = SchemaForm.withValue(it.value, path, value)
            // The whole config edited as JSON: an inferred form follows its new keys.
            it.copy(value = next, errors = it.errors - path.joinToString("."), saved = false,
                fields = if (it.inferred && path.isEmpty()) SchemaForm.inferred(next, overridden) else it.fields,
                revision = if (path.isEmpty()) it.revision + 1 else it.revision)
        }
        saveJob?.cancel()
        saveJob = scope.launch { delay(debounceMs); save() }
    }

    /** A field whose text does not parse: shown in place, nothing saved. */
    fun invalid(path: List<String>, message: String) = _state.update { it.copy(errors = it.errors + (path.joinToString(".") to message)) }

    suspend fun save() {
        val value = _state.value.value
        _state.update { it.copy(saving = true) }
        val errors: List<FieldError> = try {
            client.configSet(entryId, value).let { if (it.ok) emptyList() else it.errors.ifEmpty { listOf(FieldError("", "invalid")) } }
        } catch (e: ExtException) {
            listOf(FieldError("", e.error.message.ifEmpty { e.error.code }))
        }
        _state.update { s ->
            s.copy(saving = false, saved = errors.isEmpty(),
                errors = errors.associate { normalizePath(it.path) to it.message })
        }
    }

    companion object {
        /** Schemastery / JSON-pointer style paths (`/a/b`, `a.b`, `$.a.b`) → `a.b`. */
        fun normalizePath(p: String): String = p.removePrefix("$").trim('.', '/').replace('/', '.')
    }
}

class MarketState(
    private val catalog: MarketCatalog,
    private val client: ExtensionsClient,
    private val scope: CoroutineScope,
) {
    data class State(
        val indexes: List<MarketIndexSummary> = listOf(MarketIndexSummary(MarketIndex.DEFAULT_URL)),
        val results: Map<String, MarketSearchResult> = emptyMap(),
        val errors: Map<String, UserError> = emptyMap(),
        val loading: Boolean = false,
        val searching: Boolean = false,
        val initialized: Boolean = false,
        val query: String = "",
        val categories: List<String> = MarketDiscovery.categories,
        val category: String = MarketDiscovery.ALL,
        val hideInstalled: Boolean = false,
        val sortByName: Boolean = false,
        val catalogSize: Int = 0,
        val revision: Int = 0,
        /** Engine-annotated entries (per-version compatibility and compatible defaultVersion), keyed by plugin name. */
        val checked: Map<String, MarketEntry> = emptyMap(),
        val checking: Set<String> = emptySet(),
    ) {
        private val result = results[MarketIndex.DEFAULT_URL]
        val total: Int get() = result?.total ?: 0
        val hasMore: Boolean get() = !searching && result?.nextOffset != null
        val entries: List<Pair<String, MarketEntry>> = object : AbstractList<Pair<String, MarketEntry>>() {
            private val visible = result?.entries.orEmpty()
            override val size: Int get() = visible.size
            override fun get(index: Int) = MarketIndex.DEFAULT_URL to visible[index]
        }
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var discovery: MarketDiscovery? = null
    private var installedNames = emptySet<String>()
    private var matches = emptyList<MarketEntry>()
    private var loadJob: Job? = null
    private var searchJob: Job? = null

    fun open() {
        if (!state.value.initialized && loadJob?.isActive != true) load()
    }

    fun entry(url: String, name: String): MarketEntry? = if (MarketIndex.isDefault(url)) discovery?.entry(name) else null

    private val entryJobs = HashMap<String, Job>()

    /** Load the engine's compatibility annotations for one entry; unknown stays installable by the local rules. */
    fun check(name: String) {
        if (name in state.value.checked || name in state.value.checking) return
        _state.update { it.copy(checking = it.checking + name) }
        entryJobs[name] = scope.launch {
            try {
                val reply = client.marketEntry(MarketIndex.DEFAULT_URL, name)?.takeIf { it.name == name }
                val raw = discovery?.entry(name)
                // Keep the catalog's pinned sources even when the engine has a newer copy of the index.
                val checked = if (raw == null || reply == null) reply else {
                    val versions = raw.versions.map { local ->
                        val match = reply.versions.find { it.version == local.version && it.source == local.source }
                        local.copy(compatibility = match?.compatibility)
                    }
                    val annotated = raw.copy(versions = versions, webOnly = reply.webOnly)
                    MarketInstall.compatibleVersion(annotated)?.let { MarketInstall.forVersion(annotated, it) } ?: annotated
                }
                _state.update {
                    if (checked != null) it.copy(checked = it.checked + (name to checked), checking = it.checking - name)
                    else it.copy(checking = it.checking - name)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(checking = it.checking - name) }
            } finally {
                entryJobs.remove(name)
            }
        }
    }

    fun load(refresh: Boolean = false) {
        loadJob?.cancel()
        _state.update { it.copy(loading = true, initialized = true, errors = emptyMap()) }
        loadJob = scope.launch {
            val url = MarketIndex.DEFAULT_URL
            try {
                catalog.local(url)?.let { publish(it) }
                publish(catalog.refresh(url, force = refresh))
            } catch (_: MarketIndex.InvalidIndex) {
                rememberError(url, "index-invalid")
            } catch (_: IOException) {
                rememberError(url, "index-unreachable")
            } finally {
                if (currentCoroutineContext().isActive) _state.update { it.copy(loading = false) }
            }
        }
    }

    fun query(text: String) {
        if (text == state.value.query) return
        search(debounce = text.isNotBlank()) { it.copy(query = text) }
    }

    fun selectCategory(name: String) {
        if (name == state.value.category || name !in state.value.categories) return
        search { it.copy(category = name) }
    }

    fun setInstalled(names: Set<String>) {
        if (installedNames == names) return
        installedNames = names.toSet()
        if (state.value.hideInstalled) search { it }
    }

    fun setFilters(hideInstalled: Boolean, sortByName: Boolean) {
        if (hideInstalled == state.value.hideInstalled && sortByName == state.value.sortByName) return
        search { it.copy(hideInstalled = hideInstalled, sortByName = sortByName) }
    }

    fun resetFilters() {
        search { it.copy(query = "", category = MarketDiscovery.ALL, hideInstalled = false, sortByName = false) }
    }

    fun loadMore() {
        val current = state.value
        if (current.hasMore) show(current.entries.size + MarketDiscovery.PAGE_SIZE)
    }

    private suspend fun publish(document: MarketIndex.Document) {
        if (discovery?.document === document) return
        val index = withContext(Dispatchers.Default) { MarketDiscovery(document) }
        discovery = index
        entryJobs.values.toList().forEach { it.cancel() }
        entryJobs.clear()
        _state.update { it.copy(checked = emptyMap(), checking = emptySet()) }
        val summary = MarketIndexSummary(MarketIndex.DEFAULT_URL, document.title, document.description)
        search(limit = maxOf(state.value.entries.size, MarketDiscovery.PAGE_SIZE), keepResults = true) {
            it.copy(indexes = listOf(summary), catalogSize = document.plugins.size, categories = index.availableCategories,
                revision = it.revision + 1)
        }
    }

    private suspend fun rememberError(url: String, code: String) {
        currentCoroutineContext().ensureActive()
        _state.update { it.copy(errors = it.errors + (url to UserError(code))) }
    }

    private fun search(
        debounce: Boolean = false,
        limit: Int = MarketDiscovery.PAGE_SIZE,
        keepResults: Boolean = false,
        change: (State) -> State,
    ) {
        searchJob?.cancel()
        val index = discovery
        matches = emptyList()
        _state.update { change(it).copy(results = if (keepResults) it.results else emptyMap(), searching = index != null) }
        if (index == null) return
        val criteria = state.value
        val hidden = if (criteria.hideInstalled) installedNames else emptySet()
        searchJob = scope.launch {
            if (debounce) delay(180)
            matches = withContext(Dispatchers.Default) {
                index.search(criteria.query, criteria.category, hidden, criteria.sortByName)
            }
            ensureActive()
            show(limit)
        }
    }

    private fun show(limit: Int) {
        val document = discovery?.document ?: return
        val end = minOf(limit, matches.size)
        val page = MarketSearchResult(
            url = MarketIndex.DEFAULT_URL, title = document.title, description = document.description,
            metadata = document.metadata, entries = matches.subList(0, end), total = matches.size,
            nextOffset = end.takeIf { it < matches.size },
        )
        _state.update { it.copy(results = mapOf(page.url to page), searching = false) }
    }

    suspend fun setIndexes(urls: List<String>): UserError? =
        if (urls == listOf(MarketIndex.DEFAULT_URL)) null else UserError("index-invalid", "仅支持 DSH Desk 市场")
}

/** 技能 (§10): the catalog and the import preview (pick → 覆盖 / 跳过 in place → import). */
class SkillsState(private val client: ExtensionsClient, private val scope: CoroutineScope) {
    data class Import(
        val preview: SkillPreview? = null,
        val retryLink: String? = null,
        val selected: Set<String> = emptySet(),
        val overwrite: Set<String> = emptySet(),
        val loading: Boolean = false,
        val error: UserError? = null,
        val done: List<String>? = null,
    )

    private val _skills = MutableStateFlow<List<SkillInfo>?>(null)
    val skills: StateFlow<List<SkillInfo>?> = _skills.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()
    private val _error = MutableStateFlow<UserError?>(null)
    val error: StateFlow<UserError?> = _error.asStateFlow()
    private val _import = MutableStateFlow<Import?>(null)
    val import: StateFlow<Import?> = _import.asStateFlow()

    fun load() {
        if (!_loading.compareAndSet(false, true)) return
        scope.launch {
            try {
                _skills.value = client.skills().skills
                _error.value = null
            } catch (e: ExtException) {
                _error.value = e.error
            } finally {
                _loading.value = false
            }
        }
    }

    /** [input]: a staged file path, a raw SKILL.md URL or a GitHub repository / tree URL. */
    fun preview(input: String) {
        closeImport()
        val pending = Import(loading = true)
        _import.value = pending
        scope.launch {
            val result = try {
                val p = client.skillPreview(input.trim())
                if (p.error != null) Import(error = p.error)
                // Valid and new ones are ticked; same-name ones wait for 覆盖 / 跳过.
                else Import(preview = p, selected = p.skills.filter { it.valid }.map { it.name }.toSet())
            } catch (e: ExtException) { Import(error = e.error) }
            if (_import.value !== pending) result.preview?.let { discard(it) }
            else _import.value = if (result.error != null && input.startsWith("http", ignoreCase = true)) {
                result.copy(retryLink = input)
            } else result
        }
    }

    fun toggle(name: String, on: Boolean) = _import.update { it?.copy(selected = if (on) it.selected + name else it.selected - name) }
    fun setOverwrite(name: String, on: Boolean) = _import.update { it?.copy(overwrite = if (on) it.overwrite + name else it.overwrite - name) }

    /** Names that will be written: ticked, and either new or explicitly 覆盖. */
    fun chosen(i: Import): List<String> = i.preview?.skills.orEmpty()
        .filter { it.valid && it.name in i.selected && (!it.exists || it.name in i.overwrite) }.map { it.name }

    fun confirm() {
        val i = _import.value ?: return
        val p = i.preview ?: return
        val names = chosen(i)
        val pending = i.copy(loading = true)
        _import.value = pending
        scope.launch {
            val result = try {
                val r = client.skillImport(p.previewId, names, names.filter { it in i.overwrite })
                load()
                i.copy(loading = false, done = r.imported, error = r.error ?: r.errors.firstOrNull())
            } catch (e: ExtException) { i.copy(loading = false, error = e.error) }
            if (_import.value === pending) _import.value = result
        }
    }

    private suspend fun discard(p: SkillPreview) {
        // Empty selection releases the staging directory without installing anything.
        try { client.skillImport(p.previewId, emptyList(), emptyList()) } catch (_: ExtException) { }
    }

    fun closeImport() {
        val i = _import.value ?: return
        _import.value = null
        if (!i.loading && i.done == null) i.preview?.let { scope.launch { discard(it) } }
    }

    fun setEnabled(name: String, on: Boolean) = scope.launch {
        try {
            client.skillSetEnabled(name, on)
            _skills.update { l -> l?.map { if (it.name == name) it.copy(enabled = on) else it } }
            load()
        } catch (e: ExtException) {
            _error.value = e.error
        }
    }

    fun remove(name: String) = scope.launch {
        try {
            client.skillRemove(name)
            _skills.update { items -> items?.filterNot { it.name == name && it.removable } }
            load()
        } catch (e: ExtException) {
            _error.value = e.error
        }
    }
}
