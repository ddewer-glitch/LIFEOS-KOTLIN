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
import android.media.AudioTrack
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import java.util.Random

class PomodoroService : Service() {

    companion object {
        const val CHANNEL_ID = "monolith_pomodoro_channel"
        const val ALARM_CHANNEL_ID = "monolith_alarm_channel"
        const val NOTIF_ID = 1001

        const val ACTION_START = "ACTION_START"
        const val ACTION_PAUSE = "ACTION_PAUSE"
        const val ACTION_STOP = "ACTION_STOP"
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
                triggerAlarmAndVibration()
                tickListener?.invoke(0, totalSec, false, true)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                remainingSec = intent.getIntExtra(EXTRA_REM_SEC, 25 * 60)
                totalSec = intent.getIntExtra(EXTRA_TOT_SEC, 25 * 60)
                sessionTitle = intent.getStringExtra(EXTRA_TITLE) ?: "Фокус-сессия"
                isRunning = true
                startForeground(NOTIF_ID, buildNotification())
                if (whiteNoiseEnabled) startNoise()
                handler.removeCallbacks(tickRunnable)
                handler.postDelayed(tickRunnable, 1000L)
            }
            ACTION_PAUSE -> {
                isRunning = false
                handler.removeCallbacks(tickRunnable)
                stopNoise()
                updateNotification()
                tickListener?.invoke(remainingSec, totalSec, false, false)
            }
            ACTION_STOP -> {
                isRunning = false
                handler.removeCallbacks(tickRunnable)
                stopNoise()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_NOISE -> {
                whiteNoiseEnabled = intent.getBooleanExtra(EXTRA_NOISE, false)
                if (whiteNoiseEnabled && isRunning) startNoise() else stopNoise()
                if (isRunning) updateNotification()
            }
            ACTION_BLOCK_LIST -> {
                val raw = intent.getStringExtra(EXTRA_PACKAGES) ?: ""
                blockedPackages = raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            }
        }
        return START_NOT_STICKY
    }

    private fun checkDistractingApp() {
        if (blockedPackages.isEmpty()) return
        try {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val now = System.currentTimeMillis()
            val events = usm.queryEvents(now - 3000L, now)
            val event = UsageEvents.Event()
            var lastPkg: String? = null
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                    lastPkg = event.packageName
                }
            }
            if (lastPkg != null && blockedPackages.contains(lastPkg) && lastPkg != packageName) {
                val backIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                }
                startActivity(backIntent)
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

    private fun triggerAlarmAndVibration() {
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val ringtone = RingtoneManager.getRingtone(applicationContext, uri)
            ringtone?.play()
            handler.postDelayed({ try { ringtone?.stop() } catch (_: Exception) {} }, 4000L)
        } catch (_: Exception) {}

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 400, 200, 400), -1))
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 400, 200, 400), -1))
                } else {
                    @Suppress("DEPRECATION")
                    v.vibrate(500)
                }
            }
        } catch (_: Exception) {}

        val doneNotif = NotificationCompat.Builder(this, ALARM_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("MONOLITH · Сессия завершена")
            .setContentText("$sessionTitle — время вышло, XP начислен!")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID + 1, doneNotif)
    }

    private fun buildNotification(): Notification {
        val m = remainingSec / 60
        val s = remainingSec % 60
        val timeStr = String.format("%02d:%02d", m, s)
        val status = if (isRunning) "В потоке" else "Пауза"
        val noiseStr = if (whiteNoiseEnabled) " · Шум ВКЛ" else ""

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("$timeStr — $sessionTitle")
            .setContentText("$status$noiseStr")
            .setContentIntent(pi)
            .setOnlyAlertOnce(true)
            .setOngoing(isRunning)
            .setProgress(totalSec, totalSec - remainingSec, false)
            .build()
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
            )
            val alarmCh = NotificationChannel(
                ALARM_CHANNEL_ID,
                "Завершение сессии MONOLITH",
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(timerCh)
            nm.createNotificationChannel(alarmCh)
        }
    }

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacks(tickRunnable)
        stopNoise()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
