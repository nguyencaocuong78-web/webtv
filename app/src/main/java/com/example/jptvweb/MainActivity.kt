package com.example.jptvweb

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Color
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
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private lateinit var rootLayout: FrameLayout
    private lateinit var webView: WebView
    private lateinit var statusTextView: TextView
    private val handler = Handler(Looper.getMainLooper())

    // 1. Thay link Raw file channels.json trên GitHub của bạn vào đây
    private val remoteConfigUrl = "https://raw.githubusercontent.com/nguyencaocuong78-web/webtv/refs/heads/main/channels.json"
    // 2. Đặt link Raw file version.json của bạn ngay tại đây
    private val versionCheckUrl = "https://raw.githubusercontent.com/nguyencaocuong78-web/webtv/refs/heads/main/version.json"
    private var isUpdating = false
    
    // 2. Danh sách dự phòng cứng (dùng khi mới cài app lần đầu và chưa tải kịp JSON)
    private val defaultChannels = listOf(
        Pair("KBS1", "https://onair.kbs.co.kr/m/index.html?sname=onair&stype=live&ch_code=11&ch_type=globalList"),
        Pair("KBS2", "https://onair.kbs.co.kr/m/index.html?sname=onair&stype=live&ch_code=12&ch_type=globalList"),
        Pair("KBS24", "https://onair.kbs.co.kr/m/index.html?sname=onair&stype=live&ch_code=81&ch_type=globalList")
    )
    private var channels: List<Pair<String, String>> = defaultChannels
    private var currentChannelIndex = 0
    private var isStreamActive = false
    private var isCheckingNetwork = false
    private var lastVideoTime = -1.0
    private var freezeCount = 0
    private var lastBackPressTime = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemUI()

        // Nạp danh sách kênh đã lưu trong bộ nhớ máy (nếu có)
        loadCachedChannels()

        val prefs = getSharedPreferences("box_player_prefs", Context.MODE_PRIVATE)
        currentChannelIndex = prefs.getInt("channel_index", 0).coerceIn(0, channels.lastIndex)

        // Hỗ trợ gán kênh cố định qua ADB (ví dụ: --ei channel 2)
        val adbChannel = intent?.getIntExtra("channel", -1) ?: -1
        if (adbChannel in 1..channels.size) {
            saveChannelIndex(adbChannel - 1)
        }

        rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        statusTextView = TextView(this).apply {
            text = "Starting [${channels[currentChannelIndex].first}] checking Net..."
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

        startConnectionMonitor()
        startVideoFreezeWatchdog()
        schedulePeriodicUpdates()
    }

    private fun loadCachedChannels() {
        val prefs = getSharedPreferences("box_player_prefs", Context.MODE_PRIVATE)
        val cachedJson = prefs.getString("cached_channels_json", null)
        if (!cachedJson.isNullOrEmpty()) {
            val parsed = parseChannelsJson(cachedJson)
            if (parsed.isNotEmpty()) {
                channels = parsed
            }
        }
    }

    private fun parseChannelsJson(jsonStr: String): List<Pair<String, String>> {
        val list = mutableListOf<Pair<String, String>>()
        try {
            val jsonArray = JSONArray(jsonStr)
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val name = obj.optString("name", "").trim()
                val url = obj.optString("url", "").trim()
                if (name.isNotEmpty() && url.isNotEmpty()) {
                    list.add(Pair(name, url))
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    // Tải ngầm file JSON mới nhất từ GitHub và tự cập nhật nếu link kênh thay đổi
    private fun syncRemoteChannels() {
        thread {
            try {
                // Thêm tham số thời gian để tránh GitHub/CDN trả về bản cache cũ
                val noCacheUrl = if (remoteConfigUrl.contains("?")) {
                    "$remoteConfigUrl&t=${System.currentTimeMillis()}"
                } else {
                    "$remoteConfigUrl?t=${System.currentTimeMillis()}"
                }

                val conn = (URL(noCacheUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                    requestMethod = "GET"
                }

                if (conn.responseCode == 200) {
                    val rawJson = conn.inputStream.bufferedReader().use { it.readText() }
                    val newChannels = parseChannelsJson(rawJson)

                    if (newChannels.isNotEmpty()) {
                        val oldCurrentUrl = channels.getOrNull(currentChannelIndex)?.second

                        // Lưu bản mới vào bộ nhớ Box
                        getSharedPreferences("box_player_prefs", Context.MODE_PRIVATE)
                            .edit()
                            .putString("cached_channels_json", rawJson)
                            .apply()

                        runOnUiThread {
                            channels = newChannels
                            currentChannelIndex = currentChannelIndex.coerceIn(0, channels.lastIndex)
                            val newCurrentUrl = channels[currentChannelIndex].second

                            // Nếu link của kênh đang phát bị đổi trên GitHub -> Tự nạp link mới ngay
                            if (isStreamActive && oldCurrentUrl != null && oldCurrentUrl != newCurrentUrl) {
                                Toast.makeText(
                                    this,
                                    "New link detected ${channels[currentChannelIndex].first}. Updating...",
                                    Toast.LENGTH_LONG
                                ).show()
                                reloadStream("Updating new link ...")
                            }
                        }
                    }
                }
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun saveChannelIndex(index: Int) {
        currentChannelIndex = index.coerceIn(0, channels.lastIndex)
        getSharedPreferences("box_player_prefs", Context.MODE_PRIVATE)
            .edit()
            .putInt("channel_index", currentChannelIndex)
            .apply()
    }

    private fun switchChannel(newIndex: Int) {
        saveChannelIndex(newIndex)
        val channelName = channels[currentChannelIndex].first
        Toast.makeText(this, "Switching to a new channel $channelName", Toast.LENGTH_SHORT).show()
        if (isStreamActive) {
            reloadStream("Openning $channelName...")
        } else {
            statusTextView.text = "Channel selected $channelName. waiting Net ..."
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun initWebView() {
        webView = WebView(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.BLACK)
            isFocusable = false
            isFocusableInTouchMode = false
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
                    handleConnectionLost("Unable to load the video player page. Rechecking your network...")
                }
            }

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
                handleConnectionLost("Player refreshed. Reconnecting...")
                return true
            }
        }

        rootLayout.addView(webView, 0, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
    }

    private fun startConnectionMonitor() {
        if (isCheckingNetwork || isFinishing) return
        isCheckingNetwork = true

        thread {
            val country = fetchCurrentCountry()

            runOnUiThread {
                isCheckingNetwork = false
                val channelName = channels[currentChannelIndex].first

                if (country == "KR") {
                    if (!isStreamActive) {
                        reloadStream("Connected Net. Openning $channelName...")
                        // Ngay khi có mạng & VPN -> Kéo file JSON mới nhất từ GitHub
                        syncRemoteChannels()
                        checkAppUpdate()
                    }
                    handler.postDelayed({ startConnectionMonitor() }, 10000)
                } else {
                    val message = when (country) {
                        "ERROR", "" -> "[$channelName] No Internet connection! Waiting for network..."
                        else -> "[$channelName] OpenNet connection lost (IP: $country).\nWaiting for OpenNet to reconnect.."
                    }
                    handleConnectionLost(message)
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
            }
        }
        return "ERROR"
    }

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
                                if (freezeCount >= 3) {
                                    freezeCount = 0
                                    lastVideoTime = -1.0
                                    // Kiểm tra lại JSON trên GitHub phòng trường hợp link cũ vừa chết
                                    syncRemoteChannels()
                                    reloadStream("Video froze. Reloading ${channels[currentChannelIndex].first}...")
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

    private fun schedulePeriodicUpdates() {
        // Kiểm tra cập nhật file JSON trên GitHub mỗi 30 phút
        val thirtyMinutesMs = 30 * 60 * 1000L
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (isStreamActive) syncRemoteChannels()
                handler.postDelayed(this, thirtyMinutesMs)
            }
        }, thirtyMinutesMs)

        // Dọn cache WebView mỗi 6 tiếng để chống tràn RAM
        val sixHoursMs = 6 * 60 * 60 * 1000L
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (isStreamActive) {
                    webView.clearCache(true)
                    reloadStream("memory refresh...")
                    checkAppUpdate()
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
        webView.loadUrl(channels[currentChannelIndex].second)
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

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                // Phím Lên hoặc Tăng kênh (CH+ / PageUp) -> Kênh tiếp theo
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_CHANNEL_UP,
                KeyEvent.KEYCODE_PAGE_UP -> {
                    val next = (currentChannelIndex + 1) % channels.size
                    switchChannel(next)
                    return true
                }
// Phím Xuống hoặc Giảm kênh (CH- / PageDown) -> Kênh trước đó
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_CHANNEL_DOWN,
                KeyEvent.KEYCODE_PAGE_DOWN -> {
                    val prev = (currentChannelIndex - 1 + channels.size) % channels.size
                    switchChannel(prev)
                    return true
                }

                // Phím OK / Enter -> Đồng bộ link JSON & tải lại kênh hiện tại
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER -> {
                    val name = channels[currentChannelIndex].first
                    Toast.makeText(this, "Syncing config & reloading $name...", Toast.LENGTH_SHORT).show()
                    syncRemoteChannels()
                    checkAppUpdate()
                    if (isStreamActive) reloadStream("Loading $name stream...")
                    return true
                }

                // Phím Back -> Bấm 2 lần trong 2 giây để thoát
                KeyEvent.KEYCODE_BACK -> {
                    val now = System.currentTimeMillis()
                    if (now - lastBackPressTime < 2000) {
                        finish()
                    } else {
                        lastBackPressTime = now
                        Toast.makeText(this, "Press Back again to exit", Toast.LENGTH_SHORT).show()
                    }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun hideSystemUI() {
        @Suppress("DEPRECATION")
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

           
    private fun checkAppUpdate() {
        if (isUpdating) return
        thread {
            try {
                val noCacheUrl = "$versionCheckUrl?t=${System.currentTimeMillis()}"
                val conn = (URL(noCacheUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                    requestMethod = "GET"
                }

                if (conn.responseCode == 200) {
                    val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                    val latestCode = json.optInt("versionCode", 0)
                    val versionName = json.optString("versionName", "")
                    val apkUrl = json.optString("apkUrl", "")

                    // Lấy versionCode hiện tại của app đang cài trên Box
                    val pInfo = packageManager.getPackageInfo(packageName, 0)
                    @Suppress("DEPRECATION")
                    val currentCode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                        pInfo.longVersionCode.toInt()
                    } else {
                        pInfo.versionCode
                    }

                    if (latestCode > currentCode && apkUrl.isNotEmpty()) {
                        runOnUiThread {
                            Toast.makeText(
                                this,
                                "New version ($versionName) found. Downloading update...",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        downloadAndInstallApk(apkUrl)
                    }
                }
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun downloadAndInstallApk(apkUrl: String) {
        isUpdating = true
        thread {
            try {
                val apkFile = java.io.File(cacheDir, "update.apk")
                if (apkFile.exists()) apkFile.delete()

                val conn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10000
                    readTimeout = 15000
                    instanceFollowRedirects = true // Bắt buộc bật vì GitHub Releases dùng link chuyển hướng CDN
                }

                if (conn.responseCode == 200) {
                    conn.inputStream.use { input ->
                        apkFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }

                    val apkUri = androidx.core.content.FileProvider.getUriForFile(
                        this,
                        "$packageName.fileprovider",
                        apkFile
                    )

                    val installIntent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                        setDataAndType(apkUri, "application/vnd.android.package-archive")
                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }

                    runOnUiThread {
                        startActivity(installIntent)
                    }
                }
                conn.disconnect()
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Update download failed", Toast.LENGTH_SHORT).show()
                }
            } finally {
                isUpdating = false
            }
        }
    }
 override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        webView.destroy()
        super.onDestroy()
    }
}
