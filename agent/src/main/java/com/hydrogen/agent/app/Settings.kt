package com.hydrogen.agent.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.hydrogen.agent.llm.Provider
import com.hydrogen.agent.llm.ServerAddress
import java.net.URI
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** User choices. API keys are encrypted with a key that never leaves the Android Keystore. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("agent", Context.MODE_PRIVATE)

    var provider: Provider
        get() = Provider.entries.firstOrNull { it.name == prefs.getString("provider", null) } ?: Provider.GEMINI
        set(value) = prefs.edit().putString("provider", value.name).apply()

    var showBubble: Boolean
        get() = prefs.getBoolean("bubble", true)
        set(value) = prefs.edit().putBoolean("bubble", value).apply()

    var bubbleLeft: Boolean
        get() = prefs.getBoolean("bubble_left", false)
        set(value) = prefs.edit().putBoolean("bubble_left", value).apply()

    /** Where the floating face rests, as a fraction of the screen height. */
    var bubbleHeight: Float
        get() = prefs.getFloat("bubble_height", 0.35f)
        set(value) = prefs.edit().putFloat("bubble_height", value).apply()

    var speakReplies: Boolean
        get() = prefs.getBoolean("speak", true)
        set(value) = prefs.edit().putBoolean("speak", value).apply()

    fun model(provider: Provider): String =
        provider.modelId(prefs.getString("model_${provider.name}", null) ?: provider.defaultModel)

    fun setModel(provider: Provider, model: String) =
        prefs.edit().putString("model_${provider.name}", provider.modelId(model)).apply()

    fun baseUrl(provider: Provider): String =
        if (provider == Provider.CUSTOM) prefs.getString("custom_url", null) ?: provider.defaultBaseUrl
        else provider.defaultBaseUrl

    fun setCustomUrl(url: String) = prefs.edit().putString("custom_url", url.trim()).apply()

    fun apiKey(provider: Provider): String = prefs.getString("key_${provider.name}", null)?.let(::decrypt).orEmpty()

    fun setApiKey(provider: Provider, key: String) {
        val editor = prefs.edit()
        if (key.isBlank()) editor.remove("key_${provider.name}") else editor.putString("key_${provider.name}", encrypt(key.trim()))
        editor.apply()
    }

    /** Where the screen is sent, for the consent question. */
    fun recipient(): String = runCatching { URI(baseUrl(provider)).host }.getOrNull() ?: baseUrl(provider)

    fun hasConsent(): Boolean = prefs.getStringSet("consent", emptySet()).orEmpty().contains(recipient())

    fun giveConsent() {
        val all = prefs.getStringSet("consent", emptySet()).orEmpty() + recipient()
        prefs.edit().putStringSet("consent", all).apply()
    }

    /** What is missing before a task can start, or null. */
    fun problem(): String? {
        val current = provider
        if (current.needsKey && apiKey(current).isBlank()) return "Add your ${current.title} API key first."
        if (model(current).isBlank()) return "Enter a model name first."
        if (model(current).any(Char::isWhitespace)) {
            return "Model names can't have spaces. Copy the exact id, for example openai/gpt-6.1-terra."
        }
        return ServerAddress.problem(baseUrl(current))
    }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, secretKey()) }
        val data = cipher.iv + cipher.doFinal(plain.toByteArray())
        return Base64.encodeToString(data, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String? = runCatching {
        val data = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, data, 0, IV_BYTES))
        String(cipher.doFinal(data, IV_BYTES, data.size - IV_BYTES))
    }.getOrNull()

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "hydrogen_agent_api_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}
