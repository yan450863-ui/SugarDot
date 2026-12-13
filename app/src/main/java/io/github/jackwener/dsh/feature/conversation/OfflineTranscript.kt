package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.InputStream
import java.net.URL
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import javax.net.ssl.HttpsURLConnection

internal object OfflineTranscript {
    const val name = "vosk-model-small-cn-0.22"
    private const val checksum = "3af8b0e7e0f835ae9d414ce5df580237a3cfb08d586c9fbbb0f7ff29ad5b14ba"
    private const val maxBytes = 43_898_754L
    private val gate = Mutex()
    private fun modelPath(context: Context) = File(context.noBackupFilesDir,name)
    fun available(context: Context) = File(modelPath(context),"am/final.mdl").isFile

    suspend fun install(context: Context, from: Uri?, progress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        gate.withLock {
            if (available(context)) return@withLock
            val file = File.createTempFile("audio-dict-", ".zip",context.cacheDir)
            val staging = File(context.noBackupFilesDir, "${name}.tmp")
            try {
                if (from != null) requireNotNull(context.contentResolver.openInputStream(from)).use { download(it,file,progress) }
                else {
                    val conn = URL("https://alphacephei.com/vosk/models/$name.zip").openConnection() as HttpsURLConnection
                    conn.connectTimeout = 15000
                    conn.readTimeout = 20000
                    try {
                        check(conn.responseCode == 200)
                        conn.inputStream.use { download(it,file,progress) }
                    } finally { conn.disconnect() }
                }
                if (staging.isDirectory) check(staging.deleteRecursively())
                check(staging.mkdir())
                ZipInputStream(file.inputStream().buffered()).use { zip ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val entry = zip.nextEntry ?: break
                        require(entry.name.startsWith("$name/"))
                        if (entry.isDirectory) continue
                        val out = File(staging,entry.name.removePrefix("$name/"))
                        require(out.canonicalPath.startsWith(staging.canonicalPath + File.separator))
                        out.parentFile?.mkdirs()
                        out.outputStream().use { zip.copyTo(it) }
                    }
                }
                check(File(staging,"am/final.mdl").isFile && staging.renameTo(modelPath(context)))
            } finally {
                file.delete()
                staging.deleteRecursively()
            }
        }
    }

    private suspend fun download(input: InputStream, file: File, progress: (Int) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        val buf = ByteArray(64*1024)
        file.outputStream().buffered().use { out ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                bytes += n
                require(bytes <= maxBytes)
                digest.update(buf,0,n)
                out.write(buf,0,n)
                progress((bytes * 100 / maxBytes).toInt())
            }
        }
        require(bytes == maxBytes && digest.digest().joinToString("") { "%02x".format(it) } == checksum)
    }

    suspend fun recognize(context: Context, uri: Uri, progress: (Int) -> Unit): String = withContext(Dispatchers.IO) {
        gate.withLock {
            val output = StringBuilder()
            fun collect(json: String) {
                val text = Json.parseToJsonElement(json).jsonObject["text"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (text.isNotBlank()) output.appendLine(text.replace(Regex("(?<=[\\p{IsHan}]) +(?=[\\p{IsHan}])"),""))
                require(output.length <= 100_000)
            }
            Model(modelPath(context).path).use { model ->
                Recognizer(model,16000f).use { recognizer ->
                    decodeAudio(context,uri,progress) { pcm, length ->
                        if (recognizer.acceptWaveForm(pcm,length)) collect(recognizer.result)
                    }
                    collect(recognizer.finalResult)
                }
            }
            output.toString().trim()
        }
    }
}

/** Stream decoded frames to the recognizer without buffering a second copy of the recording. */
private suspend fun decodeAudio(context: Context, uri: Uri, progress: (Int) -> Unit, consume: (ShortArray,Int) -> Unit) {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        extractor.setDataSource(context,uri,null)
        val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        val decoder = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
        codec = decoder
        decoder.configure(format,null,null,0)
        decoder.start()
        val info = MediaCodec.BufferInfo()
        var end = false
        var stalls = 0
        var converter: Mono16k? = null
        val pcm = ShortArray(4000)
        var pos = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!end) {
                val input = decoder.dequeueInputBuffer(10_000)
                if (input >= 0) {
                    val size = extractor.readSampleData(requireNotNull(decoder.getInputBuffer(input)),0)
                    end = size < 0
                    decoder.queueInputBuffer(input,0,size.coerceAtLeast(0),if (end) 0 else extractor.sampleTime,
                        if (end) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    if (!end) extractor.advance()
                }
            }
            val index = decoder.dequeueOutputBuffer(info,10_000)
            if (index < 0) { check(++stalls < 500); continue }
            stalls = 0
            if (info.size > 0) {
                val out = decoder.getOutputFormat(index)
                val rate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val channels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                require(channels in 1..8)
                val floats = out.containsKey(MediaFormat.KEY_PCM_ENCODING) && out.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                val buffer = requireNotNull(decoder.getOutputBuffer(index)).order(ByteOrder.LITTLE_ENDIAN)
                val mix = converter?.takeIf { it.rate == rate } ?: Mono16k(rate).also { converter = it }
                while (buffer.remaining() >= channels * (if (floats) 4 else 2)) {
                    var sample = 0
                    repeat(channels) { sample += if (floats) (buffer.float.coerceIn(-1f,1f) * 32767).toInt() else buffer.short.toInt() }
                    mix.push(sample/channels) {
                        pcm[pos++] = it
                        if (pos == pcm.size) { consume(pcm,pos); pos = 0 }
                    }
                }
                if (duration > 0) progress((info.presentationTimeUs.toDouble()/duration*100).toInt().coerceIn(0,99))
            }
            decoder.releaseOutputBuffer(index,false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        if (pos > 0) consume(pcm,pos)
    } finally { codec?.release(); extractor.release() }
}

internal class Mono16k(val rate: Int) {
    init { require(rate in 8000..192000) }
    private var phase = 0
    private var sum = 0L
    fun push(sample: Int, emit: (Short) -> Unit) {
        var remaining = 16000
        while (remaining > 0) {
            val portion = minOf(rate-phase,remaining)
            sum += sample.toLong()*portion
            phase += portion
            remaining -= portion
            if (phase == rate) { emit((sum/rate).toShort()); phase = 0; sum = 0 }
        }
    }
}
