package io.github.jackwener.dsh.service

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.SpeechRecognizer
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.feature.quick.QuickActivity

/** The microphone service must start from a visible activity, including launches from the ball. */
class DiveVoiceActivity : ComponentActivity() {
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (!it) fail(R.string.dive_permission) else if (lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED) begin()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when {
            DshAccessibilityService.instance == null -> fail(R.string.dive_access)
            !SpeechRecognizer.isRecognitionAvailable(this) -> fail(R.string.dive_unavailable)
            savedInstanceState == null && !granted() -> permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onResume() {
        super.onResume()
        if (granted()) begin()
    }

    private fun begin() {
        if (isFinishing) return
        val id = intent.getStringExtra(QuickActivity.EXTRA_SESSION) ?: return finish()
        runCatching {
            startForegroundService(Intent(this, DiveVoiceService::class.java).putExtra(QuickActivity.EXTRA_SESSION, id))
        }.onFailure { fail(R.string.dive_unavailable) }
        finish()
    }

    private fun granted() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun fail(message: Int) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        finish()
    }
}
