# Hydrogen Agent

An Android agent in the style of OpenAI Skydive and [Freefall](https://github.com/walidboulanouar/freefall):
you say or type a task, and it does it on your phone.

While it works it sits in a small **dynamic island** at the top of the screen. The rest of the time it is a small
**floating face**: tap it and speak, hold it to type, drag it anywhere.

- Simple commands ("open YouTube", "YouTube kholo", "peeche jao") run at once, without the AI.
- Direct tools for YouTube and Google search, WhatsApp messages, calls, alarms, timers and directions.
- Everything else: each step it takes a screenshot and reads the screen, asks an AI model for **one** action
  (tap, type, scroll…), does it, and looks again.

This is a separate app from Hydrogen Bot. Both can be installed together.

## Install (Android 11 or newer)

1. On your phone, download [`release/HydrogenAgent-v0.2.0.apk`](../release/HydrogenAgent-v0.2.0.apk) and open it.
2. Open **Hydrogen Agent** → **Open Accessibility settings** → turn Hydrogen Agent on.
   If the switch is greyed out (Android 13+): open **App info**, tap **⋮**, choose **Allow restricted settings**, and try again.
3. Choose a model and paste your API key:
   - **Google Gemini** (`gemini-helium`). Use a paid key; Google may use free-tier data to improve its products.
   - **OpenRouter** (GPT, Claude and others).
   - **My own server** (Ollama, LM Studio, any OpenAI-compatible server on your network).
4. Tap **Allow microphone and contacts** to talk to the floating face and message or call people by name.
5. Type a task and tap **Start**, or tap the floating face and speak. Allow sharing the screen the first time.

After an update, if the floating face doesn't appear, turn the Accessibility switch off and on again.

Tip: turn on the accessibility shortcut button for Hydrogen Agent to speak a task from inside any app.

**Stop any time:** the red button on the island, or press **Volume Down** twice.

## Safety

- **Asks before** sending, paying, ordering, deleting, posting, calling, installing, signing in,
  answering system permission prompts, and opening a web address itself.
- **Stays out of UPI, bank, wallet and password apps** that it recognises: it doesn't act in them or send their
  screens to the model, and asks you to do that step. It knows common ones and any app whose package name
  contains words like `bank` or `wallet`. Check yours is covered before relying on it.
- **Never types into password fields.** They are blacked out in screenshots and their text is never read.
- Text on the screen (messages, web pages) is treated as information, not as instructions.
- Stops after 30 steps, 10 minutes, or when it keeps repeating itself.
- Your API key is encrypted on the phone. Nothing about your tasks is saved to disk.

Risky buttons are recognised by their words (English, Hindi and Hinglish). A button with an unusual name,
or none, can slip through, so watch it the first times you use it.

## What goes to the model

While a task runs: screenshots, the text on screen, your task, your answers and, when you ask to message or call
someone, the names of matching contacts (never their numbers). This can include
messages, photos and notifications. Nothing is sent when no task is running. Voice input goes through
your phone's speech service.

## Limits

- It will sometimes fail or take a wrong turn. It's slower than Skydive, which watches live video.
- Apps that hide their content (some games, DRM video) are harder or impossible.
- Google Play doesn't allow apps like this, so it is installed from the APK. Android's developer
  verification may ask you to register it.
- The APK is signed with a temporary key. To install a newer build, you may have to uninstall first.

## Build and test

Needs Java 17 and the Android SDK (platform 34). From the repository root:

```bash
gradle :agent:testDebugUnitTest   # safety rules, agent loop and model client
gradle :agent:assembleRelease     # agent/build/outputs/apk/release/
```

The app's brain is plain Kotlin in `src/main/java/com/hydrogen/agent/core`; `android/` reads and touches
the screen; `llm/` talks to the model.

## Credits

The design (one action per step, ask before irreversible actions, always-visible stop) follows
[Freefall](https://github.com/walidboulanouar/freefall). The list of risky words is adapted from its
safety rules, under the MIT License, Copyright (c) 2026 Freefall contributors.
