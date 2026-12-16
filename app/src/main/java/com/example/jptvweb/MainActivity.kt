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

                        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val js = """
                    (function() {
                        // 1. Tiêm CSS cưỡng chế ẩn toàn bộ thanh menu, banner tím và ép video tràn 100% màn hình
                        if (!document.getElementById('atv-force-fullscreen')) {
                            var style = document.createElement('style');
                            style.id = 'atv-force-fullscreen';
                            style.innerHTML = `
                                html, body {
                                    overflow: hidden !important;
                                    background: #000 !important;
                                    margin: 0 !important;
                                    padding: 0 !important;
                                }
                                * {
                                    transform: none !important;
                                    contain: none !important;
                                }
                                header, nav, footer,
                                [class*="header"], [class*="gnb"], [class*="notice"],
                                [class*="banner"], [class*="app"], [class*="chat"] {
                                    display: none !important;
                                    opacity: 0 !important;
                                    visibility: hidden !important;
                                }
                                video {
                                    position: fixed !important;
                                    top: 0 !important;
                                    left: 0 !important;
                                    width: 100vw !important;
                                    height: 100vh !important;
                                    max-width: 100vw !important;
                                    max-height: 100vh !important;
                                    z-index: 2147483647 !important;
                                    background: #000 !important;
                                    object-fit: contain !important;
                                }
                            `;
                            document.head.appendChild(style);
                        }

                        // 2. Tự động bấm xác nhận 5G, bật tiếng và gọi lệnh phóng to gốc của trình phát
                        var attempts = 0;
                        var timer = setInterval(function() {
                            attempts++;
                            var btns = document.querySelectorAll('button, a, div');
                            for (var i = 0; i < btns.length; i++) {
                                var txt = (btns[i].innerText || '').trim();
                                var label = (btns[i].getAttribute('aria-label') || btns[i].getAttribute('title') || '');
                                if (txt === '확인' || txt === '재생' || btns[i].className.indexOf('btn_play') !== -1 || btns[i].className.indexOf('confirm') !== -1) {
                                    btns[i].click();
                                }
                                if (label.indexOf('전체화면') !== -1 || btns[i].className.indexOf('full') !== -1) {
                                    btns[i].click();
                                }
                            }

                            var v = document.querySelector('video');
                            if (v) {
                                v.muted = false;
                                v.volume = 1.0;
                                v.play().catch(function(){});
                                if (v.requestFullscreen) {
                                    v.requestFullscreen().catch(function(){});
                                }
                            }

                            if (attempts > 25) clearInterval(timer);
                        }, 800);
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
