package com.example.personalassistant.inference

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class ApiProvider(
    val id: String,
    val displayName: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
) {
    DEEPSEEK("deepseek", "DeepSeek", "https://api.deepseek.com", "deepseek-flash"),
    GEMINI("gemini", "Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-3.5-flash-lite");

    companion object {
        fun fromId(value: String?): ApiProvider = entries.firstOrNull { it.id == value } ?: DEEPSEEK
    }
}

/** One chat client with native request/response adapters for supported providers. */
class CompatibleApiClient(context: Context) {
    private val prefs = context.getSharedPreferences("compatible_api", Context.MODE_PRIVATE)
    @Volatile private var activeConnection: HttpURLConnection? = null

    fun isEnabled() = true
    fun setEnabled(enabled: Boolean) { prefs.edit().putBoolean("enabled", enabled).apply() }
    fun provider() = ApiProvider.fromId(prefs.getString("provider", ApiProvider.DEEPSEEK.id))
    fun baseUrl() = prefs.getString("base_url", DEFAULT_BASE_URL) ?: DEFAULT_BASE_URL
    fun model() = prefs.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL
    fun selectProvider(provider: ApiProvider) {
        val previous = provider()
        val currentBase = baseUrl()
        val currentModel = model()
        val edit = prefs.edit().putString("provider", provider.id)
        if (currentBase.isBlank() || currentBase == previous.defaultBaseUrl) edit.putString("base_url", provider.defaultBaseUrl)
        if (currentModel.isBlank() || currentModel == previous.defaultModel) edit.putString("model", provider.defaultModel)
        edit.apply()
    }
    fun migrateLegacyDefaults() {
        val oldBase = prefs.getString("base_url", null)
        val oldModel = prefs.getString("model", null)
        val edit = prefs.edit().putBoolean("enabled", true)
        if (oldBase.isNullOrBlank() || oldBase == LEGACY_BASE_URL) edit.putString("base_url", DEFAULT_BASE_URL)
        if (oldModel.isNullOrBlank() || oldModel == LEGACY_MODEL) edit.putString("model", DEFAULT_MODEL)
        edit.apply()
    }
    fun setConfig(baseUrl: String, model: String) {
        prefs.edit().putString("base_url", baseUrl.trim().trimEnd('/'))
            .putString("model", model.trim()).apply()
    }
    fun hasKey(provider: ApiProvider = provider()) = prefs.contains(secretPreference(provider)) ||
        (provider == ApiProvider.DEEPSEEK && prefs.contains("secret"))
    fun saveKey(key: String, provider: ApiProvider = provider()) {
        if (key.isBlank()) { prefs.edit().remove(secretPreference(provider)).apply(); return }
        val encrypted = encrypt(key)
        prefs.edit().putString(secretPreference(provider), Base64.encodeToString(encrypted, Base64.NO_WRAP)).apply()
    }

    suspend fun complete(
        prompt: String,
        maxTokens: Int = 512,
        temperature: Float = 0.35f,
        topP: Float = 0.9f,
        deepThinking: Boolean = false,
    ): String = withContext(Dispatchers.IO) {
        val selectedProvider = provider()
        val encryptedKey = prefs.getString(secretPreference(selectedProvider), null)
            ?: if (selectedProvider == ApiProvider.DEEPSEEK) prefs.getString("secret", null) else null
        val secret = encryptedKey?.let { decrypt(Base64.decode(it, Base64.NO_WRAP)) }
            ?: error("尚未保存 ${selectedProvider.displayName} API 密钥")
        val root = baseUrl().trimEnd('/')
        val endpoint = when (selectedProvider) {
            ApiProvider.DEEPSEEK -> "$root/chat/completions"
            ApiProvider.GEMINI -> "$root/models/${model()}:generateContent"
        }
        require(endpoint.startsWith("https://", ignoreCase = true)) { "仅允许 HTTPS API 地址" }
        val body = when (selectedProvider) {
            ApiProvider.DEEPSEEK -> JSONObject().put("model", model()).put("max_tokens", maxTokens)
                .put("thinking", JSONObject().put("type", if (deepThinking) "enabled" else "disabled"))
                .also { request ->
                    // DeepSeek reasoning mode may ignore sampling values or reject temperature.
                    if (!deepThinking) request.put("temperature", temperature.coerceIn(0f, 2f))
                        .put("top_p", topP.coerceIn(0f, 1f))
                }
                .put("messages", org.json.JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
            ApiProvider.GEMINI -> JSONObject()
                .put("contents", org.json.JSONArray().put(JSONObject()
                    .put("role", "user")
                    .put("parts", org.json.JSONArray().put(JSONObject().put("text", prompt)))))
                .put("generationConfig", JSONObject()
                    .put("maxOutputTokens", maxTokens)
                    .put("temperature", temperature.coerceIn(0f, 2f))
                    .put("topP", topP.coerceIn(0f, 1f)))
        }
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 90_000
            doOutput = true
            if (selectedProvider == ApiProvider.GEMINI) setRequestProperty("x-goog-api-key", secret)
            else setRequestProperty("Authorization", "Bearer $secret")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        activeConnection = connection
        try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            check(code in 200..299) { "API 请求失败（HTTP $code）：${text.take(300)}" }
            val result = JSONObject(text)
            val answer = when (selectedProvider) {
                ApiProvider.DEEPSEEK -> result.getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").optString("content")
                ApiProvider.GEMINI -> {
                    val candidates = result.optJSONArray("candidates") ?: org.json.JSONArray()
                    val parts = candidates.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                        ?: org.json.JSONArray()
                    (0 until parts.length()).mapNotNull { parts.optJSONObject(it)?.optString("text") }
                        .filter { !it.isNullOrBlank() }.joinToString("\n")
                }
            }
            answer.ifBlank { error("API 返回了空回答") }
        } finally {
            if (activeConnection === connection) activeConnection = null
            connection.disconnect()
        }
    }

    fun cancelActiveRequest() {
        activeConnection?.disconnect()
        activeConnection = null
    }

    private fun encrypt(value: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
    }
    private fun decrypt(value: ByteArray): String {
        require(value.size > 12) { "API 密钥存储损坏，请重新填写" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, value.copyOfRange(0, 12)))
        return cipher.doFinal(value.copyOfRange(12, value.size)).toString(Charsets.UTF_8)
    }
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    private fun secretPreference(provider: ApiProvider) = "secret_${provider.id}"
    companion object {
        const val DEFAULT_BASE_URL = "https://api.deepseek.com"
        const val DEFAULT_MODEL = "deepseek-flash"
        private const val LEGACY_BASE_URL = "https://openrouter.ai/api/v1"
        private const val LEGACY_MODEL = "openrouter/free"
        private const val KEY_ALIAS = "personal-assistant-api-key"
    }
}

