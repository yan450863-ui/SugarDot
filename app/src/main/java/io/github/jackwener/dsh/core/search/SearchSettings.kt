package io.github.jackwener.dsh.core.search

data class SearchSettings(
    val enabled: Boolean = true,
    val maxResults: Int = 6,
) {
    companion object {
        // Before the master switch, choosing "off" was the only way to disable search.
        internal fun fromStored(sourceId: String?, enabled: Boolean?) =
            SearchSettings(enabled = enabled ?: (sourceId != "off"))
    }
}
