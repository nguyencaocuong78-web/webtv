package com.example.jptvweb

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.*
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var fullscreenContainer: FrameLayout
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var isSequenceRunning = false

    private lateinit var connectivityManager: ConnectivityManager
    private var wasDisconnected = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastVideoTime = -1.0
    private var stallCount = 0

    private val baseOnAirUrl = "https://onair." + "kbs.co.kr/index.html?sname=onair&stype=live&ch_type=globalList&ch_code="
    private val channels = listOf(
        Pair("KBS 1", "${baseOnAirUrl}11"),
        Pair("KBS 2", "${baseOnAirUrl}12"),
        Pair("KBS NEWS D", "${baseOnAirUrl}81")
    )
    private var currentIndex = 0

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) {
            wasDisconnected = true
            mainHandler.post {
                Toast.makeText(this@MainActivity, "Mất kết nối mạng! Đang chờ kết nối lại...", Toast.LENGTH_LONG).show()
            }
        }

        override fun onAvailable(network: Network) {
            if (wasDisconnected) {
                wasDisconnected = false
                mainHandler.post {
                    Toast.makeText(this@MainActivity, "Đã có mạng trở lại, đang tải lại kênh...", Toast.LENGTH_SHORT).show()
                }
                mainHandler.postDelayed({
                    loadChannel(currentIndex)
                }, 3000)
            }
        }
    }

    private val streamWatchdog = object : Runnable {
        override fun run() {
            if (!wasDisconnected && ::webView.isInitialized) {
                webView.evaluateJavascript(
                    "(function(){ var v=document.querySelector('video'); return v ? (v.paused ? 'PAUSED' : v.currentTime.toString()) : 'NONE'; })()"
                ) { res ->
                    val clean = res?.replace("\"", "")?.trim() ?: "NONE"
                    val currentTime = clean.toDoubleOrNull()
                    if (currentTime != null) {
                        if (currentTime == lastVideoTime) {
                            stallCount++
                            if (stallCount >= 2) {
                                stallCount = 0
                                Toast.makeText(this@MainActivity, "Luồng phát bị đứng, đang kết nối lại...", Toast.LENGTH_SHORT).show()
                                loadChannel(currentIndex)
                            }
                        } else {
                            lastVideoTime = currentTime
                            stallCount = 0
                        }
                    }
                }
            }
            mainHandler.postDelayed(this, 15000)
        }
    }

    // Tự tìm nút xác nhận cảnh báo 5G ("확인") và bấm ngay khi nó xuất hiện
    private val dismiss5gWarningJs = """
        (function() {
            var clicked = false;
            var els = document.querySelectorAll('button, a, div, span');
            for (var i = 0; i < els.length; i++) {
                var txt = (els[i].innerText || '').trim();
                if (txt === '확인') {
                    els[i].click();
                    clicked = true;
                }
            }
            return clicked ? "OK" : "WAIT";
        })();
    """.trimIndent()

    // Bước 1 & 2: Đóng thanh màu tím KBS+, ẩn nút TOP, và kéo xuống nửa màn hình
    private val step1ClosePurpleAndScrollJs = """
        (function() {
            var els = document.querySelectorAll('div, section, aside');
            for (var i = 0; i < els.length; i++) {
                var txt = (els[i].innerText || '');
                if (txt.indexOf('앱에서 보기') !== -1 || txt.indexOf('KBS+') !== -1) {
                    var rect = els[i].getBoundingClientRect();
                    if (rect.height > 20 && rect.height < 140) {
                        var closeBtn = els[i].querySelector('button, [class*="close"], [aria-label*="닫기"]');
                        if (closeBtn) {
                            closeBtn.click();
                        } else {
                            els[i].style.setProperty('display', 'none', 'important');
                        }
                    }
                }
            }

            var allBtns = document.querySelectorAll('button, a, div, span');
            for (var j = 0; j < allBtns.length; j++) {
                var t = (allBtns[j].innerText || '').trim();
                if (t.indexOf('TOP') !== -1 && t.length <= 8) {
                    allBtns[j].style.setProperty('display', 'none', 'important');
                }
            }

            window.scrollTo({ top: 260, behavior: 'instant' });

            var v = document.querySelector('video');
            if (v) {
                v.muted = false;
                v.volume = 1.0;
            }
        })();
    """.trimIndent()

    // Bước 4: Đo tọa độ nút phóng to vừa hiện ra sau khi chạm giữa màn hình
    private val step3FindFullscreenBtnJs = """
        (function() {
            var allEls = document.querySelectorAll('button, a, div, span');
            var captionBtn = null;
            for (var i = 0; i < allEls.length; i++) {
                var t = (allEls[i].innerText || '').trim();
                if (t === '자막보기' || t === '자막끄기') {
                    captionBtn = allEls[i];
                    break;
                }
            }

            if (captionBtn) {
                var r = captionBtn.getBoundingClientRect();
                if (r.width > 0 && r.height > 0) {
                    var targetX = (r.right + 38) / window.innerWidth;
                    var targetY = (r.top + r.height / 2) / window.innerHeight;
                    return targetX + "," + targetY;
                }
            }

            var v = document.querySelector('video');
            if (v) {
                var vr = v.getBoundingClientRect();
                if (vr.width > 0 && vr.height > 0) {
                    var fx = (vr.right - 35) / window.innerWidth;
                    var fy = (vr.bottom - 30) / window.innerHeight;
                    return fx + "," + fy;
                }
            }
            return "";
        })();
    """.trimIndent()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemUI()

        val rootLayout = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        webView = WebView(this).apply { setBackgroundColor(Color.BLACK) }
        fullscreenContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }

        rootLayout.addView(webView, FrameLayout.LayoutParams(-1, -1))
        rootLayout.addView(fullscreenContainer, FrameLayout.LayoutParams(-1, -1))
        setContentView(rootLayout)

        setupNetworkMonitor()
        setupWebView()
        loadChannel(currentIndex)
        mainHandler.postDelayed(streamWatchdog, 20000)
    }

    private fun setupNetworkMonitor() {
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val activeNet = connectivityManager.activeNetwork
        val caps = connectivityManager.getNetworkCapabilities(activeNet)
        val hasInternet = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        if (!hasInternet) {
            wasDisconnected = true
            Toast.makeText(this, "Box chưa có kết nối mạng!", Toast.LENGTH_LONG).show()
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        connectivityManager.registerNetworkCallback(request, networkCallback)
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacksAndMessages(null)
        try {
            connectivityManager.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {}
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.isFocusable = true
        webView.isFocusableInTouchMode = true
        webView.requestFocus()

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            setSupportMultipleWindows(false)
            userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val targetUrl = request?.url?.toString() ?: return false
                if (targetUrl.contains("youtube.com") || targetUrl.contains("youtu.be") ||
                    targetUrl.contains("google.com") || targetUrl.contains("intent://")) {
                    return true
                }
                return false
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request?.isForMainFrame == true) {
                    wasDisconnected = true
                    Toast.makeText(this@MainActivity, "Lỗi kết nối mạng (${error?.description})", Toast.LENGTH_SHORT).show()
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)

                // Quét liên tục mỗi 600ms trong 5 giây đầu để bấm ngay nút "확인" của bảng cảnh báo 5G
                val autoClick5g = """
                    (function() {
                        var count = 0;
                        var t = setInterval(function() {
                            count++;
                            var res = ($dismiss5gWarningJs);
                            if (res === "OK" || count > 10) clearInterval(t);
                        }, 600);
                    })();
                """.trimIndent()
                view?.evaluateJavascript(autoClick5g, null)

                // Dự phòng: gửi 1 cú chạm vật lý đúng vị trí nút "확인" (0.50f, 0.34f) sau 2.5 giây nếu nút chưa đóng
                view?.postDelayed({
                    view.evaluateJavascript(dismiss5gWarningJs) { res ->
                        if (res?.contains("WAIT") == true) {
                            sendTouchAt(0.50f, 0.34f)
                        }
                    }
                }, 2500)

                // Đợi tổng cộng 7.5 giây (sau khi bảng 5G đã đóng và video đã chạy) rồi mới thực hiện chuỗi 5 bước bung full
                if (!isSequenceRunning) {
                    isSequenceRunning = true
                    view?.postDelayed({
                        runStepByStepFullscreen()
                    }, 7500)
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback
                fullscreenContainer.addView(view)
                fullscreenContainer.visibility = View.VISIBLE
                webView.visibility = View.GONE
                hideSystemUI()

                webView.postDelayed({
                    webView.evaluateJavascript("var v=document.querySelector('video'); if(v){v.muted=false; v.play();}", null)
                }, 400)
                webView.postDelayed({
                    webView.evaluateJavascript("var v=document.querySelector('video'); if(v && v.paused){v.play();}", null)
                }, 1200)
            }

            override fun onHideCustomView() {
                fullscreenContainer.removeAllViews()
                fullscreenContainer.visibility = View.GONE
                webView.visibility = View.VISIBLE
                customViewCallback?.onCustomViewHidden()
                customView = null
                hideSystemUI()
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                request?.grant(request.resources)
            }
        }
    }

    private fun sendTouchAt(xRatio: Float, yRatio: Float) {
        val safeX = xRatio.coerceIn(0.02f, 0.99f)
        val safeY = yRatio.coerceIn(0.02f, 0.99f)
        val downTime = SystemClock.uptimeMillis()
        val x = webView.width * safeX
        val y = webView.height * safeY
        val downEvent = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        val upEvent = MotionEvent.obtain(downTime, downTime + 45, MotionEvent.ACTION_UP, x, y, 0)
        webView.dispatchTouchEvent(downEvent)
        webView.dispatchTouchEvent(upEvent)
        downEvent.recycle()
        upEvent.recycle()
    }

    private fun runStepByStepFullscreen() {
        isSequenceRunning = false
        if (customView != null) return

        webView.evaluateJavascript(step1ClosePurpleAndScrollJs, null)

        webView.postDelayed({
            if (customView == null) {
                sendTouchAt(0.50f, 0.50f)

                webView.postDelayed({
                    if (customView == null) {
                        webView.evaluateJavascript(step3FindFullscreenBtnJs) { result ->
                            val clean = result?.replace("\"", "")?.trim() ?: ""
                            val parts = clean.split(",")
                            val targetX = parts.getOrNull(0)?.toFloatOrNull() ?: 0.95f
                            val targetY = parts.getOrNull(1)?.toFloatOrNull() ?: 0.92f
                            sendTouchAt(targetX, targetY)
                        }
                    }
                }, 600)
            }
        }, 800)
    }

    private fun loadChannel(index: Int) {
        if (channels.isEmpty()) return
        isSequenceRunning = false
        lastVideoTime = -1.0
        stallCount = 0
        if (customView != null) {
            webView.webChromeClient?.onHideCustomView()
        }
        val (name, url) = channels[index]
        Toast.makeText(this, "Đang mở: $name", Toast.LENGTH_SHORT).show()
        webView.loadUrl(url)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                currentIndex = (currentIndex + 1) % channels.size
                loadChannel(currentIndex)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                currentIndex = if (currentIndex - 1 < 0) channels.size - 1 else currentIndex - 1
                loadChannel(currentIndex)
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (customView == null) {
                    runStepByStepFullscreen()
                    return true
                }
            }
            KeyEvent.KEYCODE_BACK -> {
                if (customView != null) {
                    webView.webChromeClient?.onHideCustomView()
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun hideSystemUI() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).let { controller ->
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}
