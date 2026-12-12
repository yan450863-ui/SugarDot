package io.github.jackwener.dsh.core.browser

/** Main-frame navigation can start after evaluateJavascript returns the result of a click. */
internal data class BrowserNavigation(
    val previousDocument: String?,
    val previousUrl: String?,
    val sequence: Long,
    val expected: Boolean,
) {
    fun started(currentSequence: Long, loading: Boolean) = expected || currentSequence != sequence || loading

    fun sameDocumentMove(document: String, url: String): Boolean =
        previousDocument == document && !previousUrl.isNullOrBlank() && hasCurrentDocument(document, url)

    fun hasCurrentDocument(document: String, url: String): Boolean =
        document.isNotBlank() && url.isNotBlank() && url != "about:blank" &&
            (previousDocument == null || previousDocument != document || previousUrl != url)
}
