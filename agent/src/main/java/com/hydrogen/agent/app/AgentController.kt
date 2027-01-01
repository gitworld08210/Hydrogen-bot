package com.hydrogen.agent.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.Log
import android.widget.Toast
import com.hydrogen.agent.BuildConfig
import com.hydrogen.agent.android.AgentAccessibilityService
import com.hydrogen.agent.core.Agent
import com.hydrogen.agent.core.Outcome
import com.hydrogen.agent.core.SafetyGate
import com.hydrogen.agent.llm.ChatClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.Locale

/** Runs one task at a time and keeps the log the app shows. Nothing is written to disk. */
object AgentController {
    data class State(val running: Boolean = false, val log: List<String> = emptyList())

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val main = Handler(Looper.getMainLooper())
    private var job: Job? = null
    private var speaker: TextToSpeech? = null

    /** Returns why the task can't start, or null once it is running. */
    @Synchronized
    fun start(context: Context, task: String, goHome: Boolean): String? {
        if (job?.isActive == true) return "Already working on a task."
        if (task.isBlank()) return "Say or type a task."
        val service = AgentAccessibilityService.instance ?: return "Turn on phone control for Hydrogen Agent first."
        val settings = Settings(context)
        settings.problem()?.let { return it }
        if (!settings.hasConsent()) return "Open Hydrogen Agent and allow sharing the screen first."

        val provider = settings.provider
        val model = ChatClient(settings.baseUrl(provider), settings.apiKey(provider), settings.model(provider), provider.extras())
        val agent = Agent(service, model, service, SafetyGate(context.packageName), log = { line ->
            add(line)
            // Posted, not launched, so it can't run after the overlay is removed at the end.
            main.post { service.showStatusNow(line) }
        })
        val appContext = context.applicationContext

        mutableState.value = State(running = true, log = listOf("Task: $task"))
        job = scope.launch {
            var outcome: Outcome? = null
            try {
                service.showStatus("Thinking…")
                if (goHome) service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                delay(800)
                outcome = withTimeout(TASK_TIMEOUT) { agent.run(task) }
            } catch (e: TimeoutCancellationException) {
                outcome = Outcome(false, "Stopped: the task took more than 10 minutes.")
            } catch (e: CancellationException) {
                add("Stopped.")
                throw e
            } catch (e: Exception) {
                outcome = Outcome(false, e.message ?: "Something went wrong.")
            } finally {
                withContext(NonCancellable) { service.removeOverlay() }
                outcome?.let {
                    add((if (it.success) "✓ " else "✗ ") + it.summary)
                    announce(appContext, it.summary, settings.speakReplies)
                }
                mutableState.update { it.copy(running = false) }
            }
        }
        return null
    }

    fun stop() {
        job?.cancel()
    }

    private fun add(line: String) {
        if (BuildConfig.DEBUG) Log.i("HydrogenAgent", line)
        mutableState.update { it.copy(log = (it.log + line).takeLast(200)) }
    }

    private fun announce(context: Context, text: String, speak: Boolean) {
        main.post {
            Toast.makeText(context, text, Toast.LENGTH_LONG).show()
            if (!speak) return@post
            val language = if (text.any { it in '\u0900'..'\u097F' }) Locale("hi", "IN") else Locale.getDefault()
            fun say(engine: TextToSpeech) {
                engine.language = language
                engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "result")
            }
            val current = speaker
            if (current != null) {
                say(current)
            } else {
                var created: TextToSpeech? = null
                created = TextToSpeech(context) { status ->
                    if (status == TextToSpeech.SUCCESS) created?.let(::say)
                }
                speaker = created
            }
        }
    }

    private const val TASK_TIMEOUT = 10 * 60_000L
}
