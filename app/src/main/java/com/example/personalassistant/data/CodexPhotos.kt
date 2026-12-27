package com.example.personalassistant.data

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.example.personalassistant.inference.ApiChannel
import com.example.personalassistant.inference.ApiProtocol
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object CodexPhotos {
    const val ID = "codex-pc-vision"
    val channel = ApiChannel(ID, "Codex · 电脑", ApiProtocol.OPENAI, "localhost", "Codex")

    private const val PORT = 38746
    private fun prefs(context: Context) = context.getSharedPreferences("codex-lan", Context.MODE_PRIVATE)
    fun paired(context: Context) = prefs(context).contains("code")
    fun forget(context: Context) {
        prefs(context).edit().clear().apply()
        context.filesDir.resolve("codex-pair.key").delete()
    }

    private fun sign(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

    private fun discover(key: ByteArray): String {
        val packet = "CPA1".toByteArray() + ByteArray(32).also { SecureRandom().nextBytes(it) }
        val proof = sign(key, "discover".toByteArray() + packet)
        java.net.DatagramSocket().use { udp ->
            udp.broadcast = true
            val targets = java.net.NetworkInterface.getNetworkInterfaces().toList()
                .flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast }.distinct()
            for (target in targets + java.net.InetAddress.getByName("255.255.255.255")) {
                try { udp.send(java.net.DatagramPacket(packet, packet.size, target, PORT)) }
                catch (_: IOException) { continue }
            }
            val deadline = android.os.SystemClock.elapsedRealtime() + 2200
            while (true) {
                val left = deadline - android.os.SystemClock.elapsedRealtime()
                if (left <= 0) throw IOException("未找到电脑，请检查同一 Wi-Fi 和电脑服务")
                udp.soTimeout = left.toInt()
                val response = java.net.DatagramPacket(ByteArray(64), 64)
                udp.receive(response)
                if (response.length == 32 && response.address.isSiteLocalAddress &&
                    MessageDigest.isEqual(proof, response.data.copyOf(32))) return response.address.hostAddress!!
            }
        }
    }

    private fun dial(host: String, key: ByteArray): Socket {
        if (host == "127.0.0.1") return Socket().apply { connect(InetSocketAddress(host, PORT), 2000) }
        val verifier = object : javax.net.ssl.X509TrustManager {
            override fun getAcceptedIssuers() = emptyArray<java.security.cert.X509Certificate>()
            override fun checkClientTrusted(chain: Array<java.security.cert.X509Certificate>, type: String) {
                throw java.security.cert.CertificateException()
            }
            override fun checkServerTrusted(chain: Array<java.security.cert.X509Certificate>, type: String) {
                val cert = chain.singleOrNull() ?: throw java.security.cert.CertificateException("电脑证书异常")
                cert.checkValidity()
                val expected = sign(key, "cert".toByteArray() + cert.publicKey.encoded).joinToString("") { "%02x".format(it) }
                if (cert.subjectX500Principal.name != "CN=" + expected)
                    throw java.security.cert.CertificateException("电脑配对码不匹配")
            }
        }
        val tls = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, arrayOf(verifier), null) }
        val socket = tls.socketFactory.createSocket() as javax.net.ssl.SSLSocket
        try {
            socket.soTimeout = 5000
            socket.connect(InetSocketAddress(host, PORT), 2600)
            socket.startHandshake()
            return socket
        } catch (e: Exception) {
            socket.close()
            throw e
        }
    }

    private fun request(context: Context, task: String, images: List<ByteArray>, query: String = "", audio: ByteArray? = null,
                        pairing: String? = null, address: String? = null): String {
        val settings = prefs(context)
        val hex = pairing ?: settings.getString("code", null)
            ?: context.filesDir.resolve("codex-pair.key").takeIf { it.isFile }?.readText()?.trim()
            ?: throw IOException("请在资源库点「连接电脑」配对")
        if (!hex.matches(Regex("[0-9a-f]{24}|[0-9a-f]{64}"))) throw IOException("请检查配对码")
        val key = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        val saved = address ?: settings.getString("host", "").orEmpty()
        var host = saved
        val connection = try {
            if (host.isEmpty()) throw IOException()
            dial(host, key)
        } catch (_: IOException) {
            host = try { discover(key) } catch (_: IOException) {
                if (pairing != null) throw IOException("找不到电脑，请核对配对码、Wi-Fi 或填写电脑地址")
                "127.0.0.1"
            }
            dial(host, key)
        }
        return connection.use { socket ->
            socket.soTimeout = 5000
            val input = DataInputStream(socket.getInputStream())
            val output = DataOutputStream(socket.getOutputStream())
            val nonce = ByteArray(32).also { SecureRandom().nextBytes(it) }
            output.write(nonce)
            val proof = ByteArray(32).also { input.readFully(it) }
            if (!MessageDigest.isEqual(proof, mac.doFinal("server".toByteArray() + nonce)))
                throw IOException("Codex 电脑配对失效")
            val challenge = ByteArray(32).also { input.readFully(it) }
            output.write(mac.doFinal("client".toByteArray() + challenge))
            val payload = JSONObject().put("task", task).put("query", query.take(if (task == "ask") 32000 else 500))
                .apply { if (audio != null) put("audio", Base64.encodeToString(audio, Base64.NO_WRAP)) }
                .put("images", JSONArray(images.map { Base64.encodeToString(it, Base64.NO_WRAP) }))
                .toString().toByteArray()
            if (payload.size > 30000000) throw IOException("本批图片过大，请减少图片数量")
            socket.soTimeout = 315000
            output.writeInt(payload.size)
            output.write(payload)
            output.flush()
            val length = input.readInt()
            if (length !in 1..65536) throw IOException("Codex 回复长度异常")
            val reply = JSONObject(String(ByteArray(length).also { input.readFully(it) }, Charsets.UTF_8))
            if (reply.has("error")) throw IOException(reply.getString("error"))
            if (task == "ping" && reply.optString("result") == "ok" && host != "127.0.0.1" &&
                (pairing != null || settings.getString("code", null) == hex)) {
                settings.edit().putString("host", host).putString("code", hex).apply()
            }
            reply.getString("result")
        }
    }

    suspend fun connectionLabel(context: Context): String = withContext(Dispatchers.IO) {
        if (!paired(context)) return@withContext "等待配对"
        if (connected(context)) "已连接 · " + prefs(context).getString("host","")
        else "电脑离线 · 等待重连"
    }

    suspend fun connected(context: Context) = withContext(Dispatchers.IO) {
        try { request(context, "ping", emptyList()) == "ok" } catch (_: IOException) { false }
    }

    suspend fun pair(context: Context, code: String, address: String): String = withContext(Dispatchers.IO) {
        val pin = code.lowercase().replace(Regex("[\\s-]"), "")
        require(pin.matches(Regex("[0-9a-f]{24}"))) { "请输入电脑显示的 24 位配对码" }
        val host = address.trim()
        if (host.isNotBlank()) require(host.matches(Regex("[0-9.]{7,15}")) &&
            java.net.InetAddress.getByName(host).isSiteLocalAddress) { "请填写局域网 IPv4 地址或留空" }
        check(request(context, "ping", emptyList(), pairing = pin, address = host) == "ok")
        prefs(context).getString("host", "").orEmpty()
    }

    fun transcribe(context: Context, bytes: ByteArray): String =
        request(context, "audio", emptyList(), audio = bytes)

    suspend fun ask(
        context: Context, prompt: String, history: List<Pair<String, String>>,
        attachments: List<com.example.personalassistant.inference.ApiAttachmentPart>
    ): String = withContext(Dispatchers.IO) {
        require(attachments.all { it.kind == "image" }) { "电脑渠道仅接收图片和文本，请先为音频建索引后检索" }
        require(attachments.size <= 10) { "一次最多传 10 张图" }
        val transcript = history.takeLast(8).joinToString("\n") { it.first + "：" + it.second.take(1000) }
        val content = (transcript + "\n" + prompt).takeLast(32000)
        request(context, "ask", attachments.map { Base64.decode(it.base64Data, Base64.DEFAULT) }, content)
    }

    fun caption(context: Context, frames: List<ByteArray>) = request(context, "caption", frames)

    suspend fun review(context: Context, query: String, assets: List<Asset>): List<Asset> = withContext(Dispatchers.IO) {
        val pictures = assets.filter { it.category == "IMAGE" }.take(10)
        val inputs = pictures.mapNotNull { asset ->
            try { asset to loadIndexJpeg(context, Uri.parse(asset.uri)) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { null }
        }
        if (inputs.isEmpty()) throw IOException("候选图片均无法读取")
        val result = JSONArray(request(context, "rank", inputs.map { it.second }, query))
        val order = List(result.length()) { result.getInt(it) - 1 }
        check(order.sorted() == inputs.indices.toList()) { "Codex 排序结果不完整" }
        val sorted = order.map { inputs[it].first }.iterator()
        val ids = inputs.map { it.first.id }.toSet()
        assets.map { if (it.id in ids) sorted.next() else it }
    }
}
