package com.metrolist.tvreceiver

import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher

class ReceiverActivity : Activity() {
    private var webView: WebView? = null
    private var currentUrl: String? = null
    private var closeReceiverRegistered = false

    private val closeReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context?,
                intent: Intent?,
            ) {
                if (intent?.action == ACTION_CLOSE_RECEIVER) {
                    closeActivityCleanly()
                }
            }
        }

    private val backInvokedCallback: Any? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            OnBackInvokedCallback { closeActivityCleanly() }
        } else {
            null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ReceiverService.start(this)

        if (intent?.getBooleanExtra(EXTRA_INIT_ONLY, false) == true) {
            finish()
            return
        }
        if (intent?.getStringExtra(EXTRA_ACTION) == ACTION_VALUE_CLOSE) {
            closeActivityCleanly()
            return
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root =
            FrameLayout(this).apply {
                setBackgroundColor(Color.BLACK)
            }
        val browser = createWebView()
        webView = browser
        root.addView(
            browser,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        setContentView(root)
        applyImmersiveMode()
        registerCloseReceiver()
        registerBackCallback()

        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveMode()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
            closeActivityCleanly()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        unregisterCloseReceiver()
        unregisterBackCallback()
        webView?.let { view ->
            (view.parent as? android.view.ViewGroup)?.removeView(view)
            view.stopLoading()
            view.loadUrl("about:blank")
            view.destroy()
        }
        webView = null
        super.onDestroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView =
        WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            isFocusable = true
            isFocusableInTouchMode = true
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                useWideViewPort = true
                loadWithOverviewMode = true
                cacheMode = WebSettings.LOAD_NO_CACHE
                userAgentString = "$userAgentString MetrolistTvReceiver/1.0"
            }
            webChromeClient = WebChromeClient()
            webViewClient =
                object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): Boolean {
                        val scheme = request?.url?.scheme?.lowercase()
                        return scheme != "http" && scheme != "https"
                    }
                }
            requestFocus()
        }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(EXTRA_INIT_ONLY, false)) {
            finish()
            return
        }
        if (intent.getStringExtra(EXTRA_ACTION) == ACTION_VALUE_CLOSE) {
            closeActivityCleanly()
            return
        }
        val url = intent.getStringExtra(EXTRA_URL)?.trim().orEmpty()
        if (isValidHttpUrl(url)) {
            if (url != currentUrl) {
                currentUrl = url
                webView?.loadUrl(url)
            } else {
                webView?.reload()
            }
        } else if (currentUrl == null) {
            webView?.loadData(WAITING_HTML, "text/html", "UTF-8")
        }
    }

    private fun closeActivityCleanly() {
        webView?.loadUrl("about:blank")
        finish()
    }

    private fun applyImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.systemBars())
                controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerCloseReceiver() {
        if (closeReceiverRegistered) return
        val filter = IntentFilter(ACTION_CLOSE_RECEIVER)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(closeReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(closeReceiver, filter)
        }
        closeReceiverRegistered = true
    }

    private fun unregisterCloseReceiver() {
        if (!closeReceiverRegistered) return
        runCatching { unregisterReceiver(closeReceiver) }
        closeReceiverRegistered = false
    }

    private fun registerBackCallback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val callback = backInvokedCallback as? OnBackInvokedCallback ?: return
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                callback,
            )
        }
    }

    private fun unregisterBackCallback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val callback = backInvokedCallback as? OnBackInvokedCallback ?: return
            runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback) }
        }
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_INIT_ONLY = "initOnly"
        const val EXTRA_ACTION = "action"
        const val ACTION_VALUE_CLOSE = "close"
        const val ACTION_CLOSE_RECEIVER = "com.metrolist.tvreceiver.ACTION_CLOSE"

        fun isValidHttpUrl(url: String): Boolean =
            url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

        private const val WAITING_HTML =
            "<!doctype html><html><body style='background:#08090d;color:#fff;" +
                "font-family:sans-serif;display:flex;align-items:center;justify-content:center;" +
                "height:100vh;margin:0'><div>Metrolist TV Receiver ready</div></body></html>"
    }
}
