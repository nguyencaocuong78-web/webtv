package com.example.jptvweb

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Bundle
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
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var fullscreenContainer: FrameLayout
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    // Thay bằng link Raw file channels.json của bạn trên GitHub
    private val configJsonUrl = "https://githubusercontent.com"

    private var channels = mutableListOf(
        Pair("KBS 1", "https://onair." + "kbs.co.kr/index.html?sname=onair&stype=live&ch_type=globalList&ch_code=11")
    )
    private var currentIndex = 0

    // Bước 1: Bấm xác nhận 5G, XÓA SẠCH thanh màu tím KBS+ và nút tròn TOP, sau đó cuộn video sát mép trên
    private val preparePlayerJs = """
        (function() {
            var allEls = document.querySelectorAll('button, a, div, span');
            for (var i = 0; i < allEls.length; i++) {
                var el = allEls[i];
                if (!el || !el.parentElement) continue;
                var txt = (el.innerText || '').trim();
                var cls = (el.className || '').toString().toLowerCase();

                // Tự bấm nút xác nhận mạng di động nếu có
                if (txt === '확인' || txt === '계속하기') {
                    el.click();
                }

                // Xóa sạch nút tròn TOP đang che nút phóng to ở góc dưới phải
                if (txt.indexOf('TOP') !== -1 && txt.length <= 10) {
                    el.style.setProperty('display', 'none', 'important');
                    if (el.parentElement && (el.parentElement.innerText || '').trim().length <= 10) {
                        el.parentElement.style.setProperty('display', 'none', 'important');
                    }
                }
                if (cls.indexOf('btn_top') !== -1 || cls.indexOf('go_top') !== -1 || cls.indexOf('scroll-top') !== -1) {
                    el.style.setProperty('display', 'none', 'important');
                }

                // Xóa sạch thanh banner tím "KBS+ 앱에서 보기" để không bao giờ bấm nhầm
                if (txt.indexOf('앱에서 보기') !== -1 || txt.indexOf('KBS+') !== -1) {
                    var targetBox = el;
                    for (var k = 0; k < 5; k++) {
                        if (targetBox.parentElement && targetBox.parentElement.tagName !== 'BODY') {
                            var r = targetBox.getBoundingClientRect();
                            if (r.height > 20 && r.height < 130 && r.width > 150) {
                                targetBox.style.setProperty('display', 'none', 'important');
                            }
                            targetBox = targetBox.parentElement;
                        }
                    }
                }
            }

            var v = document.querySelector('video');
            if (v) {
                v.muted = false;
                v.volume = 1.0;
                v.scrollIntoView({ behavior: 'instant', block: 'start' });
            }
        })();
    """.trimIndent()

    // Bước 2 (chạy SAU khi chạm đánh thức thanh điều khiển): Đo tọa độ nút phóng to cạnh "자막보기 / 자막끄기"
    private val findFullscreenBtnCoordsJs = """
        (function() {
            var v = document.querySelector('video');
            if (!v) return "";
            v.scrollIntoView({ behavior: 'instant', block: 'start' });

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

            var vr = v.getBoundingClientRect();
            if (vr.width > 0 && vr.height > 0) {
                var fx = (vr.right - 35) / window.innerWidth;
                var fy = (vr.bottom - 30) / window.innerHeight;
                return fx + "," + fy;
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

        setupWebView()
        loadCachedChannels()
        fetchRemoteChannels()
    }

    private fun loadCachedChannels() {
        val prefs = getSharedPreferences("jptv_prefs", Context.MODE_PRIVATE)
        val cachedJson = prefs.getString("channels_json", null)
        if (!cachedJson.isNullOrEmpty()) {
            parseAndApplyJson(cachedJson)
        }
        loadChannel(0)
    }

    private fun fetchRemoteChannels() {
        thread {
            try {
                val conn = URL(configJsonUrl).openConnection() as HttpURLConnection
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                if (text.trim().startsWith("[")) {
                    getSharedPreferences("jptv_prefs", Context.MODE_PRIVATE)
                        .edit().putString("channels_json", text).apply()
                    runOnUiThread {
                        val oldUrl = channels.getOrNull(currentIndex)?.second
                        parseAndApplyJson(text)
                        val newUrl = channels.getOrNull(0)?.second
                        if (oldUrl != newUrl && newUrl != null) {
                            currentIndex = 0
                            loadChannel(0)
                        }
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun parseAndApplyJson(jsonStr: String) {
        try {
            val arr = JSONArray(jsonStr)
            val newList = mutableListOf<Pair<String, String>>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val name = obj.optString("name", "Kênh ${i + 1}")
                val url = obj.optString("url", "")
                if (url.isNotEmpty()) {
                    newList.add(Pair(name, url))
                }
            }
            if (newList.isNotEmpty()) {
                channels = newList
            }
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
            userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val loopJs = """
                    (function() {
                        var attempts = 0;
                        var timer = setInterval(function() {
                            attempts++;
                            $preparePlayerJs
                            if (attempts > 15) clearInterval(timer);
                        }, 800);
                    })();
                """.trimIndent()
                view?.evaluateJavascript(loopJs, null)

                view?.postDelayed({ triggerSmartFullscreen() }, 4500)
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

    private fun triggerSmartFullscreen() {
        if (customView != null) return
        // Đảm bảo thanh tím KBS+ và nút TOP đã bị ẩn sạch trước khi chạm
        webView.evaluateJavascript(preparePlayerJs, null)

        // Bước 1: Chạm vào vùng trống góc dưới bên trái video (x=0.30f, y=0.70f) — tránh xa thanh tím ở trên và các nút ở góc phải
        webView.postDelayed({
            sendTouchAt(0.30f, 0.70f)
        }, 350)

        // Bước 2: Đợi 500ms cho thanh điều khiển vừa hiện lên -> đo tọa độ nút phóng to và bấm vào nó
        webView.postDelayed({
            if (customView == null) {
                webView.evaluateJavascript(findFullscreenBtnCoordsJs) { result ->
                    val clean = result?.replace("\"", "")?.trim() ?: ""
                    val parts = clean.split(",")
                    val targetX = parts.getOrNull(0)?.toFloatOrNull() ?: 0.95f
                    val targetY = parts.getOrNull(1)?.toFloatOrNull() ?: 0.94f

                    sendTouchAt(targetX, targetY)
                }
            }
        }, 850)
    }

    private fun loadChannel(index: Int) {
        if (channels.isEmpty()) return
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
                    triggerSmartFullscreen()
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
