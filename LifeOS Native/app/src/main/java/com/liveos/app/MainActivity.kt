package com.lifeos.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var speechRecognizer: SpeechRecognizer? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("monolith_prefs", MODE_PRIVATE)
        if (prefs.getBoolean("secure_screen", false)) {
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
            cacheMode = WebSettings.LOAD_NO_CACHE
            mediaPlaybackRequiresUserGesture = false
        }
        webView.clearCache(true)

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

    private fun startNativeVoiceInternal() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 102)
            return
        }

        try {
            speechRecognizer?.destroy()
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        webView.evaluateJavascript("if(window.onNativeVoiceState) window.onNativeVoiceState('listening', '');", null)
                    }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        webView.evaluateJavascript("if(window.onNativeVoiceState) window.onNativeVoiceState('processing', '');", null)
                    }
                    override fun onError(error: Int) {
                        webView.evaluateJavascript("if(window.onNativeVoiceState) window.onNativeVoiceState('error', '');", null)
                    }
                    override fun onResults(results: Bundle?) {
                        val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val text = list?.firstOrNull() ?: ""
                        val safe = JSONObject.quote(text)
                        webView.evaluateJavascript("if(window.onNativeVoiceResult) window.onNativeVoiceResult($safe);", null)
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val list = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val text = list?.firstOrNull() ?: ""
                        val safe = JSONObject.quote(text)
                        webView.evaluateJavascript("if(window.onNativeVoiceState) window.onNativeVoiceState('partial', $safe);", null)
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            }
            speechRecognizer?.startListening(intent)
        } catch (_: Exception) {
            webView.evaluateJavascript("if(window.onNativeVoiceState) window.onNativeVoiceState('error', '');", null)
        }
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
        fun dismissAlarm() {
            val intent = Intent(this@MainActivity, PomodoroService::class.java).apply {
                action = PomodoroService.ACTION_DISMISS_ALARM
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
        fun startVoiceRecognition() {
            runOnUiThread { startNativeVoiceInternal() }
        }

        @JavascriptInterface
        fun requestPermissions() {
            val perms = mutableListOf<String>()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.RECORD_AUDIO)
            }
            if (perms.isNotEmpty()) {
                ActivityCompat.requestPermissions(this@MainActivity, perms.toTypedArray(), 101)
            }
        }

        @JavascriptInterface
        fun openUsageStatsSettings() {
            val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        }

        @JavascriptInterface
        fun openOverlaySettings() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this@MainActivity)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                startActivity(intent)
            }
        }
    }

    override fun onDestroy() {
        speechRecognizer?.destroy()
        super.onDestroy()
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
