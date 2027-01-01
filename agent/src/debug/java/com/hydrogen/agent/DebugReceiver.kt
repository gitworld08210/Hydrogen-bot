package com.hydrogen.agent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.hydrogen.agent.android.AgentAccessibilityService
import com.hydrogen.agent.app.AgentController
import com.hydrogen.agent.app.Settings
import com.hydrogen.agent.llm.Provider

/** adb shell am broadcast -n com.hydrogen.agent/.DebugReceiver -a com.hydrogen.agent.DEBUG_RUN --es url ... --es task ... */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == "com.hydrogen.agent.DEBUG_LISTEN") {
            // Shows the listening island with sample words; emulators have no speech recognizer.
            val island = AgentAccessibilityService.instance?.island ?: return
            island.listening(onCancel = island::close)
            island.level(7f)
            island.heard(intent.getStringExtra("heard").orEmpty())
            return
        }
        val settings = Settings(context)
        settings.provider = Provider.CUSTOM
        intent.getStringExtra("url")?.let(settings::setCustomUrl)
        settings.setModel(Provider.CUSTOM, intent.getStringExtra("model") ?: "test")
        settings.speakReplies = false
        settings.giveConsent()
        val error = AgentController.start(context, intent.getStringExtra("task").orEmpty(), goHome = true)
        Log.i("HydrogenAgent", "debug start: ${error ?: "ok"}")
    }
}
