package com.example.jptvweb

import android.annotation.SuppressLint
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

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var fullscreenContainer: FrameLayout
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private val channels = listOf(
        Pair("KBS 1", "https://kbs.co.kr"),
        Pair("KBS 2", "https://kbs.co.kr"),
        Pair("KBS NEWS D", "https://kbs.co.kr")
    )
    private var currentIndex = 0

    // Mã JS tìm chính xác nút phóng to nằm ngay cạnh nút "자막보기" và giữ video luôn chạy
    private val smartFullscreenJs = """
        (function() {
            // 1. Bấm xác nhận cảnh báo mạng di động nếu có
            var allEls = document.querySelectorAll('button, a, div, span');
            for (var i = 0; i < allEls.length; i++) {
                var txt = (allEls[i].innerText || '').trim();
                if (txt === '확인' || txt === '계속하기') {
                    allEls[i].click();
                }
            }

            // 2. Đảm bảo video luôn phát và có tiếng
            var v = document.querySelector('video');
            if (v && v.readyState >= 2) {
                v.muted = false;
                v.volume = 1.0;
                if (v.paused) {
                    v.play().catch(function(){});
                }

                // Đánh thức thanh công cụ player
                v.dispatchEvent(new MouseEvent('mousemove', { bubbles: true }));

                // Cách A: Tìm nút "자막보기" (như trong ảnh) rồi bấm vào phần tử nút nằm ngay bên cạnh nó
                var captionBtn = null;
                for (var j = 0; j < allEls.length; j++) {
                    if ((allEls[j].innerText || '').trim() === '자막보기') {
                        captionBtn = allEls[j];
                        break;
                    }
                }
                if (captionBtn) {
                    var parentBox = captionBtn.parentElement;
                    if (parentBox) {
                        var siblings = parentBox.querySelectorAll('button, a, div[role="button"], span[role="button"], i, svg');
                        if (siblings.length > 0) {
                            siblings[siblings.length - 1].click();
                        }
                        if (captionBtn.nextElementSibling) {
                            captionBtn.nextElementSibling.click();
                        }
                    }
                }

                // Cách B: Gửi phím tắt 'F' của KBS Player
                document.dispatchEvent(new KeyboardEvent('keydown', { key: 'f', code: 'KeyF', keyCode: 70, which: 70, bubbles: true }));
            }
        })();
    """.trimIndent()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemUI()

        val rootLayout = FrameLayout(this)
        webView = WebView(this)
        fullscreenContainer = FrameLayout(this).apply { visibility = View.GONE }

        rootLayout.addView(webView, FrameLayout.LayoutParams(-1, -1))
        rootLayout.addView(fullscreenContainer, FrameLayout.LayoutParams(-1, -1))
        setContentView(rootLayout)

        setupWebView()
        loadChannel(currentIndex)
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
            userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val loopJs = """
                    (function() {
                        var attempts = 0;
                        var timer = setInterval(function() {
                            attempts++;
                            $smartFullscreenJs
                            if (attempts > 15) clearInterval(timer);
                        }, 1000);
                    })();
                """.trimIndent()
                view?.evaluateJavascript(loopJs, null)

                // Tự động chạm đúng góc dưới bên phải khung video sau 4 giây để kích hoạt Fullscreen
                view?.postDelayed({
                    triggerFullscreenSequence()
                }, 4000)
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

                // Ép video chạy tiếp ngay lập tức sau khi đã bung toàn màn hình (không bị đứng hình)
                webView.postDelayed({
                    webView.evaluateJavascript("var v=document.querySelector('video'); if(v){v.muted=false; v.play();}", null)
                }, 500)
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
        val downTime = SystemClock.uptimeMillis()
        val x = webView.width * xRatio
        val y = webView.height * yRatio
        val downEvent = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        val upEvent = MotionEvent.obtain(downTime, downTime + 40, MotionEvent.ACTION_UP, x, y, 0)
        webView.dispatchTouchEvent(downEvent)
        webView.dispatchTouchEvent(upEvent)
        downEvent.recycle()
        upEvent.recycle()
    }

    private fun triggerFullscreenSequence() {
        if (customView != null) return
        // Bước 1: Chạm nhẹ vào vùng góc phải thanh công cụ video (x=95%, y=62%) để hiện thanh điều khiển
        sendTouchAt(0.95f, 0.62f)
        // Bước 2: Sau 300ms bấm tiếp vào nút 2 mũi tên chéo và chạy JS tìm nút cạnh "자막보기"
        webView.postDelayed({
            if (customView == null) {
                sendTouchAt(0.95f, 0.62f)
                webView.evaluateJavascript(smartFullscreenJs, null)
            }
        }, 300)
    }

    private fun loadChannel(index: Int) {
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
            // Bấm nút OK trên remote để kích hoạt bung full ngay nếu mạng load chậm
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (customView == null) {
                    triggerFullscreenSequence()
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
