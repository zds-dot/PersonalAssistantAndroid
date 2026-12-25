package com.example.personalassistant.inference

import android.util.Base64
import com.example.personalassistant.data.Asset
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

// Submit only to the original provider. Never forward a configured gateway key to another host.
internal fun ApiChannel.supportsVisionBatch(): Boolean = protocol == ApiProtocol.OPENAI && runCatching {
    val url = URL(baseUrl)
    url.protocol == "https" && url.port in listOf(-1, 443) && url.userInfo == null &&
        url.host.lowercase() in setOf("generativelanguage.googleapis.com", "api.openai.com")
}.getOrDefault(false)

internal class VisionBatch(private val client: CompatibleApiClient, private val channel: ApiChannel, private val run: String) {
    private val google = URL(channel.baseUrl).host.equals("generativelanguage.googleapis.com", true)
    private val base = if (google) "https://generativelanguage.googleapis.com/v1beta" else "https://api.openai.com/v1"
    private val key by lazy { client.batchSecret(channel) }
    init { require(channel.supportsVisionBatch()) { "原渠道不支持云端批处理" } }

    private fun call(path: String, method: String = "GET", data: ByteArray? = null,
                     mime: String = "application/json"): String {
        val link = URL("$base/$path").openConnection() as HttpURLConnection
        try {
            link.instanceFollowRedirects = false
            link.requestMethod = method
            link.connectTimeout = 15000
            link.readTimeout = 65000
            if (google) link.setRequestProperty("x-goog-api-key", key)
            else link.setRequestProperty("Authorization", "Bearer $key")
            if (data != null) {
                link.doOutput = true
                link.setRequestProperty("Content-Type", mime)
                link.setFixedLengthStreamingMode(data.size)
                link.outputStream.use { it.write(data) }
            }
            val code = link.responseCode
            if (code == 404 && method == "GET" && path.startsWith("batches/")) return """{"status":"expired"}"""
            if (code == 400) {
                val message = runCatching {
                    val body = link.errorStream.bufferedReader().use { it.readText() }
                    JSONObject(body).getJSONObject("error").optString("message")
                }.getOrNull().orEmpty()
                val hint = when {
                    message.contains("free tier", true) || message.contains("billing", true) -> "请检查项目计费资格"
                    message.contains("not supported", true) || message.contains("unsupported", true) -> "模型或请求格式不支持批处理"
                    message.contains("size", true) -> "请检查批次大小"
                    message.contains("key", true) -> "请检查密钥或请求字段"
                    else -> "批处理请求被拒绝"
                }
                throw IOException("云端批处理 HTTP 400 · $hint")
            }
            if (code !in 200..299) throw IOException("云端批处理 HTTP $code")
            return link.inputStream.bufferedReader().use { it.readText() }
        } finally { link.disconnect() }
    }

    private fun post(path: String, body: JSONObject) = JSONObject(call(path, "POST", body.toString().toByteArray()))

    fun submit(rows: List<Pair<Asset, List<ByteArray>>>): JSONObject {
        val model = channel.model.removePrefix("models/")
        require(model.matches(Regex("[a-zA-Z0-9._-]+"))) { "请使用原厂视觉模型 ID" }
        val versions = JSONObject()
        val requests = JSONArray()
        for ((file, frames) in rows) {
            val id = file.id.toString()
            versions.put(id, file.modifiedAt)
            val prompt = client.indexPrompt(file.category == "VIDEO")
            val parts = JSONArray().put(JSONObject().put("text", prompt).apply { if (!google) put("type", "text") })
            for (jpeg in frames) {
                val encoded = Base64.encodeToString(jpeg, Base64.NO_WRAP)
                if (google) parts.put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", encoded)))
                else parts.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$encoded")))
            }
            if (google) {
                val request = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                    .put("generationConfig", JSONObject().put("maxOutputTokens", 1000))
                requests.put(JSONObject().put("request", request).put("metadata", JSONObject().put("key", id)))
            } else {
                val body = JSONObject().put("model", model).put("max_completion_tokens", 1000)
                    .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", parts)))
                requests.put(JSONObject().put("method", "POST").put("url", "/v1/chat/completions").put("custom_id", id).put("body", body))
            }
        }
        val ticket = JSONObject().put("channel", channel.id).put("base", base).put("model", channel.model).put("versions", versions)
        val name = if (google) {
            val batch = JSONObject().put("displayName", "vision-$run")
                .put("inputConfig", JSONObject().put("requests", JSONObject().put("requests", requests)))
            post("models/$model:batchGenerateContent", JSONObject().put("batch", batch)).getString("name")
        } else {
            val boundary = "----vision$run"
            val lines = (0 until requests.length()).joinToString("\n") { requests.getJSONObject(it).toString() }
            val body = "--$boundary\r\nContent-Disposition: form-data; name=\"purpose\"\r\n\r\nbatch\r\n" +
                "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"vision.jsonl\"\r\n" +
                "Content-Type: application/jsonl\r\n\r\n$lines\n\r\n--$boundary--\r\n"
            val input = JSONObject(call("files", "POST", body.toByteArray(), "multipart/form-data; boundary=$boundary")).getString("id")
            ticket.put("input", input)
            try {
                post("batches", JSONObject().put("input_file_id", input).put("endpoint", "/v1/chat/completions")
                    .put("completion_window", "24h")).getString("id")
            } catch (e: Exception) {
                cleanup(ticket)
                throw e
            }
        }
        require(name.matches(Regex("(batches/)?[A-Za-z0-9_-]+")))
        return ticket.put("name", name)
    }

    private fun path(ticket: JSONObject): String {
        check(ticket.getString("base") == base && channel.model == ticket.getString("model")) { "请恢复提交任务时的渠道和模型" }
        val id = ticket.getString("name").removePrefix("batches/")
        require(id.matches(Regex("[A-Za-z0-9_-]+")))
        return "batches/$id"
    }

    fun results(ticket: JSONObject): Map<String,String>? {
        val job = JSONObject(call(path(ticket)))
        val answers = mutableMapOf<String,String>()
        if (google) {
            val meta = job.optJSONObject("metadata") ?: job
            val state = meta.optString("state", job.optString("status"))
            if (!job.optBoolean("done") && !state.contains("SUCCEEDED") &&
                state.noneOfTerminalErrors() && !job.has("error")) return null
            val result = job.optJSONObject("response") ?: job.optJSONObject("dest") ?: job
            val entries = result.optJSONArray("inlinedResponses")
                ?: result.optJSONObject("inlinedResponses")?.optJSONArray("inlinedResponses")
                ?: result.optJSONArray("responses") ?: JSONArray()
            for (i in 0 until entries.length()) {
                val entry = entries.getJSONObject(i)
                val id = entry.optJSONObject("metadata")?.optString("key") ?: continue
                val parts = entry.optJSONObject("response")?.optJSONArray("candidates")?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts") ?: continue
                answers[id] = (0 until parts.length()).mapNotNull { n ->
                    parts.optJSONObject(n)?.takeUnless { it.optBoolean("thought") }?.optString("text")
                }.joinToString("\n").trim()
            }
        } else {
            if (job.optString("status") !in setOf("completed", "failed", "expired", "cancelled")) return null
            val output = job.optString("output_file_id")
            if (output.matches(Regex("file-[a-zA-Z0-9_-]+"))) {
                ticket.put("output", output)
                call("files/$output/content").lineSequence().filter { it.isNotBlank() }.forEach { line ->
                    val row = JSONObject(line)
                    val msg = row.optJSONObject("response")?.optJSONObject("body")?.optJSONArray("choices")
                        ?.optJSONObject(0)?.optJSONObject("message") ?: return@forEach
                    if (msg.has("content") && !msg.isNull("content")) answers[row.getString("custom_id")] = msg.getString("content").trim()
                }
            }
        }
        return answers
    }

    private fun String.noneOfTerminalErrors() = !contains("FAILED") && !contains("CANCEL") && !contains("EXPIRED") && this != "expired"

    fun cleanup(ticket: JSONObject) {
        if (google) runCatching { call(path(ticket), "DELETE") }
        else for (field in listOf("input","output")) {
            val file = ticket.optString(field)
            if (file.matches(Regex("file-[a-zA-Z0-9_-]+"))) runCatching { call("files/$file", "DELETE") }
        }
    }

    fun cancel(ticket: JSONObject) {
        call(path(ticket) + if (google) ":cancel" else "/cancel", "POST", "{}".toByteArray())
    }
}
