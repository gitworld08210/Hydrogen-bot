package com.hydrogen.agent.ui

import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.hydrogen.agent.app.AgentController
import com.hydrogen.agent.app.Settings

/** Opened by the accessibility button: listen, then act on whatever app is underneath. */
class VoiceActivity : ComponentActivity() {
    private val speech = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val task = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        finish()
        if (task != null) {
            AgentController.start(applicationContext, task, goHome = false)?.let {
                Toast.makeText(applicationContext, it, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = Settings(this)
        if (settings.problem() != null || !settings.hasConsent()) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }
        if (savedInstanceState != null) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        runCatching { speech.launch(intent) }.onFailure {
            Toast.makeText(this, "No speech recognition on this phone.", Toast.LENGTH_LONG).show()
            finish()
        }
    }
}
