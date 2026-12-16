package com.example.jptvweb // Đổi lại theo package name của bạn

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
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
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var rootLayout: FrameLayout
    private lateinit var webView: WebView
    private lateinit var statusTextView: TextView
    private val handler = Handler(Looper.getMainLooper())

    // Thay link trang web chứa video của bạn vào đây
    private val targetUrl = "https://onair.kbs.co.kr/m/index.html?sname=onair&stype=live&ch_code=11&ch_type=globalList"

    // Biến quản lý trạng thái
    private var isStreamActive = false
    private var isCheckingNetwork = false
    private var lastVideoTime = -1.0
    private var freezeCount = 0
    private var lastBackPressTime = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemUI()

        rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        statusTextView = TextView(this).apply {
            text = "Đang khởi tạo hệ thống và kiểm tra VPN Hàn Quốc..."
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#DD000000"))
            textSize = 22f
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }

        initWebView()
        rootLayout.addView(statusTextView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        setContentView(rootLayout)

        // Khởi chạy 3 tiến trình giám sát tự động
        startConnectionMonitor()
        startVideoFreezeWatchdog()
        schedulePeriodicMemoryCleanup()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun initWebView() {
        webView = WebView(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.BLACK)
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            cacheMode = WebSettings.LOAD_NO_CACHE
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"
        }

        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (isStreamActive && url != "about:blank") {
                    injectFullscreenVideoCSS()
                    handler.postDelayed({ injectFullscreenVideoCSS() }, 2000)
                    handler.postDelayed({ injectFullscreenVideoCSS() }, 5000)
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    handleConnectionLost("Không thể tải trang phát video. Đang kiểm tra lại mạng...")
                }
            }

            // Tự động phục hồi nếu tiến trình đồ họa của WebView bị tràn RAM và sập
            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?
            ): Boolean {
                rootLayout.removeView(webView)
                webView.destroy()
                isStreamActive = false
                initWebView()
                rootLayout.addView(webView, 0, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                ))
                handleConnectionLost("Trình phát vừa được làm mới để tối ưu bộ nhớ. Đang kết nối lại...")
                return true
            }
        }

        rootLayout.addView(webView, 0, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
    }

    // 1. Giám sát mạng & IP Hàn Quốc (có API dự phòng)
    private fun startConnectionMonitor() {
        if (isCheckingNetwork || isFinishing) return
        isCheckingNetwork = true

        thread {
            val country = fetchCurrentCountry()

            runOnUiThread {
                isCheckingNetwork = false

                if (country == "KR") {
                    if (!isStreamActive) {
                        reloadStream("Đã kết nối VPN Hàn Quốc. Đang mở kênh...")
                    }
                    // Mạng ổn định: kiểm tra định kỳ mỗi 10 giây
                    handler.postDelayed({ startConnectionMonitor() }, 10000)
                } else {
                    val message = when (country) {
                        "ERROR", "" -> "Mất kết nối Internet! Đang chờ khôi phục mạng..."
                        else -> "Mất VPN Hàn Quốc (IP hiện tại: $country).\nĐang chờ OpenVPN kết nối lại..."
                    }
                    handleConnectionLost(message)
                    // Đang lỗi: kiểm tra nhanh mỗi 2 giây
                    handler.postDelayed({ startConnectionMonitor() }, 2000)
                }
            }
        }
    }

    private fun fetchCurrentCountry(): String {
        val apis = listOf(
            Pair("https://country.is", "country"),
            Pair("https://ipwho.is", "country_code")
        )
        for ((endpoint, jsonKey) in apis) {
            try {
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 3000
                    readTimeout = 3000
                    requestMethod = "GET"
                }
                if (conn.responseCode == 200) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val code = JSONObject(body).optString(jsonKey, "")
                    conn.disconnect()
                    if (code.isNotEmpty()) return code
                }
                conn.disconnect()
            } catch (_: Exception) {
                // Thử tiếp API dự phòng
            }
        }
        return "ERROR"
    }

    // 2. Watchdog phát hiện video bị đứng hình (buffering vô tận)
    private fun startVideoFreezeWatchdog() {
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (isStreamActive && webView.visibility == View.VISIBLE) {
                    val checkJs = """
                        (function() {
                            var v = document.querySelector('video');
                            if (!v) return -1;
                            return v.currentTime;
                        })();
                    """.trimIndent()

                    webView.evaluateJavascript(checkJs) { result ->
                        val currentTime = result?.toDoubleOrNull() ?: -1.0
                        if (currentTime > 0) {
                            if (currentTime == lastVideoTime) {
                                freezeCount++
                                // Đứng hình liên tục 3 lần kiểm tra (15 giây) -> Tự tải lại trang
                                if (freezeCount >= 3) {
                                    freezeCount = 0
                                    lastVideoTime = -1.0
                                    reloadStream("Phát hiện luồng video bị đứng hình. Đang tải lại kênh...")
                                }
                            } else {
                                freezeCount = 0
                                lastVideoTime = currentTime
                            }
                        }
                    }
                }
                handler.postDelayed(this, 5000)
            }
        }, 10000)
    }

    // 3. Tự dọn cache mỗi 6 tiếng để tránh tràn RAM khi chạy 24/7
    private fun schedulePeriodicMemoryCleanup() {
        val sixHoursMs = 6 * 60 * 60 * 1000L
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (isStreamActive) {
                    webView.clearCache(true)
                    reloadStream("Đang làm mới bộ nhớ định kỳ...")
                }
                handler.postDelayed(this, sixHoursMs)
            }
        }, sixHoursMs)
    }

    private fun reloadStream(notice: String) {
        isStreamActive = true
        freezeCount = 0
        lastVideoTime = -1.0
        statusTextView.text = notice
        statusTextView.visibility = View.GONE
        webView.visibility = View.VISIBLE
        webView.loadUrl(targetUrl)
    }

    private fun handleConnectionLost(message: String) {
        if (isStreamActive) {
            isStreamActive = false
            freezeCount = 0
            lastVideoTime = -1.0
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.visibility = View.GONE
        }
        statusTextView.text = message
        statusTextView.visibility = View.VISIBLE
    }

    private fun injectFullscreenVideoCSS() {
        val js = """
            (function() {
                var styleId = 'box-player-fullscreen-style';
                if (!document.getElementById(styleId)) {
                    var style = document.createElement('style');
                    style.id = styleId;
                    style.innerHTML = `
                        html, body {
                            margin: 0 !important;
                            padding: 0 !important;
                            overflow: hidden !important;
                            background: #000 !important;
                        }
                        video {
                            position: fixed !important;
                            top: 0 !important;
                            left: 0 !important;
                            width: 100vw !important;
                            height: 100vh !important;
                            object-fit: contain !important;
                            z-index: 2147483647 !important;
                            background: #000 !important;
                        }
                    `;
                    document.head.appendChild(style);
                }

                var videos = document.getElementsByTagName('video');
                for (var i = 0; i < videos.length; i++) {
                    videos[i].muted = false;
                    videos[i].volume = 1.0;
                    videos[i].play().catch(function(e) {});
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    // Hỗ trợ điều khiển từ xa (Remote TV)
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                Toast.makeText(this, "Đang tải lại kênh...", Toast.LENGTH_SHORT).show()
                if (isStreamActive) reloadStream("Đang tải lại...")
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                val now = System.currentTimeMillis()
                if (now - lastBackPressTime < 2000) {
                    finish()
                } else {
                    lastBackPressTime = now
                    Toast.makeText(this, "Bấm Back lần nữa để thoát ứng dụng", Toast.LENGTH_SHORT).show()
                }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun hideSystemUI() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_FULLSCREEN
        )
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUI()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        webView.destroy()
        super.onDestroy()
    }
}
