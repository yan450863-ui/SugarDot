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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.MainActivity
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.CapabilityHub
import io.github.jackwener.dsh.core.capability.LockState
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.core.platform.ActivityStarts
import io.github.jackwener.dsh.core.platform.Notifications
import io.github.jackwener.dsh.core.session.PanelSession
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.session.TurnStatus
import io.github.jackwener.dsh.feature.conversation.ReadAloud
import io.github.jackwener.dsh.feature.conversation.finalReplyBlocks
import io.github.jackwener.dsh.feature.conversation.replySpeech
import io.github.jackwener.dsh.feature.quick.QuickActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

@AndroidEntryPoint
class DiveVoiceService : Service(), RecognitionListener {
    @Inject lateinit var store: SessionStore
    @Inject lateinit var hub: CapabilityHub
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var lock: LockState

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val speaker = ReadAloud(this, scope)
    private var playbackOverlap = false
    private val sendLock = Mutex()
    private var speech: SpeechRecognizer? = null
    private var overlay: ScreenControlOverlay? = null
    private var ending = false
    private var spoken = false
    private val utterance = DiveUtterance(scope, ::sendVoice)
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
            val state = store.state(id)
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
            activeSession = id
            var lastReply = state.value.events.lastOrNull()?.seq ?: -1L
            listen()
            state.collect { live ->
                if (!spoken || ending) return@collect
                val reply = if (!live.running && !live.hasPendingRequest) AgentStatus.lastTurn(live.events, false) else null
                val text = when {
                    live.hasPendingRequest -> getString(R.string.dive_waiting)
                    live.running -> live.assistantPreview?.text
                    else -> reply?.let { finalReplyBlocks(it).lastOrNull()?.text }
                }
                if (!text.isNullOrBlank()) {
                    reply?.diveAnswerSeq(lastReply)?.let { seq ->
                        lastReply = seq
                        if (!utterance.inProgress) speaker.toggle(reply.key) { replySpeech(reply) }
                    }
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
        if (!spoken) message = ""
        overlay?.updateVoice(this)
    }

    private fun recognized(data: Bundle?) =
        data?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()

    override fun onBeginningOfSpeech() {
        playbackOverlap = speaker.active != null
        if (!playbackOverlap) utterance.begin()
    }

    override fun onPartialResults(partialResults: Bundle?) {
        if (playbackOverlap || speaker.active != null) {
            playbackOverlap = true
            return
        }
        utterance.partial(recognized(partialResults))
        overlay?.updateVoice(this)
    }

    override fun onResults(results: Bundle?) {
        if (ending) return
        val text = recognized(results)
        if (lock.isLocked) return end()
        val action = diveAction(text, playbackOverlap || speaker.active != null)
        playbackOverlap = false
        when (action) {
            DiveAction.Stop -> return end(stopCurrent = true)
            DiveAction.Exit -> {
                ActivityStarts.start(this, Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_SESSION, session))
                return end(stopCurrent = false)
            }
            DiveAction.Interrupt -> speaker.stop()
            DiveAction.Ignore -> Unit
            DiveAction.Send -> utterance.finish(text)
        }
        overlay?.updateVoice(this)
        listen()
    }

    private fun sendVoice(text: String) {
        if (ending || lock.isLocked) return end()
        spoken = true
        message = text
        overlay?.updateVoice(this)
        scope.launch {
            try {
                sendLock.withLock {
                    if (!ending && !store.send(session, DIVE_PREFIX + text, now = true))
                        message = getString(R.string.float_error)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = getString(R.string.float_error)
            }
            overlay?.updateVoice(this@DiveVoiceService)
        }
    }

    override fun onError(error: Int) {
        if (ending) return
        playbackOverlap = false
        utterance.finish("")
        overlay?.updateVoice(this)
        when (error) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                scope.launch { delay(250); listen() }
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> fail(R.string.dive_permission)
            else -> fail(R.string.dive_unavailable)
        }
    }

    override fun onEndOfSpeech() = Unit
    override fun onRmsChanged(rmsdB: Float) = Unit
    override fun onBufferReceived(buffer: ByteArray?) = Unit
    override fun onEvent(eventType: Int, params: Bundle?) = Unit

    internal fun openChat() = ActivityStarts.start(this,
        Intent(this, QuickActivity::class.java).putExtra(QuickActivity.EXTRA_SESSION, session))

    private fun fail(reason: Int) {
        Toast.makeText(this, reason, Toast.LENGTH_SHORT).show()
        end()
    }

    internal fun end(stopCurrent: Boolean = spoken) {
        if (ending) return
        ending = true
        activeSession = null
        speaker.close()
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
        end()
        super.onDestroy()
    }

    companion object {
        private const val STOP = "dive.stop"
        internal var activeSession by mutableStateOf<String?>(null)
            private set

        internal fun enter(context: Context, id: String) {
            context.startActivity(Intent(context, DiveVoiceActivity::class.java).putExtra(QuickActivity.EXTRA_SESSION, id))
        }

        internal fun leave(context: Context, id: String) {
            context.startService(Intent(context, DiveVoiceService::class.java).setAction(STOP).putExtra(QuickActivity.EXTRA_SESSION, id))
        }
    }
}

// Android can split one sentence at a short pause. Listen again while the last result settles.
internal class DiveUtterance(private val scope: CoroutineScope, private val send: (String) -> Unit) {
    private var confirmed = ""
    private var delivery: Job? = null
    var preview = ""
        private set
    var inProgress = false
        private set

    fun begin() {
        inProgress = true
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
            if (delivery?.isActive != true) confirmed = ""
            preview = confirmed
            inProgress = confirmed.isNotEmpty()
            return
        }
        partial(text)
        confirmed = preview
        delivery = scope.launch {
            delay(500)
            val sentence = confirmed
            confirmed = ""
            preview = ""
            inProgress = false
            send(sentence)
        }
    }
}

private const val DIVE_PREFIX = "[SugarDive · 主屏] "

internal fun Turn.diveAnswerSeq(after: Long) = user?.takeIf {
    status == TurnStatus.Completed && it.seq > after && it.text.startsWith(DIVE_PREFIX)
}?.seq

internal enum class DiveAction { Send, Interrupt, Ignore, Exit, Stop }

internal fun diveAction(text: String, playing: Boolean): DiveAction {
    val phrase = text.trim().trimEnd('。', '！', '!', '.').lowercase().replace(" ", "")
    return when (phrase) {
        "急停", "停", "停止", "停止操作", "结束语音", "stop", "стоп" -> DiveAction.Stop
        "结束dive", "退出dive", "exitdive", "enddive", "выйтиизdive" -> DiveAction.Exit
        "等一下", "停一下", "pause", "пауза" -> if (playing) DiveAction.Interrupt else DiveAction.Send
        // A recognition spanning our own playback may be the phone's loudspeaker.
        else -> if (playing) DiveAction.Ignore else DiveAction.Send
    }
}
