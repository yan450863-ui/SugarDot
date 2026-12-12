package io.github.jackwener.dsh.core.session

/** Reserved local session ID, so Room and the engine both reopen the same history. */
internal object MainConversation {
    // Also recognized by plugin-guard/session-title.js, which skips the extra title request.
    const val ID = "87d606d5-e323-4c86-b6d2-b90eccce47c8"

    fun isMain(sessionId: String): Boolean = sessionId == ID
}
