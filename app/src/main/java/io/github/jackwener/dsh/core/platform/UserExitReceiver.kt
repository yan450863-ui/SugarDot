package io.github.jackwener.dsh.core.platform

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.jackwener.dsh.DshApp
import io.github.jackwener.dsh.service.FloatingBallService
import kotlinx.coroutines.*

class UserExitReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!AutoStart.stopped(context)) return
        val app = context.applicationContext as DshApp
        FloatingBallService.setEnabled(app, false)
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try { app.engine.get().stopAfterExit() } finally { pending.finish() }
        }
    }
}
