package com.example.jptvweb

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.KeyEvent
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

    // Thay danh sách link web các kênh Nhật của bạn tại đây
    private val channels = listOf(
        Pair("KBS1", "https://onair.kbs.co.kr/m/index.html?sname=onair&stype=live&ch_code=11&ch_type=globalList"),
            )
    private var currentIndex = 0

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
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
        }

                                // Đảm bảo WebView luôn nhận phím từ điều khiển TV
        webView.isFocusable = true
        webView.isFocusableInTouchMode = true
        webView.requestFocus()

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val js = """
                    (function() {
                        var clickedConfirm = false;
                        var clickedFull = false;
                        var attempts = 0;

                        var timer = setInterval(function() {
                            attempts++;

                            // 1. Tự động bấm nút xác nhận mạng di động (nếu xuất hiện)
                            if (!clickedConfirm) {
                                var confirmBtns = document.querySelectorAll('button, a');
                                for (var i = 0; i < confirmBtns.length; i++) {
                                    var t = (confirmBtns[i].innerText || '').trim();
                                    if (t === '확인' || t === '계속하기') {
                                        confirmBtns[i].click();
                                        clickedConfirm = true;
                                        break;
                                    }
                                }
                            }

                            // 2. Khi video đã chạy, bật tiếng và tự bấm nút Fullscreen gốc của trình phát
                            var v = document.querySelector('video');
                            if (v && v.readyState >= 2) {
                                v.muted = false;
                                v.volume = 1.0;
                                v.play().catch(function(){});

                                if (!clickedFull) {
                                    // Tìm nút phóng to toàn màn hình của trình phát KBS
                                    var allBtns = document.querySelectorAll('button');
                                    for (var j = 0; j < allBtns.length; j++) {
                                        var label = (allBtns[j].getAttribute('aria-label') || allBtns[j].getAttribute('title') || allBtns[j].innerText || '');
                                        if (label.indexOf('전체화면') !== -1 || label.toLowerCase().indexOf('fullscreen') !== -1) {
                                            allBtns[j].click();
                                            clickedFull = true;
                                            break;
                                        }
                                    }
                                    // Dự phòng: gọi thẳng API toàn màn hình của khung chứa player
                                    if (!clickedFull) {
                                        var playerBox = v.parentElement;
                                        if (playerBox && playerBox.requestFullscreen) {
                                            playerBox.requestFullscreen().catch(function(){});
                                            clickedFull = true;
                                        }
                                    }
                                }
                            }

                            if (attempts > 30 || (clickedConfirm && clickedFull)) {
                                clearInterval(timer);
                            }
                        }, 1000);
                    })();
                """.trimIndent()
                view?.evaluateJavascript(js, null)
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

    private fun loadChannel(index: Int) {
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
