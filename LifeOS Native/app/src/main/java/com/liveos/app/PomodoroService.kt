package com.lifeos.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.CountDownTimer
import android.os.IBinder
import androidx.core.app.NotificationCompat

class PomodoroService : Service() {

    companion object {
        const val CHANNEL_ID = "lifeos_pomodoro_channel"
        const val NOTIF_ID = 1001
        const val PREFS_NAME = "lifeos_pomodoro_prefs"

        const val ACTION_START = "com.lifeos.app.ACTION_START"
        const val ACTION_PAUSE = "com.lifeos.app.ACTION_PAUSE"
        const val ACTION_RESUME = "com.lifeos.app.ACTION_RESUME"
        const val ACTION_STOP = "com.lifeos.app.ACTION_STOP"
        const val ACTION_BROADCAST_TICK = "com.lifeos.app.TICK"

        const val EXTRA_SECONDS = "extra_seconds"
        const val EXTRA_TOTAL_SECONDS = "extra_total_seconds"
        const val EXTRA_SKILL = "extra_skill"
        const val EXTRA_RUNNING = "extra_running"
        const val EXTRA_FINISHED = "extra_finished"

        var isRunning = false
        var remainingSec = 25 * 60
        var totalSec = 25 * 60
        var currentSkill = "НМТ • Подготовка"

        fun syncFromPrefs(context: Context) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val running = prefs.getBoolean("running", false)
            val endTime = prefs.getLong("endTime", 0L)
            val tot = prefs.getInt("totalSec", 25 * 60)
            val savedRem = prefs.getInt("remainingSec", 25 * 60)
            val skill = prefs.getString("skill", "НМТ • Подготовка") ?: "НМТ • Подготовка"

            totalSec = tot
            currentSkill = skill
            if (running && endTime > 0L) {
                val left = ((endTime - System.currentTimeMillis()) / 1000L).toInt()
                if (left > 0) {
                    isRunning = true
                    remainingSec = left
                } else {
                    isRunning = false
                    remainingSec = tot
                    prefs.edit().putBoolean("running", false).putInt("remainingSec", tot).apply()
                }
            } else {
                isRunning = false
                remainingSec = savedRem
            }
        }
    }

    private var timer: CountDownTimer? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        syncFromPrefs(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val secs = intent.getIntExtra(EXTRA_SECONDS, 25 * 60)
                val tot = intent.getIntExtra(EXTRA_TOTAL_SECONDS, secs)
                val skill = intent.getStringExtra(EXTRA_SKILL) ?: "Фокус-сессия"
                startTimer(secs, tot, skill)
            }
            ACTION_PAUSE -> pauseTimer()
            ACTION_RESUME -> {
                syncFromPrefs(this)
                if (remainingSec > 0) startTimer(remainingSec, totalSec, currentSkill)
            }
            ACTION_STOP -> stopTimerService()
            null -> {
                // Восстановление если система перезапустила сервис
                syncFromPrefs(this)
                if (isRunning && remainingSec > 0) {
                    startTimer(remainingSec, totalSec, currentSkill)
                }
            }
        }
        return START_STICKY
    }

    private fun savePrefs(running: Boolean, rem: Int, tot: Int, skill: String, endTime: Long) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("running", running)
            .putInt("remainingSec", rem)
            .putInt("totalSec", tot)
            .putString("skill", skill)
            .putLong("endTime", endTime)
            .apply()
    }

    private fun startTimer(seconds: Int, total: Int, skill: String) {
        timer?.cancel()
        remainingSec = seconds
        totalSec = total
        currentSkill = skill
        isRunning = true

        val endTime = System.currentTimeMillis() + seconds * 1000L
        savePrefs(true, remainingSec, totalSec, currentSkill, endTime)

        val notif = buildNotification(remainingSec, true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        broadcastState(finished = false)

        timer = object : CountDownTimer(seconds * 1000L, 1000L) {
            override fun onTick(millisUntilFinished: Long) {
                remainingSec = (millisUntilFinished / 1000L).toInt()
                updateNotification(remainingSec, true)
                broadcastState(finished = false)
            }

            override fun onFinish() {
                remainingSec = 0
                isRunning = false
                savePrefs(false, totalSec, totalSec, currentSkill, 0L)
                broadcastState(finished = true)
                showCompletedNotification()
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf()
            }
        }.start()
    }

    private fun pauseTimer() {
        timer?.cancel()
        isRunning = false
        savePrefs(false, remainingSec, totalSec, currentSkill, 0L)
        updateNotification(remainingSec, false)
        broadcastState(finished = false)
    }

    private fun stopTimerService() {
        timer?.cancel()
        isRunning = false
        remainingSec = totalSec
        savePrefs(false, totalSec, totalSec, currentSkill, 0L)
        broadcastState(finished = false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun broadcastState(finished: Boolean) {
        val intent = Intent(ACTION_BROADCAST_TICK).apply {
            setPackage(packageName)
            putExtra(EXTRA_SECONDS, remainingSec)
            putExtra(EXTRA_TOTAL_SECONDS, totalSec)
            putExtra(EXTRA_RUNNING, isRunning)
            putExtra(EXTRA_FINISHED, finished)
        }
        sendBroadcast(intent)
    }

    private fun buildNotification(secLeft: Int, running: Boolean): Notification {
        val mm = String.format("%02d", secLeft / 60)
        val ss = String.format("%02d", secLeft % 60)
        val statusText = if (running) "Идёт фокус-сессия" else "На паузе"

        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleIntent = Intent(this, PomodoroService::class.java).apply {
            action = if (running) ACTION_PAUSE else ACTION_RESUME
        }
        val togglePending = PendingIntent.getService(
            this, 1, toggleIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, PomodoroService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this, 2, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("⏱ $mm:$ss · $currentSkill")
            .setContentText(statusText)
            .setOngoing(running)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openPending)
            .addAction(
                if (running) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (running) "Пауза" else "Продолжить",
                togglePending
            )
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Сброс", stopPending)
            .build()
    }

    private fun updateNotification(secLeft: Int, running: Boolean) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(secLeft, running))
    }

    private fun showCompletedNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = Intent(this, MainActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val doneNotif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("LifeOS • Сессия завершена!")
            .setContentText("$currentSkill — время вышло, опыт начислен")
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openPending)
            .build()
        nm.notify(NOTIF_ID + 1, doneNotif)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Таймер фокуса LifeOS",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Отображает активный таймер Помодоро в шторке"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        timer?.cancel()
        super.onDestroy()
    }
}
