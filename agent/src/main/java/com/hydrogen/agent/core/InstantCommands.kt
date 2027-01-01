package com.hydrogen.agent.core

/** Simple commands that don't need a model: they run at once. Anything more goes to the agent. */
object InstantCommands {
    private val fillers = Regex("^(hello|hey|hi|ok|okay|please|hydrogen|jarvis|zara|yaar|bhai)\\s+")
    private val openEnglish = Regex("^(?:open|launch|start)\\s+(.+?)(?:\\s+app)?$")
    private val openHindi = Regex(
        "^(.+?)(?:\\s+app)?\\s+(?:kholo|khol do|khol de|khol|open karo|open kar do|open kardo|chalao|chala do|" +
            "start karo|खोलो|खोल दो|चलाओ|ओपन करो)$",
    )
    private val compound = Regex("\\b(and|then|aur|phir)\\b|[,&]|\\sऔर\\s")

    private val hindiNames = mapOf(
        "यूट्यूब" to "youtube", "व्हाट्सएप" to "whatsapp", "व्हाट्सऐप" to "whatsapp", "वॉट्सऐप" to "whatsapp",
        "इंस्टाग्राम" to "instagram", "फेसबुक" to "facebook", "कैमरा" to "camera", "सेटिंग" to "settings",
        "सेटिंग्स" to "settings", "गूगल" to "google", "क्रोम" to "chrome", "मैप" to "maps", "गैलरी" to "gallery",
    )

    private val commands: Map<String, Action> = buildMap {
        for (words in listOf("back", "go back", "peeche", "peeche jao", "wapas jao", "वापस जाओ")) put(words, Action.Press(Key.BACK))
        for (words in listOf("home", "go home", "home screen", "home jao", "होम")) put(words, Action.Press(Key.HOME))
        for (words in listOf("scroll down", "scroll", "neeche", "neeche karo", "niche karo", "neeche scroll karo", "नीचे करो")) {
            put(words, Action.Scroll(Direction.DOWN, null))
        }
        for (words in listOf("scroll up", "upar", "upar karo", "upar scroll karo", "ऊपर करो")) {
            put(words, Action.Scroll(Direction.UP, null))
        }
    }

    fun parse(task: String): Action? {
        var text = task.trim().lowercase().trimEnd('.', '!', '?', '।').replace(Regex("\\s+"), " ")
        while (true) {
            val shorter = text.replace(fillers, "")
            if (shorter == text) break
            text = shorter
        }
        commands[text]?.let { return it }
        if (compound.containsMatchIn(text)) return null
        val name = (openEnglish.find(text) ?: openHindi.find(text))?.groupValues?.get(1)?.trim() ?: return null
        return Action.OpenApp(hindiNames[name] ?: name)
    }
}
