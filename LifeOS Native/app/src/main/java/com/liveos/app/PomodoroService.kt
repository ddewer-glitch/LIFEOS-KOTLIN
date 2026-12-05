package com.lifeos.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import java.util.Locale
import java.util.Random

class PomodoroService : Service() {

    companion object {
        const val CHANNEL_ID = "monolith_pomodoro_channel"
        const val ALARM_CHANNEL_ID = "monolith_alarm_channel_v3"
        const val NOTIF_ID = 1001
        const val ALARM_NOTIF_ID = 1002

        const val ACTION_START = "ACTION_START"
        const val ACTION_PAUSE = "ACTION_PAUSE"
        const val ACTION_RESUME = "ACTION_RESUME"
        const val ACTION_STOP = "ACTION_STOP"
        const val ACTION_FINISH_EARLY = "ACTION_FINISH_EARLY"
        const val ACTION_DISMISS_ALARM = "ACTION_DISMISS_ALARM"
        const val ACTION_NOISE = "ACTION_NOISE"
        const val ACTION_BLOCK_LIST = "ACTION_BLOCK_LIST"

        const val EXTRA_REM_SEC = "rem_sec"
        const val EXTRA_TOT_SEC = "tot_sec"
        const val EXTRA_TITLE = "title"
        const val EXTRA_NOISE = "noise"
        const val EXTRA_PACKAGES = "packages"

        var tickListener: ((Int, Int, Boolean, Boolean) -> Unit)? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var remainingSec = 25 * 60
    private var totalSec = 25 * 60
    private var isRunning = false
    private var sessionTitle = "Фокус-сессия"
    private var whiteNoiseEnabled = false
    private var blockedPackages: Set<String> = emptySet()

    private var noiseThread: Thread? = null
    @Volatile private var noisePlaying = false

    private var activeRingtone: Ringtone? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!isRunning) return
            if (remainingSec > 0) {
                remainingSec--
                updateNotification()
                tickListener?.invoke(remainingSec, totalSec, true, false)
                checkDistractingApp()
                handler.postDelayed(this, 1000L)
            } else {
                isRunning = false
                stopNoise()
                triggerAlarmAndTTS()
                tickListener?.invoke(0, totalSec, false, true)
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        tts = TextToSpeech(applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(Locale("ru", "RU"))
                ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                stopAlarmSound()
                remainingSec = intent.getIntExtra(EXTRA_REM_SEC, 25 * 60)
                totalSec = intent.getIntExtra(EXTRA_TOT_SEC, 25 * 60)
                sessionTitle = intent.getStringExtra(EXTRA_TITLE) ?: "Фокус-сессия"
                isRunning = true
                startForeground(NOTIF_ID, buildNotification())
                if (whiteNoiseEnabled) startNoise()
                handler.removeCallbacks(tickRunnable)
                handler.postDelayed(tickRunnable, 1000L)
            }
            ACTION_RESUME -> {
                if (remainingSec > 0 && !isRunning) {
                    isRunning = true
                    if (whiteNoiseEnabled) startNoise()
                    updateNotification()
                    tickListener?.invoke(remainingSec, totalSec, true, false)
                    handler.removeCallbacks(tickRunnable)
                    handler.postDelayed(tickRunnable, 1000L)
                }
            }
            ACTION_PAUSE -> {
                isRunning = false
                handler.removeCallbacks(tickRunnable)
                stopNoise()
                updateNotification()
                tickListener?.invoke(remainingSec, totalSec, false, false)
            }
            ACTION_FINISH_EARLY -> {
                isRunning = false
                handler.removeCallbacks(tickRunnable)
                stopNoise()
                val elapsed = (totalSec - remainingSec).coerceAtLeast(60)
                tickListener?.invoke(0, elapsed, false, true)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_STOP -> {
                isRunning = false
                handler.removeCallbacks(tickRunnable)
                stopNoise()
                stopAlarmSound()
                tickListener?.invoke(totalSec, totalSec, false, false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_DISMISS_ALARM -> {
                stopAlarmSound()
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(ALARM_NOTIF_ID)
                stopSelf()
            }
            ACTION_NOISE -> {
                whiteNoiseEnabled = intent.getBooleanExtra(EXTRA_NOISE, false)
                if (whiteNoiseEnabled && isRunning) startNoise() else stopNoise()
                if (isRunning || remainingSec < totalSec) updateNotification()
            }
            ACTION_BLOCK_LIST -> {
                val raw = intent.getStringExtra(EXTRA_PACKAGES) ?: ""
                blockedPackages = raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            }
        }
        return START_NOT_STICKY
    }

    private fun friendlyAppName(pkg: String): String {
        val low = pkg.lowercase(Locale.ROOT)
        return when {
            low.contains("ayugram") -> "AyuGram"
            low.contains("telegram") -> "Telegram"
            low.contains("youtube") -> "YouTube"
            low.contains("musically") || low.contains("tiktok") -> "TikTok"
            low.contains("instagram") -> "Instagram"
            else -> "соцсети"
        }
    }

    private fun checkDistractingApp() {
        if (blockedPackages.isEmpty()) return
        try {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val now = System.currentTimeMillis()
            val events = usm.queryEvents(now - 3500L, now)
            val event = UsageEvents.Event()
            var lastPkg: String? = null
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                    event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
                ) {
                    lastPkg = event.packageName
                }
            }
            if (lastPkg != null && lastPkg != packageName) {
                val isBlocked = blockedPackages.contains(lastPkg) ||
                    (blockedPackages.contains("com.radolyn.ayugram") && lastPkg.contains("ayugram", ignoreCase = true))
                if (isBlocked) {
                    val backIntent = Intent(this, MainActivity::class.java).apply {
                        putExtra("blocked_app_name", friendlyAppName(lastPkg))
                        putExtra("blocked_rem_sec", remainingSec)
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP
                        )
                    }
                    startActivity(backIntent)
                }
            }
        } catch (_: Exception) {}
    }

    private fun startNoise() {
        if (noisePlaying) return
        noisePlaying = true
        noiseThread = Thread {
            val sampleRate = 22050
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            val buffer = ShortArray(minBuf / 2)
            val rnd = Random()
            var lastOut = 0.0
            track.play()
            while (noisePlaying) {
                for (i in buffer.indices) {
                    val white = rnd.nextDouble() * 2.0 - 1.0
                    lastOut = (lastOut + 0.03 * white) / 1.03
                    val sample = (lastOut * 11000.0).toInt().coerceIn(-32767, 32767)
                    buffer[i] = sample.toShort()
                }
                track.write(buffer, 0, buffer.size)
            }
            try {
                track.stop()
                track.release()
            } catch (_: Exception) {}
        }.apply { start() }
    }

    private fun stopNoise() {
        noisePlaying = false
        noiseThread = null
    }

    private fun stopAlarmSound() {
        try {
            activeRingtone?.stop()
            activeRingtone = null
        } catch (_: Exception) {}
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.cancel()
            } else {
                @Suppress("DEPRECATION")
                (getSystemService(Context.VIBRATOR_SERVICE) as Vibrator).cancel()
            }
        } catch (_: Exception) {}
    }

    private fun triggerAlarmAndTTS() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            @Suppress("DEPRECATION")
            val wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "monolith:alarm_wake"
            )
            wl.acquire(10000L)
        } catch (_: Exception) {}

        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val maxAlarm = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val curAlarm = am.getStreamVolume(AudioManager.STREAM_ALARM)
            if (curAlarm < maxAlarm * 0.7) {
                am.setStreamVolume(AudioManager.STREAM_ALARM, (maxAlarm * 0.85).toInt(), 0)
            }

            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val ringtone = RingtoneManager.getRingtone(applicationContext, uri)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                ringtone?.audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                ringtone?.isLooping = true
            }
            activeRingtone = ringtone
            ringtone?.play()

            handler.postDelayed({
                if (ttsReady) {
                    tts?.speak("Помодоро завершён", TextToSpeech.QUEUE_FLUSH, null, "monolith_done")
                }
            }, 1200L)

            handler.postDelayed({ stopAlarmSound() }, 25000L)
        } catch (_: Exception) {}

        try {
            val pattern = longArrayOf(0, 500, 250, 500, 250, 700, 400, 500, 250, 700)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v.vibrate(VibrationEffect.createWaveform(pattern, -1))
                } else {
                    @Suppress("DEPRECATION")
                    v.vibrate(pattern, -1)
                }
            }
        } catch (_: Exception) {}

        val dismissIntent = Intent(this, PomodoroService::class.java).apply {
            action = ACTION_DISMISS_ALARM
        }
        val dismissPi = PendingIntent.getService(
            this, 99, dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val fullScreenIntent = Intent(this, MainActivity::class.java).apply {
            putExtra("alarm_ringing", true)
            putExtra("alarm_title", sessionTitle)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )
        }
        val fullScreenPi = PendingIntent.getActivity(
            this, 98, fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val doneNotif = NotificationCompat.Builder(this, ALARM_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setColor(0xFF3B82F6.toInt())
            .setContentTitle("MONOLITH · Помодоро завершён")
            .setContentText("$sessionTitle — нажми, чтобы отключить будильник")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(fullScreenPi)
            .setFullScreenIntent(fullScreenPi, true)
            .setDeleteIntent(dismissPi)
            .addAction(0, "Отключить", dismissPi)
            .setAutoCancel(true)
            .build()

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(ALARM_NOTIF_ID, doneNotif)

        try {
            startActivity(fullScreenIntent)
        } catch (_: Exception) {}
    }

    private fun serviceActionPi(actionName: String, reqCode: Int): PendingIntent {
        val i = Intent(this, PomodoroService::class.java).apply { action = actionName }
        return PendingIntent.getService(
            this, reqCode, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildNotification(): Notification {
        val m = remainingSec / 60
        val s = remainingSec % 60
        val timeStr = String.format("%02d:%02d", m, s)
        val status = if (isRunning) "В потоке" else "На паузе"
        val noiseStr = if (whiteNoiseEnabled) " · Шум ВКЛ" else ""

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setColor(0xFF3B82F6.toInt())
            .setContentTitle("$timeStr  ·  $sessionTitle")
            .setContentText("$status$noiseStr")
            .setContentIntent(openPi)
            .setOnlyAlertOnce(true)
            .setOngoing(isRunning)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setProgress(totalSec, totalSec - remainingSec, false)

        if (isRunning) {
            builder.addAction(0, "Пауза", serviceActionPi(ACTION_PAUSE, 11))
            builder.addAction(0, "Сброс", serviceActionPi(ACTION_STOP, 12))
        } else {
            builder.addAction(0, "Продолжить", serviceActionPi(ACTION_RESUME, 13))
            val elapsed = totalSec - remainingSec
            if (elapsed >= 60) {
                builder.addAction(0, "Завершить", serviceActionPi(ACTION_FINISH_EARLY, 14))
            } else {
                builder.addAction(0, "Сброс", serviceActionPi(ACTION_STOP, 12))
            }
        }

        return builder.build()
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification())
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val timerCh = NotificationChannel(
                CHANNEL_ID,
                "Таймер фокуса MONOLITH",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val alarmCh = NotificationChannel(
                ALARM_CHANNEL_ID,
                "Будильник MONOLITH",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                enableVibration(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(timerCh)
            nm.createNotificationChannel(alarmCh)
        }
    }

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacks(tickRunnable)
        stopNoise()
        stopAlarmSound()
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
