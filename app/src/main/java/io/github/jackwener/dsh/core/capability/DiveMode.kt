package io.github.jackwener.dsh.core.capability

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow

/** One live conversation. Its microphone can interrupt phone work without cancelling the model turn. */
internal class DiveMode(val session: String) {
    companion object {
        val active = MutableStateFlow<DiveMode?>(null)
        fun current(id: String) = active.value?.takeIf { it.session == id }
    }

    class Interrupted : CancellationException("Dive user interrupted")
    private val actions = mutableMapOf<Job, Boolean>()
    private var paused = false

    @Synchronized
    fun track(name: String, job: Job) {
        val guide = name == "screen_mark" || name == "screen_wait"
        if (!guide && name !in phoneActions) return
        if (paused || active.value !== this) {
            job.cancel(Interrupted())
            return
        }
        actions[job] = guide
        job.invokeOnCompletion { synchronized(this) { actions.remove(job) } }
    }

    @Synchronized
    fun pause() {
        if (paused) return
        paused = true
        actions.keys.toList().forEach { it.cancel(Interrupted()) }
    }

    @Synchronized
    fun resume() { paused = false }

    @Synchronized
    fun leave() {
        active.compareAndSet(this, null)
        actions.filterValues { it }.keys.forEach { it.cancel(Interrupted()) }
    }
}

private val phoneActions = setOf("screen_tap", "screen_type", "screen_key", "screen_swipe", "screen_scroll",
    "screen_set_wheel", "app_launch", "app_open_link")
