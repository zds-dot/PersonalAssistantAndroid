package com.example.personalassistant.data

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import com.example.personalassistant.inference.CompatibleApiClient
import com.example.personalassistant.inference.VisionBatch
import org.json.JSONObject
import androidx.core.app.NotificationCompat
import androidx.work.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.channels.awaitClose
import java.util.concurrent.TimeUnit

internal data class VisionProgress(
    val phase: String = "", val done: Int = 0, val failed: Int = 0, val sent: Int = 0,
    val cloud: Boolean = false, val active: Boolean = false, val auto: Boolean = false,
    val total: Int = 0, val processed: Int = 0, val pending: Int = 0, val model: String = ""
) {
    val fraction get() = if (total > 0) (processed.toFloat() / total).coerceIn(0f, 1f) else 0f
    val skipped get() = (processed - done - failed).coerceAtLeast(0)
    val percent get() = if (total <= 0) "—" else {
        val n = processed.toLong() * 10000 / total
        "${n / 100}.${(n % 100).toString().padStart(2, '0')}%"
    }
    val label: String get() = buildString {
        append(if (model == "Codex") "Codex" else if (cloud) "云端" else "API")
        if (total > 0) append(" 处理 $processed/$total · $percent")
        append(" · 已识别 $done")
        if (cloud) append(" · 已提交 $sent")
        if (failed > 0) append(" · 失败 $failed")
        if (skipped > 0) append(" · 跳过 $skipped")
        if (phase.isNotEmpty()) append(" · $phase")
    }
}

// One job owns the visual queue. No API keys or media bytes are saved in WorkManager.
internal object VisionRun {
    val chatBusy = MutableStateFlow(false)
    const val WORK = "image-visual-caption-index"
    const val WATCH = "visual-watch"
    const val NOTICE = 4783
    const val TOKEN = "visionRun"
    fun prefs(context: Context) = context.getSharedPreferences("visual-index-progress", Context.MODE_PRIVATE)

    fun state(context: Context): VisionProgress = with(prefs(context)) {
        VisionProgress(getString("phase", "").orEmpty(), getInt("done", 0), getInt("failed", 0),
            getInt("sent", 0), getBoolean("cloud", false), getBoolean("active", false), getBoolean("auto", false),
            getInt("total", 0), getInt("processed", 0), getInt("pending", 0), getString("model", "").orEmpty())
    }

    fun observe(context: Context) = callbackFlow {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(state(context)) }
        prefs(context).registerOnSharedPreferenceChangeListener(listener)
        trySend(state(context))
        awaitClose { prefs(context).unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged().conflate()

    @Synchronized
    fun start(context: Context, channel: String, cloud: Boolean, ids: List<Long>? = null) {
        val token = java.util.UUID.randomUUID().toString()
        val prefs = prefs(context)
        // Retain remote receipts if the user has just switched to a different job.
        val saved = if (channel == CodexPhotos.ID) CodexPhotos.channel else CompatibleApiClient(context).channels().firstOrNull { it.id == channel } ?: return
        retireBatches(context)
        prefs.edit().clear().putString(TOKEN, token).putString("channel", channel)
            .putString("model", saved.model).putString("base", saved.baseUrl)
            .putBoolean("active", true).putBoolean("auto", ids == null).putBoolean("cloud", cloud)
            .putInt("total", ids?.distinct()?.size ?: 0).putString("phase", "正在准备").putString("ids", ids?.distinct()?.joinToString(",")).apply()
        val manager = WorkManager.getInstance(context)
        if (ids == null) {
            val watch = PeriodicWorkRequestBuilder<VisionWatchWorker>(15, TimeUnit.MINUTES).build()
            manager.enqueueUniquePeriodicWork(WATCH, ExistingPeriodicWorkPolicy.KEEP, watch)
        }
        schedule(context, token, ExistingWorkPolicy.REPLACE)
    }

    fun schedule(context: Context, token: String, policy: ExistingWorkPolicy, delay: Long = 0) {
        val task = OneTimeWorkRequestBuilder<VisionImageIndexWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInitialDelay(delay, TimeUnit.SECONDS)
            .setInputData(workDataOf(TOKEN to token)).build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, policy, task)
    }

    @Synchronized
    fun wake(context: Context) {
        val prefs = prefs(context)
        if (!prefs.getBoolean("auto", false)) return
        val token = prefs.getString(TOKEN, null) ?: return
        schedule(context, token, ExistingWorkPolicy.KEEP)
    }

    @Synchronized
    fun stop(context: Context) {
        val prefs = prefs(context)
        prefs.edit().remove(TOKEN).putBoolean("auto", false).putBoolean("active", false)
            .putString("phase", "已停止").remove("ids").apply()
        val manager = WorkManager.getInstance(context)
        manager.cancelUniqueWork(WATCH)
        manager.cancelUniqueWork(WORK)
        retireBatches(context)
        context.getSystemService(NotificationManager::class.java).cancel(NOTICE)
    }

    private fun retireBatches(context: Context) {
        val jobs = prefs(context).all.filterKeys { it.startsWith("ticket:") }.values.filterIsInstance<String>()
        if (jobs.isEmpty()) return
        val handles = jobs.map { JSONObject(it).removeVersions() }
        handles.chunked(8).forEach { group ->
            val cancel = OneTimeWorkRequestBuilder<StopRemoteVisionWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(workDataOf("handles" to group.toTypedArray())).build()
            WorkManager.getInstance(context).enqueue(cancel)
        }
        prefs(context).edit().apply { prefs(context).all.keys.filter { it.startsWith("ticket:") }.forEach { remove(it) } }.apply()
    }

    private fun JSONObject.removeVersions() = apply { remove("versions") }.toString()

    fun notification(context: Context, progress: VisionProgress): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("visual-index", "文件识别进度", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getBroadcast(context, NOTICE, Intent(context, StopVisionReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(context, NOTICE,
            Intent(context, com.example.personalassistant.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(context, "visual-index").setContentTitle("资源库 · 画面索引")
            .setProgress(progress.total.coerceAtLeast(1), progress.processed, false)
            .setStyle(NotificationCompat.BigTextStyle().bigText(progress.label))
            .setContentText(progress.label).setSmallIcon(android.R.drawable.stat_sys_download)
            .setOnlyAlertOnce(true).setSilent(true).setOngoing(true).setContentIntent(open)
            .addAction(0, "停止画面索引", stop).build()
    }
}

class StopVisionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { VisionRun.stop(context) }
}

class VisionWatchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        VisionRun.wake(applicationContext)
        return Result.success()
    }
}

class StopRemoteVisionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val client = CompatibleApiClient(applicationContext)
        var retry = false
        for (item in inputData.getStringArray("handles").orEmpty()) {
            val ticket = JSONObject(item)
            val channel = client.channels().firstOrNull { it.id == ticket.getString("channel") } ?: continue
            val batch = VisionBatch(client, channel, "cancel")
            try { batch.cancel(ticket) }
            catch (e: java.io.IOException) {
                if (e.message?.contains(Regex("HTTP (400|404|409)")) != true) { retry = true; continue }
            }
            batch.cleanup(ticket)
        }
        if (retry) Result.retry() else Result.success()
    }
}
