package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.IconBtn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

internal class ReadAloud(private val context: Context, private val scope: CoroutineScope) {
    private val handler = Handler(Looper.getMainLooper())
    private val preferences = context.getSharedPreferences("reply_read_aloud", Context.MODE_PRIVATE)
    private var engine: TextToSpeech? = null
    private var initializing = false
    private var engineGeneration = 0L
    private var request = 0L
    private var prepare: Job? = null
    private var timeout: Runnable? = null
    private var ready: ((TextToSpeech?) -> Unit)? = null
    private var chunks = emptyList<String>()
    private var index = 0
    var active by mutableStateOf<String?>(null)
        private set

    fun toggle(key: String, text: () -> String) {
        val wasActive = active == key
        stop()
        if (wasActive) return
        active = key
        val token = request
        prepare = scope.launch {
            val plain = withContext(Dispatchers.Default) { speechPlainText(text()) }
            if (token != request) return@launch
            if (plain.isBlank()) {
                fail(R.string.read_aloud_empty)
                return@launch
            }
            withEngine { speaker ->
                if (token != request) return@withEngine
                if (speaker == null) {
                    fail(R.string.read_aloud_engine_unavailable)
                    return@withEngine
                }
                val voices = offlineVoices(speaker)
                val preferred = preference(speaker)
                val defaultVoice = runCatching { speaker.defaultVoice?.name }.getOrNull()
                val choices = speechVoiceCandidates(voices, preferred, defaultVoice, speechLocale(plain))
                if (choices.none { runCatching { speaker.setVoice(it) == TextToSpeech.SUCCESS }.getOrDefault(false) }) {
                    fail(R.string.read_aloud_voice_unavailable)
                    return@withEngine
                }
                chunks = speechChunks(plain, TextToSpeech.getMaxSpeechInputLength().coerceIn(2, 1200))
                speakNext(speaker)
            }
        }
    }

    fun loadVoices(callback: (List<Voice>?, String?) -> Unit) = withEngine { speaker ->
        if (speaker == null) callback(null, null) else callback(offlineVoices(speaker), preference(speaker))
    }

    fun selectVoice(voice: Voice?) {
        val speaker = engine ?: return
        preferences.edit().putString("voice:${speaker.defaultEngine}", voice?.name).apply()
    }

    private fun preference(speaker: TextToSpeech) = preferences.getString("voice:${speaker.defaultEngine}", null)

    private fun offlineVoices(speaker: TextToSpeech): List<Voice> = runCatching {
        speaker.voices.orEmpty().filter { !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
            .sortedWith(compareBy<Voice> { it.locale.language == "und" }.thenBy { it.locale.displayName }.thenBy { it.name })
    }.getOrDefault(emptyList())

    private fun withEngine(callback: (TextToSpeech?) -> Unit) {
        if (!initializing && engine != null) {
            callback(engine)
            return
        }
        ready = callback
        if (initializing) return
        val generation = ++engineGeneration
        initializing = true
        timeout = Runnable { initialized(generation, TextToSpeech.ERROR) }.also { handler.postDelayed(it, 8_000) }
        try {
            engine = TextToSpeech(context) { status -> handler.post { initialized(generation, status) } }
        } catch (_: RuntimeException) {
            initialized(generation, TextToSpeech.ERROR)
        }
    }

    private fun initialized(generation: Long, status: Int) {
        if (!initializing || generation != engineGeneration) return
        initializing = false
        timeout?.let(handler::removeCallbacks)
        timeout = null
        val callback = ready
        ready = null
        val speaker = engine
        val listenerSet = status == TextToSpeech.SUCCESS && speaker != null && runCatching {
            speaker.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) { handler.post {
                    if (engine === speaker && active != null && utteranceId == utterance()) {
                        index++
                        speakNext(speaker)
                    }
                } }
                @Deprecated("Android also calls the legacy callback")
                override fun onError(utteranceId: String?) = playbackFailed(utteranceId)
                override fun onError(utteranceId: String?, errorCode: Int) = playbackFailed(utteranceId)
                override fun onStop(utteranceId: String?, interrupted: Boolean) { handler.post {
                    if (engine === speaker && active != null && utteranceId == utterance()) stop()
                } }
                private fun playbackFailed(utteranceId: String?) { handler.post {
                    if (engine === speaker && active != null && utteranceId == utterance()) fail(R.string.read_aloud_failed)
                } }
            }) == TextToSpeech.SUCCESS
        }.getOrDefault(false)
        if (!listenerSet) {
            engine = null
            runCatching { speaker?.shutdown() }
        }
        callback?.invoke(engine)
    }

    private fun utterance() = "reply/$request/$index"

    private fun speakNext(speaker: TextToSpeech) {
        val chunk = chunks.getOrNull(index)
        if (chunk == null) stop()
        else if (runCatching { speaker.speak(chunk, TextToSpeech.QUEUE_FLUSH, null, utterance()) }.getOrNull() != TextToSpeech.SUCCESS)
            fail(R.string.read_aloud_failed)
    }

    private fun fail(message: Int) {
        stop()
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    fun stop() {
        request++
        prepare?.cancel()
        prepare = null
        active = null
        chunks = emptyList()
        index = 0
        if (!initializing) runCatching { engine?.stop() }
    }

    fun close() {
        stop()
        engineGeneration++
        handler.removeCallbacksAndMessages(null)
        initializing = false
        ready = null
        timeout = null
        runCatching { engine?.shutdown() }
        engine = null
    }
}

private fun speechVoiceCandidates(voices: List<Voice>, preferred: String?, default: String?, locale: Locale): List<Voice> {
    val selected = voices.firstOrNull { it.name == preferred }
    val language = voices.filter { it.locale.language == locale.language }
        .sortedWith(compareByDescending<Voice> { it.locale == locale }.thenByDescending { it.name == default }.thenByDescending { it.quality })
    return (listOfNotNull(selected) + language).distinctBy { it.name }
}

@Composable
internal fun rememberReadAloud(owner: Any): ReadAloud {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val speaker = remember(context, owner) { ReadAloud(context, scope) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { speaker.stop() }
    DisposableEffect(speaker) { onDispose { speaker.close() } }
    return speaker
}

@Composable
internal fun ReadAloudButton(speaker: ReadAloud, key: String, size: Dp = 36.dp, text: () -> String) {
    val reading = speaker.active == key
    IconBtn(if (reading) R.drawable.dsw_stop_fill else R.drawable.dsw_speaker_outline,
        { speaker.toggle(key, text) }, size = size, iconSize = 16.dp,
        tint = if (reading) Dsh.colors.brandPrimary else Dsh.colors.labelTertiary,
        contentDescription = stringResource(if (reading) R.string.read_aloud_stop else R.string.read_aloud))
}
