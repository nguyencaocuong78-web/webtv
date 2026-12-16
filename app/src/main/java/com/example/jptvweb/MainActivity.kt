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

    // Danh sách kênh (bấm Lên/Xuống trên remote để chuyển kênh)
    private val channels = listOf(
        Pair("KBS 1", "https://kbs.co.kr"),
        Pair("KBS 2", "https://kbs.co.kr"),
        Pair("KBS NEWS D", "https://kbs.co.kr")
    )
    private var currentIndex = 0

    // Mã JS tự bấm xác nhận 5G, bật tiếng và kích hoạt toàn màn hình
    private val autoFullscreenJs = """
        (function() {
            var btns = document.querySelectorAll('button, a');
            for (var i = 0; i < btns.length; i++) {
                var t = (btns[i].innerText || '').trim();
                if (t === '확인' || t === '계속하기') {
                    btns[i].click();
                }
            }

            var v = document.querySelector('video');
            if (v && v.readyState >= 2) {
                v.muted = false;
                v.volume = 1.0;
                v.play().catch(function(){});

                v.dispatchEvent(new MouseEvent('mousemove', { bubbles: true }));
                v.dispatchEvent(new MouseEvent('mouseover', { bubbles: true }));
                if (v.parentElement) {
                    v.parentElement.dispatchEvent(new MouseEvent('mousemove', { bubbles: true }));
                }

                document.dispatchEvent(new KeyboardEvent('keydown', { key: 'f', code: 'KeyF', keyCode: 70, which: 70, bubbles: true }));

                var playerContainer = v.closest('[class*="player"], [class*="video"]') || (v.parentElement ? v.parentElement.parentElement : null);
                if (playerContainer) {
                    var pBtns = playerContainer.querySelectorAll('button');
                    if (pBtns.length > 0) {
                        pBtns[pBtns.length - 1].click();
                    }
                }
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
                            $autoFullscreenJs
                            if (attempts > 15) clearInterval(timer);
                        }, 1000);
                    })();
                """.trimIndent()
                view?.evaluateJavascript(loopJs, null)

                // Giả lập cú chạm thật sau 3.5 giây để Android WebView mở khóa quyền Fullscreen
                view?.postDelayed({
                    triggerFullscreenWithTouch()
                }, 3500)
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

    private fun triggerFullscreenWithTouch() {
        if (customView != null) return
        val downTime = SystemClock.uptimeMillis()
        val x = (webView.width / 2).toFloat()
        val y = (webView.height / 2).toFloat()
        val downEvent = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        val upEvent = MotionEvent.obtain(downTime, downTime + 50, MotionEvent.ACTION_UP, x, y, 0)
        webView.dispatchTouchEvent(downEvent)
        webView.dispatchTouchEvent(upEvent)
        downEvent.recycle()
        upEvent.recycle()
        webView.evaluateJavascript(autoFullscreenJs, null)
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
            // Dự phòng: Bấm nút OK / Enter trên remote sẽ kích hoạt bung toàn màn hình ngay nếu chưa full
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (customView == null) {
                    triggerFullscreenWithTouch()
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
