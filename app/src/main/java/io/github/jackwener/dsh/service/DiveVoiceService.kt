package io.github.jackwener.dsh.service

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.core.app.NotificationCompat
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.CapabilityHub
import io.github.jackwener.dsh.core.capability.DiveMode
import io.github.jackwener.dsh.core.capability.LockState
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.core.platform.ActivityStarts
import io.github.jackwener.dsh.core.platform.Notifications
import io.github.jackwener.dsh.core.session.PanelSession
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.core.session.o
import io.github.jackwener.dsh.core.session.s
import io.github.jackwener.dsh.core.session.textOf
import io.github.jackwener.dsh.feature.conversation.finalReplyBlocks
import io.github.jackwener.dsh.feature.quick.QuickActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.WeakHashMap
import javax.inject.Inject

@AndroidEntryPoint
class DiveVoiceService : Service(), RecognitionListener {
    @Inject lateinit var store: SessionStore
    @Inject lateinit var hub: CapabilityHub
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var lock: LockState

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sendLock = Mutex()
    private var speech: SpeechRecognizer? = null
    private var overlay: ScreenControlOverlay? = null
    private var ending = false
    private var retriedBusy = false
    private lateinit var state: StateFlow<SessionLive>
    private var reply: DiveReply? = null
    private var mode: DiveMode? = null
    private val utterance = DiveUtterance(scope, onStart = {
        mode?.pause()
        overlay?.clearMark(session)
    }, send = ::sendVoice)
    private var message = ""
    internal var session = ""
        private set
    internal val caption: String get() = when {
        utterance.preview.isNotBlank() -> getString(R.string.dive_hearing) + " · " + utterance.preview
        message.isNotBlank() -> getString(R.string.dive_mic) + " · " + message
        else -> getString(R.string.dive_listen)
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra(QuickActivity.EXTRA_SESSION)
        if (intent?.action == STOP || id.isNullOrBlank()) {
            if (id == null || session.isEmpty() || session == id) end(stopCurrent = false)
            return START_NOT_STICKY
        }
        if (session.isNotEmpty()) {
            openChat()
            return START_NOT_STICKY
        }
        session = id
        val stop = PendingIntent.getService(this, 0, Intent(this, DiveVoiceService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, Notifications.CHANNEL_MONITOR)
            .setSmallIcon(R.drawable.ic_stat_dsh).setContentTitle(getString(R.string.dive_running))
            .setContentIntent(Notifications.openSession(this, id))
            .addAction(0, getString(R.string.dive_stop), stop).setSilent(true).setOngoing(true).build()
        try {
            startForeground(Notifications.ID_DIVE, notification)
        } catch (_: SecurityException) {
            fail(R.string.dive_permission)
            return START_NOT_STICKY
        }
        scope.launch {
            state = store.state(id)
            message = getString(R.string.dive_ready)
            if (state.value.hostId != null || lock.isLocked || ToolGroup.Screen !in settings.current().enabledGroups)
                return@launch fail(R.string.dive_access)
            overlay = DshAccessibilityService.instance?.controlOverlay
            if (overlay?.updateVoice(this@DiveVoiceService) != true) return@launch fail(R.string.dive_access)
            PanelSession.remember(this@DiveVoiceService, id)
            launch {
                settings.settings.first { ToolGroup.Screen !in it.enabledGroups }
                end()
            }
            speech = runCatching { SpeechRecognizer.createSpeechRecognizer(this@DiveVoiceService) }
                .getOrNull() ?: return@launch fail(R.string.dive_unavailable)
            speech?.setRecognitionListener(this@DiveVoiceService)
            reply = DiveReply.resume(state)
            mode = DiveMode(id).also { DiveMode.active.value = it }
            listen()
            state.collect { live ->
                val current = reply ?: return@collect
                if (ending) return@collect
                val answer = current.answer(live)
                if (!current.pending && !utterance.active) mode?.resume()
                val text = if (live.hasPendingRequest) getString(R.string.dive_waiting) else answer
                if (!text.isNullOrBlank()) {
                    message = text.take(100).replace('\n', ' ')
                    overlay?.updateVoice(this@DiveVoiceService)
                }
            }
        }
        return START_NOT_STICKY
    }

    private val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
    }

    private fun listen() {
        if (ending || lock.isLocked) return end()
        try {
            speech?.startListening(request)
        } catch (_: SecurityException) {
            fail(R.string.dive_permission)
        }
    }

    override fun onReadyForSpeech(params: Bundle?) {
        retriedBusy = false
        if (reply == null) message = ""
        overlay?.updateVoice(this)
    }

    private fun recognized(data: Bundle?) =
        data?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()

    override fun onBeginningOfSpeech() = utterance.begin()

    override fun onPartialResults(partialResults: Bundle?) {
        utterance.partial(recognized(partialResults))
        overlay?.updateVoice(this)
    }

    override fun onResults(results: Bundle?) {
        if (ending || lock.isLocked) return end()
        retriedBusy = false
        utterance.finish(recognized(results))
        if (!utterance.active && reply?.pending != true) mode?.resume()
        overlay?.updateVoice(this)
        listen()
    }

    private fun sendVoice(text: String) {
        if (ending || lock.isLocked) return end()
        val current = DiveReply(state.value, text)
        reply = current
        message = text
        overlay?.updateVoice(this)
        scope.launch {
            val sent = try {
                sendLock.withLock {
                    !ending && store.send(session, current.input, now = true, fromDive = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (sent) current.remember(state)
            else if (!ending && reply === current) {
                current.pending = false
                if (!utterance.active) mode?.resume()
                message = getString(R.string.float_error)
                overlay?.updateVoice(this@DiveVoiceService)
            }
        }
    }

    override fun onError(error: Int) {
        if (ending) return
        utterance.finish("")
        if (!utterance.active && reply?.pending != true) mode?.resume()
        overlay?.updateVoice(this)
        val pause = when (error) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 250L
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                if (retriedBusy) return fail(R.string.dive_unavailable)
                retriedBusy = true
                500L
            }
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> return fail(R.string.dive_permission)
            else -> return fail(R.string.dive_unavailable)
        }
        scope.launch { delay(pause); listen() }
    }

    override fun onEndOfSpeech() = Unit
    override fun onRmsChanged(rmsdB: Float) = Unit
    override fun onBufferReceived(buffer: ByteArray?) = Unit
    override fun onEvent(eventType: Int, params: Bundle?) = Unit

    internal fun openChat() = ActivityStarts.start(this,
        Intent(this, QuickActivity::class.java).putExtra(QuickActivity.EXTRA_SESSION, session))

    private fun fail(reason: Int) {
        Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
        end(stopCurrent = false)
    }

    internal fun end(stopCurrent: Boolean = reply != null) {
        if (ending) return
        ending = true
        mode?.leave()
        mode = null
        speech?.destroy()
        speech = null
        overlay?.clearMark(session)
        overlay?.updateVoice(null)
        overlay = null
        scope.coroutineContext.cancelChildren()
        if (stopCurrent) {
            hub.cancelSession(session, "SugarDive ended")
            scope.launch {
                runCatching { store.stop(session) }.onFailure {
                    Toast.makeText(this@DiveVoiceService, R.string.screen_control_stop_unconfirmed, Toast.LENGTH_SHORT).show()
                }
            }
        }
        stopSelf()
    }

    override fun onDestroy() {
        end(stopCurrent = false)
        super.onDestroy()
    }

    companion object {
        private const val STOP = "dive.stop"
        internal val activeSession: String?
            @Composable get() = DiveMode.active.collectAsState().value?.session

        internal fun enter(context: Context, id: String) {
            context.startActivity(Intent(context, DiveVoiceActivity::class.java).putExtra(QuickActivity.EXTRA_SESSION, id))
        }

        internal fun leave(context: Context, id: String) {
            context.startService(Intent(context, DiveVoiceService::class.java).setAction(STOP).putExtra(QuickActivity.EXTRA_SESSION, id))
        }
    }
}

// A mid-turn message is logged at the next model step. Until then the stream belongs to the previous question.
internal class DiveReply(before: SessionLive, val input: String) {
    var pending = true
    private val after = before.events.lastOrNull { it.seq >= 0 }?.seq ?: -1L
    private val previousAttempt = before.assistantPreview?.attemptId
    private var questionSeq: Long? = null

    // Follow the submitted question for the lifetime of its SessionStore flow, never the service.
    companion object {
        private val submitted = WeakHashMap<StateFlow<SessionLive>, DiveReply>()

        fun resume(state: StateFlow<SessionLive>) = submitted[state]?.takeIf { it.matches(state.value, allowPending = true) }
    }

    fun remember(state: StateFlow<SessionLive>) { submitted[state] = this }

    private fun matches(live: SessionLive, allowPending: Boolean = false): Boolean {
        val waiting = allowPending && pending && live.running
        if (live.steers.isNotEmpty()) return waiting && live.steers.last().text == input
        val user = live.events.lastOrNull { it.type == "user/message" && it.data.o("source")?.s("kind") == "user" }
        if (user == null || user.seq <= after) return waiting
        if (questionSeq != null) return user.seq == questionSeq
        if (textOf(user.data["content"]) != input) return false
        questionSeq = user.seq
        return true
    }

    fun answer(live: SessionLive): String? {
        if (!matches(live)) return null
        pending = false
        if (live.running) return live.assistantPreview?.takeUnless { it.attemptId == previousAttempt }?.text
        return AgentStatus.lastTurn(live.events, false)?.let { finalReplyBlocks(it).lastOrNull()?.text }
    }
}

// Android can split one sentence at a short pause. Listen again while the last result settles.
internal class DiveUtterance(
    private val scope: CoroutineScope, private val onStart: () -> Unit = {}, private val send: (String) -> Unit,
) {
    private var confirmed = ""
    private var delivery: Job? = null
    var active = false
        private set
    var preview = ""
        private set

    fun begin() {
        if (!active) onStart()
        active = true
        delivery?.cancel()
    }

    fun partial(text: String) {
        if (text.isNotBlank()) begin()
        preview = when {
            confirmed.isEmpty() -> text
            text.isEmpty() -> confirmed
            Character.isIdeographic(confirmed.last().code) || Character.isIdeographic(text.first().code) -> confirmed + text
            else -> "$confirmed $text"
        }
    }

    fun finish(text: String) {
        if (text.isBlank()) {
            if (delivery?.isActive != true) {
                confirmed = ""
                active = false
            }
            preview = confirmed
            return
        }
        partial(text)
        confirmed = preview
        delivery = scope.launch {
            delay(if (confirmed.last() in "，、,：:…") 1000L else 500L)
            val sentence = confirmed
            confirmed = ""
            preview = ""
            active = false
            send(sentence)
        }
    }
}
