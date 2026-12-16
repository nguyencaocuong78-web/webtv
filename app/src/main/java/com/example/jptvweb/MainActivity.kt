package com.example.jptvweb // Đổi lại theo package name của bạn

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var statusTextView: TextView
    private val handler = Handler(Looper.getMainLooper())

    // Trạng thái hiện tại: đang phát bình thường hay đang bị mất mạng/VPN
    private var isStreamActive = false
    private var isChecking = false

    // Thay link trang web chứa video của bạn vào đây
    private val targetUrl = "https://onair.kbs.co.kr/m/index.html?sname=onair&stype=live&ch_code=11&ch_type=globalList"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemUI()

        val rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        webView = WebView(this).apply {
            visibility = View.GONE
        }

        statusTextView = TextView(this).apply {
            text = "Đang kiểm tra kết nối mạng và VPN Hàn Quốc..."
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#CC000000")) // Nền đen bán trong suốt nổi bật
            textSize = 22f
            gravity = Gravity.CENTER
            setPadding(40, 40, 40, 40)
        }

        rootLayout.addView(webView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        rootLayout.addView(statusTextView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        setContentView(rootLayout)
        setupWebView()

        // Bắt đầu vòng lặp giám sát mạng và VPN liên tục
        startConnectionMonitor()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            cacheMode = WebSettings.LOAD_NO_CACHE // Không dùng cache cũ để đảm bảo luồng live luôn mới
            userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        }

        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (isStreamActive) {
                    injectFullscreenVideoCSS()
                    handler.postDelayed({ injectFullscreenVideoCSS() }, 2500)
                }
            }

            // Bắt lỗi khi WebView rớt mạng giữa chừng
            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    handleConnectionLost("Mất kết nối tới trang phát video. Đang kiểm tra lại mạng...")
                }
            }
        }
    }

    private fun startConnectionMonitor() {
        if (isChecking || isFinishing) return
        isChecking = true

        thread {
            var currentCountry = ""
            try {
                val url = URL("https://country.is")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 3000
                    readTimeout = 3000
                    requestMethod = "GET"
                }

                if (conn.responseCode == 200) {
                    val response = conn.inputStream.bufferedReader().use { it.readText() }
                    currentCountry = JSONObject(response).optString("country", "")
                }
                conn.disconnect()
            } catch (e: Exception) {
                currentCountry = "ERROR"
            }

            runOnUiThread {
                isChecking = false

                if (currentCountry == "KR") {
                    // Nếu trước đó chưa phát hoặc vừa bị rớt mạng/VPN -> Tải lại trang ngay
                    if (!isStreamActive) {
                        isStreamActive = true
                        statusTextView.visibility = View.GONE
                        webView.visibility = View.VISIBLE
                        webView.loadUrl(targetUrl)
                    }
                    // Đang xem ổn định: kiểm tra định kỳ mỗi 10 giây
                    handler.postDelayed({ startConnectionMonitor() }, 10000)
                } else {
                    // Mất mạng hoặc rớt VPN sang quốc gia khác
                    val message = when (currentCountry) {
                        "ERROR", "" -> "Mất kết nối mạng! Đang chờ khôi phục Internet..."
                        else -> "Mất kết nối VPN Hàn Quốc (IP hiện tại: $currentCountry).\nĐang chờ OpenVPN kết nối lại..."
                    }
                    handleConnectionLost(message)

                    // Đang mất kết nối: kiểm tra dồn dập mỗi 2 giây để mở lại sớm nhất
                    handler.postDelayed({ startConnectionMonitor() }, 2000)
                }
            }
        }
    }

    private fun handleConnectionLost(message: String) {
        if (isStreamActive) {
            isStreamActive = false
            // Dừng tải trang lỗi và ẩn WebView đi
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
                var style = document.createElement('style');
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

                var videos = document.getElementsByTagName('video');
                for (var i = 0; i < videos.length; i++) {
                    videos[i].muted = false;
                    videos[i].play().catch(function(e) {});
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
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
        super.onDestroy()
    }
}
