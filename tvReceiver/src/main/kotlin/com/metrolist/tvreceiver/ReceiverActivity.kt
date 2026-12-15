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
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.atomic.AtomicLong

class ReceiverActivity : Activity() {
    private var rootContainer: FrameLayout? = null
    private var statusOverlay: TextView? = null
    private var webView: WebView? = null
    private var currentUrl: String? = null
    private var activeEpoch: Long = 0L
    private var isClosing: Boolean = false
    private var mainFrameFailed: Boolean = false
    private var retryAttempts: Int = 0
    private var closeReceiverRegistered = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val retryRunnable =
        Runnable {
            val targetUrl = currentUrl
            if (isClosing || isFinishing || isDestroyed || targetUrl == null || !isValidHttpUrl(targetUrl)) {
                return@Runnable
            }
            val view = webView ?: rebuildWebView()
            if (view != null) {
                mainFrameFailed = false
                showStatus("Reconnecting to Metrolist...")
                view.loadUrl(targetUrl)
            }
        }

    private val closeReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context?,
                intent: Intent?,
            ) {
                if (intent?.action != ACTION_CLOSE_RECEIVER) return
                val closeEpoch = intent.getLongExtra(EXTRA_EPOCH, Long.MAX_VALUE)
                if (closeEpoch < activeEpoch) {
                    return
                }
                closeActivityCleanly(notifyPhone = false)
            }
        }

    private val backInvokedCallback: Any? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            OnBackInvokedCallback {
                markSessionClosed(activeEpoch)
                closeActivityCleanly(notifyPhone = true)
            }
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
            markSessionClosed(intent.getLongExtra(EXTRA_EPOCH, latestEpoch.get()))
            finish()
            return
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root =
            FrameLayout(this).apply {
                setBackgroundColor(BG_COLOR)
            }
        rootContainer = root

        val overlay =
            TextView(this).apply {
                setBackgroundColor(BG_COLOR)
                setTextColor(Color.parseColor("#CCFFFFFF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                gravity = Gravity.CENTER
                setPadding(48, 32, 48, 32)
                text = "Connecting to Metrolist..."
                visibility = View.GONE
            }
        statusOverlay = overlay
        root.addView(
            overlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        setContentView(root)
        rebuildWebView()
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

    override fun onResume() {
        super.onResume()
        webView?.onResume()
        webView?.resumeTimers()
    }

    override fun onStop() {
        super.onStop()
        if (!isClosing && !isFinishing && !isChangingConfigurations && currentUrl != null) {
            markSessionClosed(activeEpoch)
            closeActivityCleanly(notifyPhone = true)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveMode()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK) {
            markSessionClosed(activeEpoch)
            closeActivityCleanly(notifyPhone = true)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(retryRunnable)
        unregisterCloseReceiver()
        unregisterBackCallback()
        destroyWebView()
        statusOverlay = null
        rootContainer = null
        val pending = consumePendingRelaunchIfNewer(activeEpoch)
        super.onDestroy()
        if (pending != null) {
            val appCtx = applicationContext
            Handler(Looper.getMainLooper()).post {
                val relaunchIntent =
                    Intent(appCtx, ReceiverActivity::class.java).apply {
                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP,
                        )
                        putExtra(EXTRA_URL, pending.url)
                        putExtra(EXTRA_EPOCH, pending.epoch)
                    }
                runCatching { appCtx.startActivity(relaunchIntent) }
            }
        }
    }

    private fun destroyWebView() {
        val view = webView ?: return
        webView = null
        runCatching {
            (view.parent as? ViewGroup)?.removeView(view)
            view.stopLoading()
            view.loadUrl("about:blank")
            view.destroy()
        }
    }

    private fun rebuildWebView(): WebView? {
        val root = rootContainer ?: return null
        destroyWebView()
        val browser = createWebView()
        webView = browser
        root.addView(
            browser,
            0,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        return browser
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView =
        WebView(this).apply {
            setBackgroundColor(BG_COLOR)
            isFocusable = true
            isFocusableInTouchMode = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            }
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                useWideViewPort = true
                loadWithOverviewMode = true
                cacheMode = WebSettings.LOAD_NO_CACHE
                userAgentString = "$userAgentString MetrolistTvReceiver/2.0"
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

                    override fun onPageStarted(
                        view: WebView?,
                        url: String?,
                        favicon: android.graphics.Bitmap?,
                    ) {
                        if (url != null && isValidHttpUrl(url)) {
                            mainFrameFailed = false
                        }
                    }

                    override fun onPageFinished(
                        view: WebView?,
                        url: String?,
                    ) {
                        if (isClosing || isFinishing || isDestroyed) return
                        if (url != null && isValidHttpUrl(url) && !mainFrameFailed) {
                            mainHandler.removeCallbacks(retryRunnable)
                            retryAttempts = 0
                            hideStatus()
                            view?.requestFocus()
                        }
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?,
                    ) {
                        if (request?.isForMainFrame != true) return
                        val failedUrl = request.url?.toString()
                        if (isClosing || currentUrl == null || failedUrl != currentUrl) return
                        mainFrameFailed = true
                        scheduleReconnectRetry("Reconnecting to Metrolist...")
                    }

                    @SuppressLint("NewApi")
                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: RenderProcessGoneDetail?,
                    ): Boolean {
                        if (view === webView) {
                            webView = null
                        }
                        runCatching {
                            if (view != null) {
                                (view.parent as? ViewGroup)?.removeView(view)
                                view.destroy()
                            }
                        }
                        val targetUrl = currentUrl
                        if (!isClosing && !isFinishing && !isDestroyed && targetUrl != null && isValidHttpUrl(targetUrl)) {
                            showStatus("Recovering display...")
                            mainHandler.post {
                                if (!isClosing && !isFinishing && !isDestroyed && currentUrl == targetUrl) {
                                    val fresh = rebuildWebView()
                                    if (fresh != null) {
                                        mainFrameFailed = false
                                        fresh.loadUrl(targetUrl)
                                    }
                                }
                            }
                        }
                        return true
                    }
                }
            requestFocus()
        }

    private fun showStatus(message: String) {
        val overlay = statusOverlay ?: return
        overlay.text = message
        overlay.visibility = View.VISIBLE
        overlay.bringToFront()
    }

    private fun hideStatus() {
        statusOverlay?.visibility = View.GONE
    }

    private fun scheduleReconnectRetry(message: String) {
        if (isClosing || isFinishing || isDestroyed || currentUrl == null) return
        showStatus(message)
        mainHandler.removeCallbacks(retryRunnable)
        if (retryAttempts >= MAX_RETRY_ATTEMPTS) {
            showStatus("Connection lost. Waiting for phone...")
            return
        }
        val delayMs = (retryAttempts + 1).coerceAtMost(4) * 1_200L
        retryAttempts += 1
        mainHandler.postDelayed(retryRunnable, delayMs)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(EXTRA_INIT_ONLY, false)) {
            finish()
            return
        }
        if (intent.getStringExtra(EXTRA_ACTION) == ACTION_VALUE_CLOSE) {
            val closeEpoch = intent.getLongExtra(EXTRA_EPOCH, Long.MAX_VALUE)
            if (closeEpoch >= activeEpoch) {
                markSessionClosed(closeEpoch)
                closeActivityCleanly(notifyPhone = false)
            }
            return
        }
        val url = intent.getStringExtra(EXTRA_URL)?.trim().orEmpty()
        val incomingEpoch = intent.getLongExtra(EXTRA_EPOCH, 0L)
        if (isValidHttpUrl(url)) {
            if (isClosing || isFinishing || isDestroyed) {
                // Activity is already tearing down from an earlier close; hand off to onDestroy relaunch.
                queuePendingRelaunch(url, maxOf(incomingEpoch, latestEpoch.get()))
                return
            }
            if (incomingEpoch > 0L && incomingEpoch == activeEpoch && url == currentUrl && webView != null) {
                return
            }
            mainHandler.removeCallbacks(retryRunnable)
            val hadPreviousSession = currentUrl != null
            activeEpoch = maxOf(activeEpoch, incomingEpoch)
            currentUrl = url
            retryAttempts = 0
            mainFrameFailed = false
            showStatus("Connecting to Metrolist...")
            val browser =
                if (hadPreviousSession || webView == null) {
                    rebuildWebView()
                } else {
                    webView
                }
            browser?.loadUrl(url)
            browser?.requestFocus()
        } else if (currentUrl == null) {
            hideStatus()
            webView?.loadData(WAITING_HTML, "text/html", "UTF-8")
        }
    }

    private fun closeActivityCleanly(notifyPhone: Boolean) {
        if (isClosing) return
        isClosing = true
        val disconnectTarget = currentUrl
        currentUrl = null
        mainHandler.removeCallbacks(retryRunnable)
        hideStatus()
        if (notifyPhone && disconnectTarget != null && isValidHttpUrl(disconnectTarget)) {
            notifyPhoneDisconnect(disconnectTarget)
        }
        webView?.let { view ->
            runCatching {
                view.stopLoading()
                view.loadUrl("about:blank")
            }
        }
        finish()
    }

    private fun notifyPhoneDisconnect(baseUrl: String) {
        Thread {
            runCatching {
                val parsed = URI(baseUrl)
                val target = URI(parsed.scheme, parsed.userInfo, parsed.host, parsed.port, "/disconnect", null, null)
                val conn = URL(target.toString()).openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 1_200
                conn.readTimeout = 1_200
                conn.setFixedLengthStreamingMode(0)
                conn.doOutput = false
                conn.responseCode
                conn.disconnect()
            }
        }.apply {
            isDaemon = true
            start()
        }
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

    private data class PendingLaunch(
        val url: String,
        val epoch: Long,
    )

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_INIT_ONLY = "initOnly"
        const val EXTRA_ACTION = "action"
        const val EXTRA_EPOCH = "epoch"
        const val ACTION_VALUE_CLOSE = "close"
        const val ACTION_CLOSE_RECEIVER = "com.metrolist.tvreceiver.ACTION_CLOSE"

        private val BG_COLOR = Color.parseColor("#08090D")
        private const val MAX_RETRY_ATTEMPTS = 6

        private val latestEpoch = AtomicLong(0L)
        private val pendingLock = Any()
        private var pendingLaunch: PendingLaunch? = null

        fun beginOpenSession(url: String): Long {
            val epoch = latestEpoch.incrementAndGet()
            synchronized(pendingLock) {
                pendingLaunch = PendingLaunch(url, epoch)
            }
            return epoch
        }

        fun markSessionClosed(minEpoch: Long = 0L): Long {
            val epoch =
                latestEpoch.updateAndGet { current ->
                    maxOf(current, minEpoch) + 1L
                }
            synchronized(pendingLock) {
                if ((pendingLaunch?.epoch ?: 0L) < epoch) {
                    pendingLaunch = null
                }
            }
            return epoch
        }

        private fun queuePendingRelaunch(
            url: String,
            epoch: Long,
        ) {
            synchronized(pendingLock) {
                val existing = pendingLaunch
                if (existing == null || epoch >= existing.epoch) {
                    pendingLaunch = PendingLaunch(url, epoch)
                }
            }
        }

        private fun consumePendingRelaunchIfNewer(destroyedEpoch: Long): PendingLaunch? =
            synchronized(pendingLock) {
                val candidate = pendingLaunch ?: return null
                if (candidate.epoch > destroyedEpoch) {
                    pendingLaunch = null
                    candidate
                } else {
                    if (candidate.epoch == destroyedEpoch) {
                        pendingLaunch = null
                    }
                    null
                }
            }

        fun isValidHttpUrl(url: String): Boolean =
            url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

        private const val WAITING_HTML =
            "<!doctype html><html><body style='background:#08090d;color:#fff;" +
                "font-family:sans-serif;display:flex;align-items:center;justify-content:center;" +
                "height:100vh;margin:0'><div>Metrolist TV Receiver ready</div></body></html>"
    }
}
