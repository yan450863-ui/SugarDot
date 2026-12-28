package io.github.jackwener.dsh.core.session

/** Recheck the displayed request, including takeover stage. A reply cannot approve it. */
internal fun SessionLive.visibleRequest(): Any? = takeover ?: permission ?: approval ?: question

internal fun SessionLive.canReplyTo(card: Any, text: String): Boolean =
    running && !startingEngine && !waitingForNetwork && text.isNotBlank() &&
        visibleRequest() === card &&
        (card !is PendingTakeover || card.stage == PendingTakeover.Stage.Asking) &&
        (card !is PendingQuestion || !card.jianSpaceCard)
