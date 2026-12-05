package com.lifeos.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : Activity() {

    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Тёмный системный статус-бар и навигация без белых вспышек
        window.statusBarColor = Color.parseColor("#111110")
        window.navigationBarColor = Color.parseColor("#111110")

        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#111110"))
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                cacheMode = WebSettings.LOAD_DEFAULT
                mediaPlaybackRequiresUserGesture = false
            }
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            addJavascriptInterface(MonolithBridge(this@MainActivity), "MonolithNative")
        }

        setContentView(webView)
        webView.loadUrl("file:///android_asset/index.html")
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    inner class MonolithBridge(private val context: Context) {

        @JavascriptInterface
        fun requestNotificationPermission() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                    != PackageManager.PERMISSION_GRANTED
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
        fun openUsageAccessSettings() {
            val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            context.startActivity(intent)
        }

        @JavascriptInterface
        fun setSecureScreen(enabled: Boolean) {
            runOnUiThread {
                if (enabled) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
        }

        @JavascriptInterface
        fun startPomodoro(minutes: Int, whiteNoise: Boolean) {
            val intent = Intent(context, PomodoroService::class.java).apply {
                action = "ACTION_START"
                putExtra("MINUTES", minutes)
                putExtra("WHITE_NOISE", whiteNoise)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        @JavascriptInterface
        fun stopPomodoro() {
            val intent = Intent(context, PomodoroService::class.java).apply {
                action = "ACTION_STOP"
            }
            context.startService(intent)
        }

        @JavascriptInterface
        fun toggleWhiteNoise(enabled: Boolean) {
            val intent = Intent(context, PomodoroService::class.java).apply {
                action = "ACTION_NOISE"
                putExtra("WHITE_NOISE", enabled)
            }
            context.startService(intent)
        }
    }
}
