package io.github.jackwener.dsh.feature.extensions

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.MainActivity
import io.github.jackwener.dsh.core.extensions.AgentsAnywhereConnection
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class AgentsAnywhereCallbackActivity : ComponentActivity() {
    @Inject lateinit var connection: AgentsAnywhereConnection

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val callback = intent.data?.takeIf { intent.action == Intent.ACTION_VIEW }?.let(connection::receive)
        if (callback == null) {
            finish()
            return
        }
        lifecycleScope.launch {
            try {
                callback()
                startActivity(Intent(this@AgentsAnywhereCallbackActivity, MainActivity::class.java))
            } finally {
                finish()
            }
        }
    }
}
