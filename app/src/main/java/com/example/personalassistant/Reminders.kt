package com.example.personalassistant

import android.Manifest
import android.app.AlarmManager
import android.app.DatePickerDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.TimePickerDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

private enum class Repeat(val label: String) {
    ONCE("仅一次"), DAILY("每天"), WEEKLY("每周"), MONTHLY("每月"), YEARLY("每年")
}

private data class Reminder(
    val id: String, val title: String, val date: LocalDate, val time: LocalTime, val repeat: Repeat
) {
    fun next(after: Long = System.currentTimeMillis()): Long? {
        val zone = ZoneId.systemDefault()
        var candidate = maxOf(date, java.time.Instant.ofEpochMilli(after).atZone(zone).toLocalDate())
        while (true) {
            val matches = when (repeat) {
                Repeat.ONCE -> candidate == date
                Repeat.DAILY -> true
                Repeat.WEEKLY -> candidate.dayOfWeek == date.dayOfWeek
                Repeat.MONTHLY -> candidate.dayOfMonth == date.dayOfMonth
                Repeat.YEARLY -> candidate.month == date.month && candidate.dayOfMonth == date.dayOfMonth
            }
            val instant = candidate.atTime(time).atZone(zone).toInstant().toEpochMilli()
            if (matches && instant > after) return instant
            if (repeat == Repeat.ONCE) return null
            candidate = candidate.plusDays(1)
        }
    }

    val label: String get() = when (repeat) {
        Repeat.ONCE -> date.toString()
        Repeat.DAILY -> "每天"
        Repeat.WEEKLY -> "每周" + "一二三四五六日"[date.dayOfWeek.value - 1]
        Repeat.MONTHLY -> "每月 ${date.dayOfMonth} 日"
        Repeat.YEARLY -> "每年 ${date.monthValue} 月 ${date.dayOfMonth} 日"
    }
}

private object ReminderStore {
    private const val CHANNEL = "daily-reminders-alarm"
    private const val FIRE = "com.example.personalassistant.REMINDER_FIRE"
    private const val STOP = "com.example.personalassistant.REMINDER_STOP"
    private fun prefs(context: Context) = context.getSharedPreferences("daily_reminders", Context.MODE_PRIVATE)
    fun torchEnabled(context: Context) = prefs(context).getBoolean("torch", false)
    fun setTorch(context: Context, enabled: Boolean) = prefs(context).edit().putBoolean("torch", enabled).apply()

    fun read(context: Context): List<Reminder> {
        val rows = JSONArray(prefs(context).getString("items", "[]"))
        return (0 until rows.length()).mapNotNull { i ->
            runCatching {
                val row = rows.getJSONObject(i)
                Reminder(row.getString("id"), row.getString("title"), LocalDate.parse(row.getString("date")),
                    LocalTime.parse(row.getString("time")), Repeat.valueOf(row.getString("repeat")))
            }.getOrNull()
        }
    }

    fun write(context: Context, rows: List<Reminder>) {
        val array = JSONArray()
        rows.forEach { row ->
            array.put(JSONObject().put("id", row.id).put("title", row.title).put("date", row.date.toString())
                .put("time", row.time.toString()).put("repeat", row.repeat.name))
        }
        prefs(context).edit().putString("items", array.toString()).apply()
    }

    fun exactAllowed(context: Context): Boolean = Build.VERSION.SDK_INT < 31 ||
        context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    private fun pending(context: Context, id: String, action: String) = PendingIntent.getBroadcast(
        context, 0, Intent(context, ReminderReceiver::class.java).setAction(action)
            .setData(Uri.Builder().scheme("assistant-reminder").authority("local").appendPath(id).build()),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun cancel(context: Context, id: String) {
        context.getSystemService(AlarmManager::class.java).cancel(pending(context, id, FIRE))
        context.getSystemService(NotificationManager::class.java).cancel(id, 1)
        stopSound(context, id)
    }

    fun stopSound(context: Context, id: String) {
        if (ReminderAlarmService.activeId == id) context.stopService(Intent(context, ReminderAlarmService::class.java))
    }

    fun schedule(context: Context, row: Reminder) {
        val at = row.next() ?: return
        val manager = context.getSystemService(AlarmManager::class.java)
        val target = pending(context, row.id, FIRE)
        if (exactAllowed(context)) {
            try {
                val show = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE)
                manager.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), target)
                return
            } catch (_: SecurityException) { /* Permission can change between check and scheduling. */ }
        }
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, target)
    }

    fun receive(context: Context, intent: Intent) {
        val id = intent.data?.lastPathSegment
        val notifications = context.getSystemService(NotificationManager::class.java)
        when (intent.action) {
            STOP -> if (id != null) {
                stopSound(context, id)
                notifications.cancel(id, 1)
            }
            FIRE -> {
                val row = read(context).firstOrNull { it.id == id } ?: return
                if (row.repeat != Repeat.ONCE) schedule(context, row)
                val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
                if (Build.VERSION.SDK_INT >= 26) {
                    notifications.createNotificationChannel(NotificationChannel(CHANNEL, "日常事务闹铃",
                        NotificationManager.IMPORTANCE_HIGH).apply {
                        setSound(sound, attributes)
                        enableVibration(true)
                    })
                }
                val open = PendingIntent.getActivity(context, 0, Intent(context, ReminderAlarmActivity::class.java)
                    .setData(Uri.Builder().scheme("assistant-reminder").authority("alarm").appendPath(row.id).build())
                    .putExtra("title", row.title),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val alert = NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                    .setContentTitle("日常提醒")
                    .setContentText(row.title)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(row.title))
                    .setCategory(NotificationCompat.CATEGORY_ALARM)
                    .setSound(sound, android.media.AudioManager.STREAM_ALARM)
                    .setContentIntent(open).setFullScreenIntent(open, true)
                    .setTimeoutAfter(60_000)
                    .addAction(0, "停止铃声", pending(context, row.id, STOP))
                    .build().apply { flags = flags or Notification.FLAG_INSISTENT }
                notifications.notify(row.id, 1, alert)
                runCatching { context.startForegroundService(Intent(context, ReminderAlarmService::class.java)
                    .putExtra("id", row.id).putExtra("alert", alert)) }
            }
            else -> read(context).forEach { schedule(context, it) }
        }
    }
}

class ReminderAlarmService : android.app.Service() {
    companion object {
        internal var activeId: String? = null
            private set
    }
    private var player: android.media.MediaPlayer? = null
    private var light: String? = null
    private var volumeOverride: Pair<Int, Int>? = null
    private val timer = android.os.Handler(android.os.Looper.getMainLooper())

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        @Suppress("DEPRECATION")
        val alert = intent?.getParcelableExtra<Notification>("alert")
        if (alert == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        alert.flags = alert.flags and Notification.FLAG_INSISTENT.inv()
        startForeground(8791, alert)
        getSystemService(NotificationManager::class.java).cancel(intent?.getStringExtra("id"), 1)
        releaseOutputs()
        activeId = intent?.getStringExtra("id")
        val audio = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        raiseAlarmVolume()
        val source = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
            ?: Settings.System.DEFAULT_RINGTONE_URI
        runCatching {
            player = android.media.MediaPlayer().also {
                it.setAudioAttributes(audio)
                it.setDataSource(this, source)
                it.isLooping = true
                it.setOnPreparedListener { prepared -> prepared.start() }
                it.prepareAsync()
            }
        }
        if (ReminderStore.torchEnabled(this)) runCatching {
            val camera = getSystemService(android.hardware.camera2.CameraManager::class.java)
            val id = camera.cameraIdList.firstOrNull {
                camera.getCameraCharacteristics(it)
                    .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return@runCatching
            camera.setTorchMode(id, true)
            light = id
        }
        timer.removeCallbacksAndMessages(null)
        timer.postDelayed({ stopSelf(startId) }, 60_000)
        return START_NOT_STICKY
    }

    private fun releaseOutputs() {
        player?.release()
        player = null
        volumeOverride?.let { (previous, applied) ->
            runCatching {
                val audio = getSystemService(android.media.AudioManager::class.java)
                val stream = android.media.AudioManager.STREAM_ALARM
                if (audio.getStreamVolume(stream) == applied) audio.setStreamVolume(stream, previous, 0)
            }
        }
        volumeOverride = null
        light?.let { id -> runCatching {
            getSystemService(android.hardware.camera2.CameraManager::class.java).setTorchMode(id, false)
        } }
        light = null
    }

    private fun raiseAlarmVolume() {
        runCatching {
            val audio = getSystemService(android.media.AudioManager::class.java)
            val stream = android.media.AudioManager.STREAM_ALARM
            val previous = audio.getStreamVolume(stream)
            val target = kotlin.math.ceil(audio.getStreamMaxVolume(stream) * 0.8).toInt()
            if (previous < target) {
                audio.setStreamVolume(stream, target, 0)
                volumeOverride = previous to audio.getStreamVolume(stream)
            }
        }
    }

    override fun onDestroy() {
        timer.removeCallbacksAndMessages(null)
        releaseOutputs()
        activeId = null
        super.onDestroy()
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = ReminderStore.receive(context, intent)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReminderPage() {
    val context = LocalContext.current
    var torch by remember { mutableStateOf(ReminderStore.torchEnabled(context)) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        torch = granted
        ReminderStore.setTorch(context, granted)
    }
    var rows by remember { mutableStateOf(ReminderStore.read(context)) }
    var editing by remember { mutableStateOf<Reminder?>(null) }
    var deleting by remember { mutableStateOf<Reminder?>(null) }
    var notifications by remember {
        mutableStateOf(context.getSystemService(NotificationManager::class.java).areNotificationsEnabled())
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notifications = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
    }
    var exact by remember { mutableStateOf(ReminderStore.exactAllowed(context)) }
    val exactSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        exact = ReminderStore.exactAllowed(context)
        rows.forEach { ReminderStore.schedule(context, it) }
    }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("日常提醒", style = MaterialTheme.typography.headlineSmall)
            Button(onClick = {
                val soon = java.time.LocalDateTime.now().plusMinutes(5).withSecond(0).withNano(0)
                editing = Reminder(UUID.randomUUID().toString(), "", soon.toLocalDate(), soon.toLocalTime(), Repeat.ONCE)
            }) { Text("添加提醒") }
        }
        if (!notifications && Build.VERSION.SDK_INT >= 33) {
            OutlinedButton(onClick = { request.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("开启提醒通知") }
        }
        if (!exact && Build.VERSION.SDK_INT >= 31) {
            OutlinedButton(onClick = {
                exactSettings.launch(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")))
            }) { Text("开启准时提醒权限") }
        }
        if (Build.VERSION.SDK_INT >= 34 &&
            !context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()) {
            OutlinedButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                    Uri.parse("package:${context.packageName}")))
            }) { Text("允许锁屏显示闹铃") }
        }
        if (context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_FLASH)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("闹铃时点亮手电筒")
                Switch(checked = torch, onCheckedChange = { enabled ->
                    if (enabled && context.checkSelfPermission(Manifest.permission.CAMERA) !=
                        android.content.pm.PackageManager.PERMISSION_GRANTED) camera.launch(Manifest.permission.CAMERA)
                    else {
                        torch = enabled
                        ReminderStore.setTorch(context, enabled)
                    }
                })
            }
        }
        if (rows.isEmpty()) Text("还没有提醒")
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(rows, key = { it.id }) { row ->
                val swipe = rememberSwipeToDismissBoxState(confirmValueChange = { value ->
                    if (value == SwipeToDismissBoxValue.EndToStart && row.repeat == Repeat.ONCE) {
                        rows = rows.filterNot { it.id == row.id }
                        ReminderStore.write(context, rows)
                        ReminderStore.cancel(context, row.id)
                        true
                    } else false
                })
                SwipeToDismissBox(state = swipe, enableDismissFromStartToEnd = false,
                    enableDismissFromEndToStart = row.repeat == Repeat.ONCE,
                    backgroundContent = { Box(Modifier.fillMaxSize().padding(12.dp),
                        contentAlignment = androidx.compose.ui.Alignment.CenterEnd) { Text("完成") } }) {
                val ended = row.next() == null
                Box(Modifier.fillMaxWidth()) {
                OutlinedCard(onClick = { editing = row }, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(row.title, style = MaterialTheme.typography.titleMedium)
                            Text("${row.label} · ${row.time.format(DateTimeFormatter.ofPattern("HH:mm"))}" +
                                if (ended) " · 已结束" else "")
                        }
                        TextButton(onClick = { deleting = row }) { Text("删除") }
                    }
                }
                if (ended) {
                    val line = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                    Canvas(Modifier.matchParentSize()) {
                        val inset = 8.dp.toPx()
                        drawLine(line, androidx.compose.ui.geometry.Offset(inset, size.height - inset),
                            androidx.compose.ui.geometry.Offset(size.width - inset, inset), 1.5.dp.toPx())
                    }
                }
                }
                }
            }
        }
    }
    editing?.let { row ->
        ReminderEditor(row, { editing = null }) { updated ->
            rows = (rows.filterNot { it.id == updated.id } + updated).sortedBy { it.next() ?: Long.MAX_VALUE }
            ReminderStore.write(context, rows)
            ReminderStore.cancel(context, updated.id)
            ReminderStore.schedule(context, updated)
            editing = null
            exact = ReminderStore.exactAllowed(context)
            if (!notifications && Build.VERSION.SDK_INT >= 33) request.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    deleting?.let { row ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("删除这条提醒？") },
            text = { Text(row.title) }, confirmButton = {
                TextButton(onClick = {
                    rows = rows.filterNot { it.id == row.id }
                    ReminderStore.write(context, rows)
                    ReminderStore.cancel(context, row.id)
                    deleting = null
                }) { Text("删除") }
            }, dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } })
    }
}

class ReminderAlarmActivity : androidx.activity.ComponentActivity() {
    private val timeout = android.os.Handler(android.os.Looper.getMainLooper())
    private fun stop() {
        intent.data?.lastPathSegment?.let {
            ReminderStore.stopSound(this, it)
            getSystemService(NotificationManager::class.java).cancel(it, 1)
        }
        finish()
    }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.attributes = window.attributes.apply { screenBrightness = 0.9f }
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val title = intent.getStringExtra("title").orEmpty()
        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            setPadding(32, 32, 32, 32)
            setBackgroundColor(android.graphics.Color.rgb(38, 29, 82))
            addView(android.widget.TextView(context).apply {
                text = title
                textSize = 32f
                gravity = android.view.Gravity.CENTER
                setTextColor(android.graphics.Color.WHITE)
            })
            addView(android.widget.Button(context).apply {
                text = "停止铃声"
                setOnClickListener { stop() }
            })
        }
        setContentView(layout)
        val pulse = object : Runnable {
            var bright = true
            override fun run() {
                bright = !bright
                layout.setBackgroundColor(if (bright) 0xFF5946A6.toInt() else 0xFF261D52.toInt())
                timeout.postDelayed(this, 1600)
            }
        }
        timeout.postDelayed(pulse, 1600)
        timeout.postDelayed({ stop() }, 60_000)
    }

    override fun onDestroy() {
        timeout.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}

@Composable
private fun ReminderEditor(row: Reminder, close: () -> Unit, save: (Reminder) -> Unit) {
    val context = LocalContext.current
    var title by remember(row.id) { mutableStateOf(row.title) }
    var date by remember(row.id) { mutableStateOf(row.date) }
    var time by remember(row.id) { mutableStateOf(row.time) }
    var repeat by remember(row.id) { mutableStateOf(row.repeat) }
    var menu by remember { mutableStateOf(false) }
    val draft = row.copy(title = title.trim(), date = date, time = time, repeat = repeat)
    AlertDialog(onDismissRequest = close, title = { Text("设置提醒") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(title, { title = it }, label = { Text("要做什么") }, maxLines = 3)
            OutlinedButton(onClick = {
                DatePickerDialog(context, { _, y, m, d -> date = LocalDate.of(y, m + 1, d) },
                    date.year, date.monthValue - 1, date.dayOfMonth).show()
            }) { Text("${if (repeat == Repeat.ONCE) "日期" else "开始日期"}  $date") }
            OutlinedButton(onClick = {
                TimePickerDialog(context, { _, hour, minute -> time = LocalTime.of(hour, minute) },
                    time.hour, time.minute, true).show()
            }) { Text("时间  ${time.format(DateTimeFormatter.ofPattern("HH:mm"))}") }
            Box {
                OutlinedButton(onClick = { menu = true }) { Text("重复  ${repeat.label}") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    Repeat.entries.forEach { item ->
                        DropdownMenuItem(text = { Text(item.label) }, onClick = { repeat = item; menu = false })
                    }
                }
            }
            if (repeat != Repeat.ONCE) Text(draft.label)
            if (repeat == Repeat.MONTHLY && date.dayOfMonth > 28) Text("没有这一天的月份会跳过")
            if (draft.next() == null) Text("请选择将来的提醒时间")
        }
    }, confirmButton = {
        TextButton(enabled = draft.title.isNotBlank() && draft.next() != null, onClick = { save(draft) }) { Text("保存") }
    }, dismissButton = { TextButton(onClick = close) { Text("取消") } })
}
