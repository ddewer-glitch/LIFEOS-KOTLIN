package com.lifeos.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("monolith_prefs", MODE_PRIVATE)
        if (prefs.getBoolean("secure_screen", true)) {
            window.setFlags(
                WindowManager.LayoutParams.FLAG_SECURE,
                WindowManager.LayoutParams.FLAG_SECURE
            )
        }

        webView = WebView(this)
        setContentView(webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mediaPlaybackRequiresUserGesture = false
        }

        webView.webViewClient = WebViewClient()
        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(NativeBridge(), "AndroidNative")

        PomodoroService.tickListener = { sec, tot, running, finished ->
            runOnUiThread {
                webView.evaluateJavascript(
                    "if(window.onNativeTimerTick) window.onNativeTimerTick($sec, $tot, $running, $finished);",
                    null
                )
            }
        }

        webView.loadUrl("file:///android_asset/index.html")
    }

    inner class NativeBridge {

        @JavascriptInterface
        fun startPomodoro(remSec: Int, totSec: Int, title: String) {
            val intent = Intent(this@MainActivity, PomodoroService::class.java).apply {
                action = PomodoroService.ACTION_START
                putExtra(PomodoroService.EXTRA_REM_SEC, remSec)
                putExtra(PomodoroService.EXTRA_TOT_SEC, totSec)
                putExtra(PomodoroService.EXTRA_TITLE, title)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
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
        fun setWhiteNoise(enabled: Boolean) {
            val intent = Intent(this@MainActivity, PomodoroService::class.java).apply {
                action = PomodoroService.ACTION_NOISE
                putExtra(PomodoroService.EXTRA_NOISE, enabled)
            }
            startService(intent)
        }

        @JavascriptInterface
        fun setBlockedPackages(csv: String) {
            val intent = Intent(this@MainActivity, PomodoroService::class.java).apply {
                action = PomodoroService.ACTION_BLOCK_LIST
                putExtra(PomodoroService.EXTRA_PACKAGES, csv)
            }
            startService(intent)
        }

        @JavascriptInterface
        fun setSecureScreen(enabled: Boolean) {
            getSharedPreferences("monolith_prefs", MODE_PRIVATE)
                .edit()
                .putBoolean("secure_screen", enabled)
                .apply()
            runOnUiThread {
                if (enabled) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
        }

        @JavascriptInterface
        fun requestPermissions() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    ActivityCompat.requestPermissions(
                        this@MainActivity,
                        arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                        101
                    )
                }
            }
        }

        @JavascriptInterface
        fun openUsageStatsSettings() {
            val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            moveTaskToBack(true)
        }
    }
}
