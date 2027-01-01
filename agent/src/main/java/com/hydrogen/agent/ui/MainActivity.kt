package com.hydrogen.agent.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.hydrogen.agent.R
import com.hydrogen.agent.android.AgentAccessibilityService
import com.hydrogen.agent.app.AgentController
import com.hydrogen.agent.app.Settings
import com.hydrogen.agent.llm.Provider
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = Settings(this)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    Home(settings)
                }
            }
        }
    }
}

@Composable
private fun ComponentActivity.Home(settings: Settings) {
    val state by AgentController.state.collectAsState()
    var serviceOn by remember { mutableStateOf(AgentAccessibilityService.instance != null) }
    var task by remember { mutableStateOf("") }
    var askConsent by remember { mutableStateOf(false) }
    var showModel by remember { mutableStateOf(settings.problem() != null) }

    LaunchedEffect(Unit) {
        while (true) {
            serviceOn = AgentAccessibilityService.instance != null
            delay(1000)
        }
    }

    fun run() {
        if (settings.problem() == null && !settings.hasConsent()) {
            askConsent = true
            return
        }
        AgentController.start(this, task, goHome = true)?.let {
            Toast.makeText(this, it, Toast.LENGTH_LONG).show()
        }
    }

    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let {
            task = it
            run()
        }
    }

    Column(
        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Image(
                painter = painterResource(R.drawable.agent_face),
                contentDescription = null,
                modifier = Modifier.size(72.dp).clip(CircleShape).background(colorResource(R.color.face_background)),
            )
            Spacer(Modifier.width(12.dp))
            Text("Hydrogen Agent", style = MaterialTheme.typography.headlineMedium)
        }

        if (!serviceOn) SetupCard()
        PermissionCard()

        if (showModel) {
            ModelCard(settings) { showModel = false }
        } else {
            OutlinedButton(onClick = { showModel = true }) {
                Text("Model: ${settings.model(settings.provider)}")
            }
        }

        OutlinedTextField(
            value = task,
            onValueChange = { task = it },
            label = { Text("What should I do?") },
            placeholder = { Text("Send “I'm on my way” to Mom on WhatsApp") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (state.running) {
                Button(onClick = { AgentController.stop() }) { Text("Stop") }
            } else {
                Button(onClick = { run() }, enabled = serviceOn) { Text("Start") }
            }
            Spacer(Modifier.width(12.dp))
            OutlinedButton(
                enabled = serviceOn && !state.running,
                onClick = {
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    runCatching { speech.launch(intent) }.onFailure {
                        Toast.makeText(this@Home, "No speech recognition on this phone.", Toast.LENGTH_LONG).show()
                    }
                },
            ) { Text("🎤 Speak") }
        }
        Text("Stop any time: the Stop button on screen, or press Volume Down twice.", style = MaterialTheme.typography.bodySmall)
        BubbleSwitch(settings)

        if (state.log.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    state.log.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
    }

    if (askConsent) {
        AlertDialog(
            onDismissRequest = { askConsent = false },
            title = { Text("Share your screen?") },
            text = {
                Text(
                    "While a task runs, screenshots and screen text go to ${settings.recipient()}. " +
                        "That can include messages, photos and notifications. " +
                        "Payment, bank and password apps it recognises are never sent, and password fields are blacked out. " +
                        "If you ask to message or call someone, matching contact names can be sent too.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    settings.giveConsent()
                    askConsent = false
                    run()
                }) { Text("Allow") }
            },
            dismissButton = { TextButton(onClick = { askConsent = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ComponentActivity.PermissionCard() {
    val wanted = listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS)
    fun missing() = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    var needed by remember { mutableStateOf(missing()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        needed = missing()
    }
    if (needed.isEmpty()) return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("Talk to the floating face, and message or call by name.")
            Spacer(Modifier.height(8.dp))
            Button(onClick = { launcher.launch(needed.toTypedArray()) }) { Text("Allow microphone and contacts") }
        }
    }
}

@Composable
private fun BubbleSwitch(settings: Settings) {
    var on by remember { mutableStateOf(settings.showBubble) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(checked = on, onCheckedChange = {
            on = it
            settings.showBubble = it
            AgentAccessibilityService.instance?.island?.let { island -> if (it) island.showBubble() else island.hideBubble() }
        })
        Spacer(Modifier.width(8.dp))
        Text("Floating face (tap to speak, hold to type)")
    }
}

@Composable
private fun ComponentActivity.SetupCard() {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("Turn on phone control", style = MaterialTheme.typography.titleMedium)
            Text("Hydrogen needs Accessibility to read the screen and tap for you. It only acts while a task runs.")
            Spacer(Modifier.height(8.dp))
            Button(onClick = { startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) {
                Text("Open Accessibility settings")
            }
            Text(
                "Switch greyed out? Open App info, tap ⋮, then “Allow restricted settings”.",
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = {
                startActivity(
                    Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")),
                )
            }) { Text("Open App info") }
        }
    }
}

@Composable
private fun ModelCard(settings: Settings, onSaved: () -> Unit) {
    var provider by remember { mutableStateOf(settings.provider) }
    var key by remember(provider) { mutableStateOf("") }
    var model by remember(provider) { mutableStateOf(settings.model(provider)) }
    var url by remember(provider) { mutableStateOf(settings.baseUrl(provider)) }
    var speak by remember { mutableStateOf(settings.speakReplies) }
    val hasKey = remember(provider) { settings.apiKey(provider).isNotBlank() }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("AI model", style = MaterialTheme.typography.titleMedium)
            Provider.entries.forEach { option ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = option == provider, onClick = { provider = option })
                    Text(option.title)
                }
            }
            if (provider == Provider.CUSTOM) {
                OutlinedTextField(
                    url,
                    { url = it },
                    label = { Text("Server address") },
                    keyboardOptions = asTyped(KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            OutlinedTextField(
                value = key,
                onValueChange = { key = it },
                label = { Text(if (hasKey) "API key (saved, type to replace)" else "API key") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = asTyped(KeyboardType.Password),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                model,
                { model = it },
                label = { Text("Model") },
                keyboardOptions = asTyped(KeyboardType.Ascii),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (provider == Provider.GEMINI) {
                Text(
                    "Use a paid Gemini key: Google may use free-tier data to improve its products.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = speak, onCheckedChange = { speak = it })
                Spacer(Modifier.width(8.dp))
                Text("Speak the answer")
            }
            Button(onClick = {
                settings.provider = provider
                settings.setModel(provider, model)
                if (provider == Provider.CUSTOM) settings.setCustomUrl(url)
                if (key.isNotBlank()) settings.setApiKey(provider, key)
                settings.speakReplies = speak
                onSaved()
            }) { Text("Save") }
        }
    }
}

/** No autocorrect or capital letters: these fields must be exact. */
private fun asTyped(type: KeyboardType) =
    KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrect = false, keyboardType = type)
