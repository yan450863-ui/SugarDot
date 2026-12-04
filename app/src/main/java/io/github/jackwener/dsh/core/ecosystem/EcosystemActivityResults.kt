package io.github.jackwener.dsh.core.ecosystem

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Singleton
class EcosystemActivityResults @Inject constructor() {
    private var foregroundLaunch: ((Intent) -> Boolean)? = null
    private var pending: CompletableDeferred<ActivityResult>? = null

    fun register(activity: ComponentActivity) {
        val launcher = activity.activityResultRegistry.register(
            "jian-ecosystem", activity, StartActivityForResult(),
        ) { reply ->
            pending?.complete(reply)
            pending = null
        }
        val launch: (Intent) -> Boolean = { intent ->
            if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                launcher.launch(intent)
                true
            } else false
        }
        foregroundLaunch = launch
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                if (foregroundLaunch === launch) foregroundLaunch = null
                if (activity.isFinishing) {
                    pending?.cancel()
                    pending = null
                }
            }
        })
    }

    internal suspend fun request(intent: Intent): ActivityResult = withContext(Dispatchers.Main.immediate) {
        if (pending != null) throw EcosystemActivityUnavailable("Finish the existing request on the phone first.")
        val reply = CompletableDeferred<ActivityResult>()
        pending = reply
        try {
            val launched = withTimeoutOrNull(2_000L) {
                while (foregroundLaunch?.invoke(intent) != true) delay(50)
                true
            }
            if (launched != true) {
                throw EcosystemActivityUnavailable("Open SugarDot on the phone to authorize the request.")
            }
        } catch (failure: RuntimeException) {
            pending = null
            throw failure
        }
        // A late result must still be delivered to this request, never to the next caller.
        withTimeoutOrNull(120_000L) { reply.await() }
            ?: throw EcosystemActivityUnavailable("No authorization result arrived. Check the open request on the phone.")
    }
}

internal class EcosystemActivityUnavailable(message: String) : IllegalStateException(message)
