package com.lifeos.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    private val tickReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == PomodoroService.ACTION_BROADCAST_TICK) {
                val sec = intent.getIntExtra(PomodoroService.EXTRA_SECONDS, 0)
                val tot = intent.getIntExtra(PomodoroService.EXTRA_TOTAL_SECONDS, 1500)
                val running = intent.getBooleanExtra(PomodoroService.EXTRA_RUNNING, false)
                val finished = intent.getBooleanExtra(PomodoroService.EXTRA_FINISHED, false)
                runOnUiThread {
                    webView.evaluateJavascript(
                        "window.onNativeTimerTick && window.onNativeTimerTick($sec, $tot, $running, $finished);",
                        null
                    )
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = Color.parseColor("#080A0F")
        window.navigationBarColor = Color.parseColor("#080A0F")

        PomodoroService.syncFromPrefs(this)
        requestRuntimePermissions()

        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#080A0F"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.cacheMode = WebSettings.LOAD_DEFAULT

            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    syncTimerToWeb()
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest?) {
                    request?.grant(request.resources)
                }
            }

            addJavascriptInterface(NativeBridge(), "AndroidNative")
        }

        setContentView(webView)
        webView.loadUrl("file:///android_asset/index.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else moveTaskToBack(true)
            }
        })
    }

    private fun syncTimerToWeb() {
        PomodoroService.syncFromPrefs(this)
        webView.evaluateJavascript(
            "window.onNativeTimerTick && window.onNativeTimerTick(${PomodoroService.remainingSec}, ${PomodoroService.totalSec}, ${PomodoroService.isRunning}, false);",
            null
        )
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(PomodoroService.ACTION_BROADCAST_TICK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(tickReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(tickReceiver, filter)
        }
        syncTimerToWeb()
    }

    override fun onPause() {
        super.onPause()
        try { unregisterReceiver(tickReceiver) } catch (_: Exception) {}
    }

    private fun requestRuntimePermissions() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 101)
        }
    }

    inner class NativeBridge {
        @JavascriptInterface
        fun startPomodoro(seconds: Int, totalSeconds: Int, skillTitle: String) {
            val intent = Intent(this@MainActivity, PomodoroService::class.java).apply {
                action = PomodoroService.ACTION_START
                putExtra(PomodoroService.EXTRA_SECONDS, seconds)
                putExtra(PomodoroService.EXTRA_TOTAL_SECONDS, totalSeconds)
                putExtra(PomodoroService.EXTRA_SKILL, skillTitle)
            }
            ContextCompat.startForegroundService(this@MainActivity, intent)
        }

        @JavascriptInterface
        fun pausePomodoro() {
            val intent = Intent(this@MainActivity, PomodoroService::class.java).apply {
                action = PomodoroService.ACTION_PAUSE
            }
            startService(intent)
        }

        @JavascriptInterface
        fun stopPomodoro() {
            val intent = Intent(this@MainActivity, PomodoroService::class.java).apply {
                action = PomodoroService.ACTION_STOP
            }
            startService(intent)
        }

        @JavascriptInterface
        fun requestPermissions() {
            runOnUiThread { requestRuntimePermissions() }
        }
    }
}
