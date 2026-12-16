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
import java.util.UUID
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

enum class ApiProtocol(val label: String) { OPENAI("OpenAI"), ANTHROPIC("Anthropic") }

data class ApiChannel(
    val id: String,
    val name: String,
    val protocol: ApiProtocol,
    val baseUrl: String,
    val model: String,
)

/** One chat client with native request/response adapters for supported providers. */
class CompatibleApiClient(context: Context) {
    private val prefs = context.getSharedPreferences("compatible_api", Context.MODE_PRIVATE)
    @Volatile private var activeConnection: HttpURLConnection? = null

    fun isEnabled() = true
    fun setEnabled(enabled: Boolean) { prefs.edit().putBoolean("enabled", enabled).apply() }
    fun provider() = ApiProvider.fromId(prefs.getString("provider", ApiProvider.DEEPSEEK.id))
    fun activeLabel() = activeChannel()?.name ?: "未选择渠道"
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

    fun channels(): List<ApiChannel> {
        val saved = runCatching { org.json.JSONArray(prefs.getString("channels", "[]")) }.getOrDefault(org.json.JSONArray())
        return (0 until saved.length()).mapNotNull { index ->
            val item = saved.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val protocol = runCatching { ApiProtocol.valueOf(item.optString("protocol")) }.getOrNull() ?: return@mapNotNull null
            ApiChannel(id, item.optString("name"), protocol, item.optString("baseUrl"), item.optString("model"))
        }
    }

    fun activeChannel(): ApiChannel? {
        val saved = channels()
        return saved.firstOrNull { it.id == prefs.getString("active_channel", null) } ?: saved.firstOrNull()
    }

    fun hasActiveChannelKey(): Boolean = activeChannel()?.let { prefs.contains("channel_secret_${it.id}") } == true

    private val status = kotlinx.coroutines.flow.MutableStateFlow(0L to "已配置，待验证")
    val connectionStatus: kotlinx.coroutines.flow.StateFlow<Pair<Long, String>> = status
    private fun invalidateStatus() {
        status.value = (status.value.first + 1) to "已配置，待验证"
    }
    fun selectChannel(id: String?) {
        prefs.edit().putString("active_channel", id).apply()
        invalidateStatus()
    }

    fun saveChannel(name: String, protocol: ApiProtocol, baseUrl: String, model: String, key: String, id: String? = null): ApiChannel {
        val channelId = id ?: UUID.randomUUID().toString()
        val normalizedUrl = baseUrl.trim().trimEnd('/')
        val normalizedName = name.trim()
        require(normalizedName.isNotBlank()) { "请填写渠道名称" }
        require(normalizedUrl.startsWith("https://", ignoreCase = true)) { "Base URL 必须使用 HTTPS" }
        require(model.isNotBlank()) { "请选择或填写模型" }
        val old = channels().firstOrNull { it.id == channelId }
        require(key.isNotBlank() || (old != null && prefs.contains("channel_secret_$channelId"))) { "请填写 API Key" }
        val channel = ApiChannel(channelId, normalizedName, protocol, normalizedUrl, model.trim())
        val all = channels().filterNot { it.id == channelId } + channel
        val encoded = org.json.JSONArray().apply {
            all.forEach { item -> put(JSONObject().put("id", item.id).put("name", item.name)
                .put("protocol", item.protocol.name).put("baseUrl", item.baseUrl).put("model", item.model)) }
        }
        val edit = prefs.edit().putString("channels", encoded.toString()).putString("active_channel", channelId)
        if (key.isNotBlank()) {
            val encrypted = encrypt(key.trim())
            edit.putString("channel_secret_$channelId", Base64.encodeToString(encrypted, Base64.NO_WRAP))
        }
        edit.apply()
        invalidateStatus()
        return channel
    }

    fun deleteChannel(id: String) {
        invalidateStatus()
        val encoded = org.json.JSONArray().apply {
            channels().filterNot { it.id == id }.forEach { item -> put(JSONObject().put("id", item.id).put("name", item.name)
                .put("protocol", item.protocol.name).put("baseUrl", item.baseUrl).put("model", item.model)) }
        }
        val edit = prefs.edit().putString("channels", encoded.toString()).remove("channel_secret_$id")
        if (prefs.getString("active_channel", null) == id) edit.remove("active_channel")
        edit.apply()
    }

    fun updateChannelModel(id: String, model: String): ApiChannel {
        require(model.isNotBlank()) { "模型名称不能为空" }
        val current = channels().firstOrNull { it.id == id } ?: error("渠道不存在")
        val updated = current.copy(model = model.trim())
        val encoded = org.json.JSONArray().apply {
            channels().map { if (it.id == id) updated else it }.forEach { item ->
                put(JSONObject().put("id", item.id).put("name", item.name).put("protocol", item.protocol.name)
                    .put("baseUrl", item.baseUrl).put("model", item.model))
            }
        }
        prefs.edit().putString("channels", encoded.toString()).apply()
        return updated
    }

    suspend fun fetchModels(protocol: ApiProtocol, baseUrl: String, key: String): List<String> = withContext(Dispatchers.IO) {
        val root = baseUrl.trim().trimEnd('/')
        require(root.startsWith("https://", ignoreCase = true)) { "Base URL 必须使用 HTTPS" }
        require(key.isNotBlank()) { "请先填写 API Key" }
        val endpoint = if (protocol == ApiProtocol.ANTHROPIC) {
            if (root.endsWith("/v1")) "$root/models" else "$root/v1/models"
        } else "$root/models"
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"; connectTimeout = 15_000; readTimeout = 30_000
            if (protocol == ApiProtocol.ANTHROPIC) {
                setRequestProperty("x-api-key", key.trim())
                setRequestProperty("anthropic-version", "2023-06-01")
            } else setRequestProperty("Authorization", "Bearer ${key.trim()}")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            check(code in 200..299) { "获取模型失败（HTTP $code）：${text.take(220)}" }
            val json = JSONObject(text)
            val data = json.optJSONArray("data") ?: json.optJSONArray("models") ?: org.json.JSONArray()
            (0 until data.length()).mapNotNull { i -> data.optJSONObject(i)?.optString("id")?.takeIf { !it.isNullOrBlank() } }
                .distinct().sorted()
        } finally { connection.disconnect() }
    }

    suspend fun fetchModels(channel: ApiChannel): List<String> {
        val stored = prefs.getString("channel_secret_${channel.id}", null) ?: error("渠道还没有 API Key")
        val key = decrypt(Base64.decode(stored, Base64.NO_WRAP))
        return fetchModels(channel.protocol, channel.baseUrl, key)
    }

    suspend fun complete(
        prompt: String,
        maxTokens: Int = 0,
        history: List<Pair<String, String>> = emptyList(),


    ): String = withContext(Dispatchers.IO) {
        val channel = activeChannel() ?: error("请先添加并选择一个 API 渠道")
        val previous = status.value
        try {
            completeChannel(channel, prompt, maxTokens, history).also {
                status.compareAndSet(previous, previous.first to "调用成功")
            }
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            status.compareAndSet(previous, previous.first to "上次调用失败")
            throw e
        }
    }

    private suspend fun completeChannel(channel: ApiChannel, prompt: String, maxTokens: Int, history: List<Pair<String, String>>): String = withContext(Dispatchers.IO) {
        val encryptedKey = prefs.getString("channel_secret_${channel.id}", null)
            ?: error("渠道“${channel.name}”还没有 API Key")
        val secret = decrypt(Base64.decode(encryptedKey, Base64.NO_WRAP))
        val endpoint = when (channel.protocol) {
            ApiProtocol.OPENAI -> "${channel.baseUrl}/chat/completions"
            ApiProtocol.ANTHROPIC -> "${if (channel.baseUrl.endsWith("/v1")) channel.baseUrl else "${channel.baseUrl}/v1"}/messages"
        }
        val messages = org.json.JSONArray()
        history.forEach { (role, text) -> messages.put(JSONObject().put("role", role).put("content", text)) }
        messages.put(JSONObject().put("role", "user").put("content", prompt))
        val body = when (channel.protocol) {
            ApiProtocol.OPENAI -> JSONObject().put("model", channel.model).put("max_tokens", maxTokens)
                .apply { if (maxTokens == 0) remove("max_tokens") }
                .put("messages", messages)
            ApiProtocol.ANTHROPIC -> JSONObject().put("model", channel.model).put("max_tokens", maxTokens)
                .apply { if (maxTokens == 0) put("max_tokens", 4096) }
                .put("messages", messages)
        }
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; connectTimeout = 15_000; readTimeout = 90_000; doOutput = true
            if (channel.protocol == ApiProtocol.ANTHROPIC) {
                setRequestProperty("x-api-key", secret)
                setRequestProperty("anthropic-version", "2023-06-01")
            } else setRequestProperty("Authorization", "Bearer $secret")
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
            val choice = result.optJSONArray("choices")?.optJSONObject(0)
            val message = choice?.optJSONObject("message")
            val answer = when (channel.protocol) {
                ApiProtocol.OPENAI -> when (val content = message?.opt("content")) {
                    is String -> content
                    is org.json.JSONArray -> (0 until content.length()).mapNotNull {
                        content.optJSONObject(it)?.takeIf { part -> part.optString("type") in listOf("text", "output_text") }?.opt("text") as? String
                    }.joinToString("\n")
                    else -> ""
                }
                ApiProtocol.ANTHROPIC -> {
                    val content = result.optJSONArray("content") ?: org.json.JSONArray()
                    (0 until content.length()).mapNotNull { content.optJSONObject(it)?.takeIf { block -> block.optString("type") == "text" }?.optString("text") }
                        .filter { it.isNotBlank() }.joinToString("\n")
                }
            }
            if (answer.isNotBlank() && (choice?.optString("finish_reason") == "length" || result.optString("stop_reason") == "max_tokens")) {
                return@withContext answer + "\n\n（服务商已达到输出上限，回复未完。）"
            }
            answer.ifBlank {
                val reason = choice?.optString("finish_reason") ?: result.optString("stop_reason")
                when {
                    reason in listOf("length", "max_tokens") -> error("回答额度用完，模型还没输出正文。请提高输出上限或换用非推理模型。")
                    reason in listOf("content_filter", "refusal") || !((message?.opt("refusal") as? String).isNullOrBlank()) -> error("模型拒绝回答本次请求")
                    !((message?.opt("reasoning_content") as? String).isNullOrBlank()) -> error("模型只返回了推理过程，没有最终回答")
                    result.has("error") -> error("服务商返回错误，请检查渠道配置和额度")
                    else -> error("接口已响应，但没有可显示的正文。请核对所选协议和模型。")
                }
            }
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
