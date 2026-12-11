package io.github.jackwener.dsh.localmodel

import java.io.IOException

internal data class EngineExit(val code: Int, val outputError: String? = null)

// Android closes Process pipes from another thread when a child is stopped.
// The resulting InterruptedIOException belongs to this child, not the app.
internal fun monitorEngineProcess(child: Process, onLine: (String) -> Unit): EngineExit {
    var outputError: String? = null
    try {
        child.inputStream.bufferedReader().useLines { lines -> lines.forEach(onLine) }
    } catch (exception: IOException) {
        outputError = exception.message ?: exception.javaClass.simpleName
        if (child.isAlive) child.destroyForcibly()
    }
    return EngineExit(child.waitFor(), outputError)
}
