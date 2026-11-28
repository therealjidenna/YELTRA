package com.yeltra.browser

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.DownloadManager
import android.app.Dialog
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.os.Environment
import android.os.Message
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.JsResult
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.util.concurrent.atomic.AtomicInteger

class Tab(val web: WebView, val isPrivate: Boolean, var popup: Boolean = false) {
    var title = "New Tab"
    @Volatile var url = ""
    var pending: String? = null
    var progress = 100
    val blocked = AtomicInteger(0)
    var desktop = false
    var thumb: Bitmap? = null
    var clearNext = false
    var error = false
    var opener: Tab? = null
    val isHome: Boolean get() = url.isEmpty()
}

class MainActivity : AppCompatActivity() {

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    // ---------- Apple-style palette ----------
    private val dark: Boolean
        get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    private val cBg: Int get() = if (dark) 0xFF000000.toInt() else 0xFFF2F2F7.toInt()
    private val cBar: Int get() = if (dark) 0xFF111113.toInt() else 0xFFF9F9FB.toInt()
    private val cCard: Int get() = if (dark) 0xFF1C1C1E.toInt() else Color.WHITE
    private val cField: Int get() = if (dark) 0xFF2C2C2E.toInt() else 0xFFE5E5EA.toInt()
    private val cText: Int get() = if (dark) Color.WHITE else Color.BLACK
    private val cSep: Int get() = if (dark) 0xFF38383A.toInt() else 0xFFE0E0E5.toInt()
    private val cSub = 0xFF8E8E93.toInt()
    private val cBlue = 0xFF0A84FF.toInt()
    private val cGreen = 0xFF30D158.toInt()
    private val cRed = 0xFFFF453A.toInt()

    // ---------- State ----------
    private val tabs = mutableListOf<Tab>()
    private var cur = -1
    private val current: Tab? get() = tabs.getOrNull(cur)

    private lateinit var rootLayout: LinearLayout
    private lateinit var content: FrameLayout
    private lateinit var home: ScrollView
    private lateinit var suggestBox: ScrollView
    private lateinit var suggestList: LinearLayout
    private lateinit var addr: EditText
    private lateinit var progressBar: ProgressBar
    private lateinit var shieldBtn: ImageView
    private lateinit var countTv: TextView
    private lateinit var reloadBtn: ImageView
    private lateinit var backBtn: ImageView
    private lateinit var fwdBtn: ImageView
    private lateinit var tabsBtn: TextView

    private var settingText = false
    private var customView: View? = null
    private var customCb: WebChromeClient.CustomViewCallback? = null
    private var fileCb: ValueCallback<Array<Uri>>? = null
    private lateinit var mobileUA: String
    private val desktopUA =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private val filePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        fileCb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
        fileCb = null
    }

    // ---------- Lifecycle ----------
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        AdBlocker.init(this)
        mobileUA = WebSettings.getDefaultUserAgent(this).replace("; wv", "").replace("Version/4.0 ", "")

        window.statusBarColor = cBg
        window.navigationBarColor = cBar
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }

        buildUi()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBack()
            }
        })

        val (urls, idx) = Store.loadSession()
        urls.forEach { openTab(it, lazy = true) }
        if (tabs.isNotEmpty()) selectTab(idx.coerceIn(0, tabs.size - 1))

        val link = if (savedInstanceState == null) intent?.data?.toString() else null
        if (link != null) openTab(link) else if (tabs.isEmpty()) openTab("")
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent?.data?.toString()?.let { openTab(it) }
    }

    override fun onPause() {
        super.onPause()
        saveSession()
        Store.saveBlocked()
    }

    override fun onDestroy() {
        tabs.forEach {
            content.removeView(it.web)
            it.web.destroy()
        }
        tabs.clear()
        super.onDestroy()
    }

    private fun saveSession() {
        val keep = tabs.filter { !it.isPrivate && it.url.startsWith("http") }
        val idx = keep.indexOf(current).let { if (it < 0) 0 else it }
        Store.saveSession(keep.map { it.url }, idx)
    }

    // ---------- Small UI helpers ----------
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, r: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(r).toFloat()
        }

    private fun tv(text: String, sp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun icon(data: String, stroke: Boolean, tint: Int, sizeDp: Int = 44, pad: Int = 11): ImageView =
        ImageView(this).apply {
            setImageDrawable(PathIcon(data, stroke, tint))
            setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(addr.windowToken, 0)
    }

    private fun focusAddress() {
        addr.requestFocus()
        addr.post {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(addr, 0)
        }
    }

    private fun clearAddrFocus() {
        addr.clearFocus()
        hideKeyboard()
    }

    // ---------- Main UI ----------
    @SuppressLint("SetTextI18n")
    private fun buildUi() {
        rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cBg)
            isFocusable = true
            isFocusableInTouchMode = true
        }

        content = FrameLayout(this)
        rootLayout.addView(content, LinearLayout.LayoutParams(MATCH, 0, 1f))

        home = ScrollView(this).apply {
            setBackgroundColor(cBg)
            isVerticalScrollBarEnabled = false
        }
        content.addView(home, FrameLayout.LayoutParams(MATCH, MATCH))

        suggestList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        suggestBox = ScrollView(this).apply {
            setBackgroundColor(cBg)
            visibility = View.GONE
            addView(suggestList)
        }
        content.addView(suggestBox, FrameLayout.LayoutParams(MATCH, MATCH))

        // Bottom area: progress, address pill, toolbar
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cBar)
        }

        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(cBlue)
            progressBackgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
            visibility = View.INVISIBLE
        }
        bottom.addView(progressBar, LinearLayout.LayoutParams(MATCH, dp(2)))

        val pillRow = LinearLayout(this).apply {
            setPadding(dp(12), dp(8), dp(12), dp(4))
        }
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(cField, 14)
        }

        shieldBtn = icon(Icons.SHIELD, false, cGreen, 40, 10).apply { setOnClickListener { showShield() } }
        pill.addView(shieldBtn)

        countTv = tv("0", 11f, cSub, true).apply { visibility = View.GONE }
        pill.addView(countTv, LinearLayout.LayoutParams(WRAP, WRAP))

        addr = EditText(this).apply {
            background = null
            setSingleLine()
            textSize = 16f
            setTextColor(cText)
            setHintTextColor(cSub)
            hint = "Search or enter website"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setSelectAllOnFocus(true)
            gravity = Gravity.CENTER
            setPadding(dp(6), 0, dp(6), 0)
            ellipsize = TextUtils.TruncateAt.END
        }
        pill.addView(addr, LinearLayout.LayoutParams(0, dp(44), 1f))

        reloadBtn = icon(Icons.RELOAD, true, cSub, 40, 10).apply {
            setOnClickListener {
                val t = current ?: return@setOnClickListener
                if (t.progress in 1..99) t.web.stopLoading() else if (!t.isHome) t.web.reload()
            }
        }
        pill.addView(reloadBtn)
        pillRow.addView(pill, LinearLayout.LayoutParams(MATCH, dp(44)))
        bottom.addView(pillRow)

        addr.setOnEditorActionListener { _, id, ev ->
            if (id == EditorInfo.IME_ACTION_GO || (ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER)) {
                val text = addr.text.toString()
                clearAddrFocus()
                go(text)
                true
            } else false
        }
        addr.setOnFocusChangeListener { _, focused ->
            if (focused) {
                addr.gravity = Gravity.CENTER_VERTICAL or Gravity.START
                settingText = true
                val t = current
                addr.setText(if (t == null || t.isHome) "" else t.url)
                settingText = false
                addr.post { addr.selectAll() }
                updateSuggestions(addr.text.toString())
                suggestBox.visibility = View.VISIBLE
            } else {
                addr.gravity = Gravity.CENTER
                suggestBox.visibility = View.GONE
                hideKeyboard()
                updateAddress()
            }
        }
        addr.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!settingText && addr.hasFocus()) updateSuggestions(s?.toString() ?: "")
            }
        })

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun slot(v: View) {
            val box = FrameLayout(this)
            box.addView(v, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER))
            bar.addView(box, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        backBtn = icon(Icons.BACK, true, cBlue).apply { setOnClickListener { navBack() } }
        fwdBtn = icon(Icons.FWD, true, cBlue).apply {
            setOnClickListener { current?.let { if (it.web.canGoForward()) it.web.goForward() } }
        }
        val shareBtn = icon(Icons.SHARE, true, cBlue).apply { setOnClickListener { sharePage() } }
        val moreBtn = icon(Icons.DOTS, false, cBlue).apply { setOnClickListener { showMenu() } }
        tabsBtn = tv("1", 13f, cBlue, true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                setStroke(dp(2), cBlue)
                cornerRadius = dp(6).toFloat()
            }
            setOnClickListener { showTabs() }
        }
        slot(backBtn)
        slot(fwdBtn)
        slot(shareBtn)
        slot(moreBtn)
        // tabs button is a smaller rounded square
        val tabsBox = FrameLayout(this)
        tabsBox.addView(tabsBtn, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
        bar.addView(tabsBox, LinearLayout.LayoutParams(0, dp(48), 1f))
        bottom.addView(bar)

        rootLayout.addView(bottom, LinearLayout.LayoutParams(MATCH, WRAP))
        setContentView(rootLayout)
    }

    // ---------- Tabs ----------
    private fun openTab(url: String, priv: Boolean = false, lazy: Boolean = false, popup: Boolean = false): Tab {
        val w = createWebView()
        val t = Tab(w, priv, popup)
        w.webViewClient = Client(t)
        w.webChromeClient = Chrome(t)
        if (priv) w.settings.cacheMode = WebSettings.LOAD_NO_CACHE
        w.visibility = View.GONE
        content.addView(w, 0, FrameLayout.LayoutParams(MATCH, MATCH))
        tabs.add(t)
        if (popup) t.url = "about:blank"
        if (lazy) {
            t.url = url
            t.title = url
            t.pending = url
        } else if (url.isNotEmpty()) {
            t.url = url
            t.title = url
            w.loadUrl(url)
        }
        if (!lazy) selectTab(tabs.lastIndex)
        return t
    }

    private fun selectTab(i: Int) {
        if (i !in tabs.indices) return
        snapshot(current)
        cur = i
        val t = tabs[i]
        t.pending?.let { p ->
            t.pending = null
            t.web.loadUrl(p)
        }
        refreshUi()
    }

    private fun closeTab(i: Int) {
        if (i !in tabs.indices) return
        val t = tabs[i]
        content.removeView(t.web)
        t.web.stopLoading()
        t.web.destroy()
        val wasCurrent = i == cur
        val op = t.opener
        tabs.removeAt(i)
        if (tabs.isEmpty()) {
            cur = -1
            openTab("")
            return
        }
        cur = when {
            i < cur -> cur - 1
            i == cur -> minOf(i, tabs.size - 1)
            else -> cur
        }
        if (wasCurrent && op != null && tabs.contains(op)) cur = tabs.indexOf(op)
        selectTab(cur)
    }

    private fun closeTab(t: Tab) {
        val i = tabs.indexOf(t)
        if (i >= 0) closeTab(i)
    }

    private fun goHome(t: Tab) {
        t.url = ""
        t.title = "New Tab"
        t.popup = false
        t.clearNext = true
        t.progress = 100
        t.web.loadUrl("about:blank")
        refreshUi()
    }

    private fun snapshot(t: Tab?) {
        if (t == null) return
        try {
            if (t.isHome) {
                t.thumb = null
                return
            }
            val w = t.web.width
            val h = t.web.height
            if (w <= 0 || h <= 0) return
            val sc = 0.4f
            val b = Bitmap.createBitmap((w * sc).toInt(), (h * sc).toInt(), Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            c.scale(sc, sc)
            t.web.draw(c)
            t.thumb = b
        } catch (e: Throwable) {
        }
    }

    private fun refreshUi() {
        val t = current ?: return
        tabs.forEachIndexed { i, x ->
            x.web.visibility = if (i == cur && !x.isHome) View.VISIBLE else View.GONE
        }
        if (t.isHome) {
            buildHome()
            home.visibility = View.VISIBLE
        } else {
            home.visibility = View.GONE
        }
        tabsBtn.text = tabs.size.toString()
        updateAddress()
        updateNav()
        updateShield()
        progressBar.progress = t.progress
        progressBar.visibility = if (t.progress in 1..99) View.VISIBLE else View.INVISIBLE
        reloadBtn.setImageDrawable(
            if (t.progress in 1..99) PathIcon(Icons.CLOSE, true, cSub) else PathIcon(Icons.RELOAD, true, cSub)
        )
        reloadBtn.visibility = if (t.isHome) View.INVISIBLE else View.VISIBLE
    }

    private fun updateAddress() {
        if (addr.hasFocus()) return
        val t = current ?: return
        settingText = true
        addr.hint = if (t.isPrivate) "Private Browsing" else "Search or enter website"
        addr.setText(if (t.isHome) "" else displayOf(t))
        settingText = false
    }

    private fun displayOf(t: Tab): String {
        val h = Uri.parse(t.url).host?.removePrefix("www.") ?: t.url
        return if (t.isPrivate) "Private · $h" else h
    }

    private fun updateNav() {
        val t = current ?: return
        backBtn.alpha = if (t.web.canGoBack() || !t.isHome) 1f else 0.3f
        fwdBtn.alpha = if (t.web.canGoForward() && !t.isHome) 1f else 0.3f
    }

    private fun updateShield() {
        val t = current ?: return
        val host = Uri.parse(t.url).host
        val on = Store.adblock && (host == null || !Store.isAllowed(host))
        (shieldBtn.drawable as PathIcon).iconColor = if (on) cGreen else cSub
        shieldBtn.invalidate()
        val n = t.blocked.get()
        countTv.visibility = if (n > 0 && !t.isHome) View.VISIBLE else View.GONE
        countTv.text = n.toString()
    }

    /** Goes back one real page, skipping any blocked/error page so Back never loops. */
    private fun stepBack(t: Tab): Boolean {
        val list = t.web.copyBackForwardList()
        var i = list.currentIndex - 1
        if (t.error) {
            val bad = t.url
            while (i >= 0 && list.getItemAtIndex(i).url == bad) i--
        }
        if (i < 0) return false
        t.web.goBackOrForward(i - list.currentIndex)
        return true
    }

    private fun navBack() {
        val t = current ?: return
        if (t.isHome) return
        if (!stepBack(t)) goHome(t)
    }

    private fun handleBack() {
        if (customView != null) {
            hideCustom()
            return
        }
        if (addr.hasFocus()) {
            clearAddrFocus()
            return
        }
        val t = current
        if (t == null) {
            finish()
            return
        }
        when {
            !t.isHome && stepBack(t) -> {}
            tabs.size > 1 -> closeTab(cur)
            !t.isHome -> goHome(t)
            else -> moveTaskToBack(true)
        }
    }

    // ---------- Navigation ----------
    private fun resolve(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        val lower = s.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("about:")) return s
        val looksUrl = !s.contains(' ') && (s.contains('.') || lower.startsWith("localhost"))
        if (looksUrl) {
            val ip = Regex("^\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?(/.*)?$").matches(s)
            return (if (lower.startsWith("localhost") || ip) "http://" else "https://") + s
        }
        return Store.engines[Store.engine].second + Uri.encode(s)
    }

    private fun go(input: String) {
        val t = current ?: return
        val u = resolve(input)
        if (u.isEmpty()) return
        t.pending = null
        t.url = u
        t.title = u
        t.error = false
        t.web.settings.userAgentString = if (t.desktop) desktopUA else mobileUA
        t.web.loadUrl(u)
        refreshUi()
    }

    private fun sharePage() {
        val t = current ?: return
        if (t.isHome) return
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, t.url)
        }
        startActivity(Intent.createChooser(i, "Share"))
    }

    // ---------- WebView ----------
    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView {
        val w = WebView(this)
        w.setBackgroundColor(cBg)
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            loadWithOverviewMode = true
            useWideViewPort = true
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = mobileUA
            safeBrowsingEnabled = true
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, !Store.blockThirdPartyCookies)
        w.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            if (!url.startsWith("http")) {
                toast("This download type isn't supported yet")
            } else {
                try {
                    val name = URLUtil.guessFileName(url, contentDisposition, mimetype)
                    val req = DownloadManager.Request(Uri.parse(url))
                    req.setMimeType(mimetype)
                    req.addRequestHeader("User-Agent", userAgent)
                    CookieManager.getInstance().getCookie(url)?.let { req.addRequestHeader("Cookie", it) }
                    req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
                    (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
                    toast("Downloading $name")
                } catch (e: Exception) {
                    toast("Download failed")
                }
            }
        }
        return w
    }

    private fun applyCookiePolicy() {
        tabs.forEach { CookieManager.getInstance().setAcceptThirdPartyCookies(it.web, !Store.blockThirdPartyCookies) }
    }

    private fun injectShield(view: WebView, url: String) {
        if (!Store.adblock) return
        val host = Uri.parse(url).host ?: return
        if (Store.isAllowed(host)) return
        view.evaluateJavascript(AdBlocker.COSMETIC_JS, null)
    }

    private fun errorHtml(title: String, msg: String, url: String): String {
        val bg = if (dark) "#000000" else "#F2F2F7"
        val fg = if (dark) "#FFFFFF" else "#000000"
        val sub = "#8E8E93"
        val safeUrl = TextUtils.htmlEncode(url)
        val safeMsg = TextUtils.htmlEncode(msg)
        return """
            <html><head><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>
            body{margin:0;background:$bg;color:$fg;font-family:-apple-system,Roboto,sans-serif;
            display:flex;flex-direction:column;align-items:center;justify-content:center;height:100vh;text-align:center;padding:24px;box-sizing:border-box}
            h1{font-size:22px;margin:0 0 8px}
            p{color:$sub;font-size:15px;margin:0 0 24px;word-break:break-word}
            a{background:#0A84FF;color:#fff;text-decoration:none;padding:12px 28px;border-radius:14px;font-size:16px;font-weight:600}
            a.b{background:transparent;color:#0A84FF;display:block;margin-top:16px}
            </style></head><body>
            <h1>$title</h1><p>$safeMsg</p><a href="$safeUrl">Try Again</a><a class="b" href="yeltra://back">Go Back</a>
            </body></html>
        """.trimIndent()
    }

    private inner class Client(val tab: Tab) : WebViewClient() {

        override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
            if (!Store.adblock || req.isForMainFrame) return null
            val pageHost = Uri.parse(tab.url).host
            if (pageHost != null && Store.isAllowed(pageHost)) return null
            if (AdBlocker.shouldBlock(req.url, pageHost)) {
                tab.blocked.incrementAndGet()
                Store.blocked.incrementAndGet()
                runOnUiThread { if (tab === current) updateShield() }
                return AdBlocker.emptyResponse()
            }
            return null
        }

        override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
            val u = req.url
            val s = u.scheme ?: return false
            if (s == "http" || s == "https") {
                val host = u.host
                if (Store.adblock && host != null && AdBlocker.hostBlocked(host) && (tab.popup || !req.hasGesture())) {
                    Store.blocked.incrementAndGet()
                    tab.blocked.incrementAndGet()
                    if (tab.popup) content.post { closeTab(tab) }
                    return true
                }
                return false
            }
            if (s == "yeltra") {
                content.post {
                    if (!stepBack(tab)) {
                        if (tabs.size > 1) closeTab(tab) else goHome(tab)
                    }
                }
                return true
            }
            if (s == "about" || s == "data" || s == "blob" || s == "javascript") return false
            if (s == "file" || s == "content") return true
            if (!req.hasGesture()) return true
            try {
                if (s == "intent") {
                    val i = Intent.parseUri(u.toString(), Intent.URI_INTENT_SCHEME)
                    i.addCategory(Intent.CATEGORY_BROWSABLE)
                    i.component = null
                    i.selector = null
                    startActivity(i)
                } else {
                    startActivity(Intent(Intent.ACTION_VIEW, u))
                }
            } catch (e: Exception) {
                toast("No app can open this link")
            }
            return true
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            tab.url = if (url == "about:blank" && !tab.popup) "" else url
            tab.progress = 5
            tab.error = false
            tab.blocked.set(0)
            if (tab === current) refreshUi()
            injectShield(view, url)
        }

        override fun onPageFinished(view: WebView, url: String) {
            tab.progress = 100
            if (tab.clearNext) {
                view.clearHistory()
                tab.clearNext = false
            }
            tab.title = view.title?.takeIf { it.isNotBlank() } ?: tab.url
            if (!tab.isPrivate && !tab.error && tab.url.startsWith("http")) Store.addHistory(tab.title, tab.url)
            injectShield(view, url)
            if (tab === current) refreshUi()
        }

        override fun onReceivedError(view: WebView, req: WebResourceRequest, err: WebResourceError) {
            if (!req.isForMainFrame) return
            tab.error = true
            val u = req.url.toString()
            view.loadDataWithBaseURL(u, errorHtml("Can’t Open Page", err.description.toString(), u), "text/html", "utf-8", u)
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            val u = error.url ?: return
            tab.error = true
            view.loadDataWithBaseURL(
                u,
                errorHtml("Connection Not Secure", "YELTRA blocked this page because its security certificate can’t be trusted.", u),
                "text/html", "utf-8", u
            )
        }
    }

    private inner class Chrome(val tab: Tab) : WebChromeClient() {

        override fun onProgressChanged(view: WebView, newProgress: Int) {
            tab.progress = newProgress
            if (tab === current) {
                progressBar.progress = newProgress
                progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.INVISIBLE
                if (newProgress >= 100) refreshUi()
            }
        }

        override fun onReceivedTitle(view: WebView, title: String) {
            if (title.isNotBlank()) tab.title = title
        }

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            if (Store.blockPopups && !isUserGesture) {
                Store.blocked.incrementAndGet()
                toast("Pop-up blocked")
                return false
            }
            val nt = openTab("", tab.isPrivate, popup = true)
            nt.opener = tab
            val transport = resultMsg.obj as WebView.WebViewTransport
            transport.webView = nt.web
            resultMsg.sendToTarget()
            return true
        }

        override fun onCloseWindow(window: WebView) {
            content.post { closeTab(tab) }
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (customView != null) {
                callback.onCustomViewHidden()
                return
            }
            customView = view
            customCb = callback
            (window.decorView as FrameLayout).addView(view, FrameLayout.LayoutParams(MATCH, MATCH))
            WindowCompat.getInsetsController(window, window.decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR
        }

        override fun onHideCustomView() {
            hideCustom()
        }

        override fun onShowFileChooser(
            webView: WebView, filePathCallback: ValueCallback<Array<Uri>>, params: FileChooserParams
        ): Boolean {
            fileCb?.onReceiveValue(null)
            fileCb = filePathCallback
            return try {
                filePicker.launch(params.createIntent())
                true
            } catch (e: Exception) {
                fileCb = null
                false
            }
        }

        override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
            AlertDialog.Builder(this@MainActivity)
                .setMessage(message)
                .setPositiveButton("OK") { _, _ -> result.confirm() }
                .setOnCancelListener { result.cancel() }
                .show()
            return true
        }

        override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
            AlertDialog.Builder(this@MainActivity)
                .setMessage(message)
                .setPositiveButton("OK") { _, _ -> result.confirm() }
                .setNegativeButton("Cancel") { _, _ -> result.cancel() }
                .setOnCancelListener { result.cancel() }
                .show()
            return true
        }
    }

    private fun hideCustom() {
        val v = customView ?: return
        (window.decorView as FrameLayout).removeView(v)
        customView = null
        customCb?.onCustomViewHidden()
        customCb = null
        WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    // ---------- Start page ----------
    private fun buildHome() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(72), dp(24), dp(24))
        }
        col.addView(ImageView(this).apply {
            setImageResource(R.drawable.yeltra_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = rounded(Color.BLACK, 28)
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
        }, LinearLayout.LayoutParams(dp(132), dp(132)).apply { bottomMargin = dp(24) })

        val search = tv("Search or enter website", 16f, cSub).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            background = rounded(cCard, 14)
            setOnClickListener { focusAddress() }
        }
        col.addView(search, LinearLayout.LayoutParams(MATCH, dp(48)))

        col.addView(tv("Favorites", 13f, cSub, true).apply { setPadding(dp(4), dp(28), 0, dp(8)) },
            LinearLayout.LayoutParams(MATCH, WRAP))

        val favs: List<Entry> = Store.bookmarks().take(8).ifEmpty {
            listOf(
                Entry("Google", "https://www.google.com"),
                Entry("YouTube", "https://m.youtube.com"),
                Entry("Wikipedia", "https://www.wikipedia.org"),
                Entry("GitHub", "https://github.com"),
                Entry("Reddit", "https://www.reddit.com"),
                Entry("BBC", "https://www.bbc.com")
            )
        }
        val palette = intArrayOf(0xFF0A84FF.toInt(), 0xFFFF9F0A.toInt(), 0xFF30D158.toInt(), 0xFFBF5AF2.toInt(), 0xFFFF453A.toInt(), 0xFF64D2FF.toInt())
        val grid = GridLayout(this).apply { columnCount = 4 }
        favs.forEach { e ->
            val label = Uri.parse(e.url).host?.removePrefix("www.")?.substringBefore('.') ?: e.title
            val name = if (e.title.length in 1..12) e.title else label
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setOnClickListener { go(e.url) }
            }
            val tile = tv(name.take(1).uppercase(), 22f, Color.WHITE, true).apply {
                gravity = Gravity.CENTER
                background = rounded(palette[Math.abs(e.url.hashCode()) % palette.size], 16)
            }
            cell.addView(tile, LinearLayout.LayoutParams(dp(56), dp(56)))
            cell.addView(tv(name, 12f, cText).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, 0)
            }, LinearLayout.LayoutParams(dp(68), WRAP))
            val lp = GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply {
                width = 0
                height = WRAP
                setMargins(dp(2), dp(8), dp(2), dp(8))
            }
            grid.addView(cell, lp)
        }
        col.addView(grid, LinearLayout.LayoutParams(MATCH, WRAP))

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = rounded(cCard, 14)
            setOnClickListener { showShield() }
        }
        card.addView(tv("${Store.blocked.get()} ads and trackers blocked", 16f, cText, true))
        card.addView(tv(if (Store.adblock) "YELTRA Shield is on" else "YELTRA Shield is off", 13f, if (Store.adblock) cGreen else cSub))
        col.addView(card, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(28) })

        home.removeAllViews()
        home.addView(col)
    }

    // ---------- Suggestions ----------
    private fun updateSuggestions(q: String) {
        suggestList.removeAllViews()
        val ql = q.trim().lowercase()
        val rows = mutableListOf<View>()
        if (ql.isNotEmpty()) {
            rows.add(row("Search “${q.trim()}”", Store.engines[Store.engine].first) {
                clearAddrFocus()
                go(q)
            })
        }
        val matches = (Store.bookmarks() + Store.history())
            .distinctBy { it.url }
            .filter { ql.isEmpty() || it.title.lowercase().contains(ql) || it.url.lowercase().contains(ql) }
            .take(6)
        matches.forEach { e ->
            rows.add(row(e.title.ifBlank { e.url }, e.url) {
                clearAddrFocus()
                go(e.url)
            })
        }
        if (rows.isNotEmpty()) suggestList.addView(card(rows), LinearLayout.LayoutParams(MATCH, WRAP))
    }

    // ---------- Reusable list-style building blocks ----------
    private fun card(rows: List<View>): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(cCard, 14)
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
        }
        rows.forEachIndexed { i, r ->
            if (i > 0) {
                c.addView(View(this).apply { setBackgroundColor(cSep) },
                    LinearLayout.LayoutParams(MATCH, 1).apply { marginStart = dp(16) })
            }
            c.addView(r, LinearLayout.LayoutParams(MATCH, WRAP))
        }
        return c
    }

    private fun row(label: String, sub: String? = null, color: Int = cText, onClick: (() -> Unit)? = null): View {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(13), dp(16), dp(13))
        }
        r.addView(tv(label, 16f, color).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        if (sub != null) {
            r.addView(tv(sub, 13f, cSub).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        if (onClick != null) {
            val out = TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
            r.setBackgroundResource(out.resourceId)
            r.isClickable = true
            r.setOnClickListener { onClick() }
        }
        return r
    }

    private fun switchRow(label: String, sub: String?, on: Boolean, change: (Boolean) -> Unit): View {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        left.addView(tv(label, 16f, cText))
        if (sub != null) left.addView(tv(sub, 13f, cSub))
        r.addView(left, LinearLayout.LayoutParams(0, WRAP, 1f))
        val sw = SwitchCompat(this).apply {
            isChecked = on
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            trackTintList = ColorStateList(states, intArrayOf(cGreen, cSub))
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
            setOnCheckedChangeListener { _, c -> change(c) }
        }
        r.addView(sw)
        return r
    }

    private fun addCard(col: LinearLayout, rows: List<View>) {
        col.addView(card(rows), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })
    }

    private fun showSheet(title: String?, build: (LinearLayout, BottomSheetDialog) -> Unit) {
        val d = BottomSheetDialog(this)
        val r = dp(20).toFloat()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
            background = GradientDrawable().apply {
                setColor(cBg)
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
        }
        if (title != null) {
            col.addView(tv(title, 13f, cSub, true).apply { setPadding(dp(4), 0, 0, 0) })
        }
        build(col, d)
        val sv = ScrollView(this).apply { addView(col) }
        d.setContentView(sv)
        d.show()
        d.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.setBackgroundColor(Color.TRANSPARENT)
        d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    }

    private fun fullDialog(): Dialog {
        val d = Dialog(this, androidx.appcompat.R.style.Theme_AppCompat_DayNight_NoActionBar)
        d.window?.let { w ->
            w.setLayout(MATCH, MATCH)
            w.statusBarColor = cBg
            w.navigationBarColor = cBg
            WindowCompat.getInsetsController(w, w.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
        return d
    }

    // ---------- Menu ----------
    private fun showMenu() {
        val t = current ?: return
        showSheet(null) { col, d ->
            fun item(label: String, sub: String? = null, a: () -> Unit): View = row(label, sub) {
                d.dismiss()
                a()
            }
            addCard(col, listOf(
                item("New Tab") { openTab("") },
                item("New Private Tab") { openTab("", true) }
            ))
            val rows = mutableListOf<View>()
            rows.add(item("Bookmarks") { showBookmarks() })
            rows.add(item("History") { showHistory() })
            rows.add(item("Downloads") {
                try {
                    startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
                } catch (e: Exception) {
                    toast("Can't open downloads")
                }
            })
            addCard(col, rows)
            if (!t.isHome) {
                val page = mutableListOf<View>()
                if (Store.isBookmarked(t.url)) {
                    page.add(item("Remove Bookmark") { Store.removeBookmark(t.url) })
                } else {
                    page.add(item("Add Bookmark") { Store.addBookmark(t.title, t.url) })
                }
                page.add(item("Desktop Site", if (t.desktop) "On" else "Off") {
                    t.desktop = !t.desktop
                    t.web.settings.userAgentString = if (t.desktop) desktopUA else mobileUA
                    t.web.reload()
                })
                addCard(col, page)
            }
            addCard(col, listOf(
                item("Settings") { showSettings() },
                row("Close All Tabs", null, cRed) {
                    d.dismiss()
                    while (tabs.isNotEmpty()) closeTab(0)
                }
            ))
        }
    }

    private fun showShield() {
        val t = current ?: return
        val host = Uri.parse(t.url).host
        showSheet("YELTRA SHIELD") { col, d ->
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(16), dp(20), dp(16), dp(20))
            }
            top.addView(tv(t.blocked.get().toString(), 44f, cBlue, true))
            top.addView(tv("blocked on this page", 14f, cSub))
            top.addView(tv("${Store.blocked.get()} blocked in total", 13f, cSub).apply { setPadding(0, dp(6), 0, 0) })
            addCard(col, listOf(top))
            addCard(col, listOf(switchRow("Block ads & trackers", null, Store.adblock) {
                Store.adblock = it
                updateShield()
            }))
            if (host != null) {
                addCard(col, listOf(
                    switchRow("Shield on ${host.removePrefix("www.")}", "Turn off if this site misbehaves", !Store.isAllowed(host)) {
                        Store.setAllowed(host, !it)
                        updateShield()
                    }
                ))
            }
            if (!t.isHome) {
                addCard(col, listOf(row("Reload Page") {
                    d.dismiss()
                    t.web.reload()
                }))
            }
        }
    }

    private fun showSettings() {
        showSheet("SETTINGS") { col, d ->
            addCard(col, listOf(
                switchRow("Block ads & trackers", "Network, page cleanup and redirect blocking", Store.adblock) {
                    Store.adblock = it
                    updateShield()
                },
                switchRow("Block pop-ups", null, Store.blockPopups) { Store.blockPopups = it },
                switchRow("Block third-party cookies", "Stops cross-site tracking", Store.blockThirdPartyCookies) {
                    Store.blockThirdPartyCookies = it
                    applyCookiePolicy()
                }
            ))
            addCard(col, listOf(
                row("Search engine", Store.engines[Store.engine].first) {
                    Store.engine = (Store.engine + 1) % Store.engines.size
                    d.dismiss()
                    showSettings()
                },
                row("Update block lists", "${AdBlocker.totalRules()} rules loaded · tap to download the latest") {
                    d.dismiss()
                    updateLists()
                },
                row("Block a domain…") {
                    d.dismiss()
                    askBlockDomain()
                }
            ))
            addCard(col, listOf(row("Clear browsing data", "History, cookies and cache", cRed) {
                d.dismiss()
                clearData()
            }))
            addCard(col, listOf(row("YELTRA 1.0", "${Store.blocked.get()} ads and trackers blocked so far")))
        }
    }

    private fun updateLists() {
        toast("Updating block lists…")
        val app = applicationContext
        Thread {
            val n = AdBlocker.update(app)
            runOnUiThread {
                toast(if (n > 0) "Block lists updated: $n domains" else "Update failed. Check your connection.")
            }
        }.start()
    }

    private fun askBlockDomain() {
        val input = EditText(this).apply {
            hint = "example.com"
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        AlertDialog.Builder(this)
            .setTitle("Block a domain")
            .setView(input)
            .setPositiveButton("Block") { _, _ ->
                val h = input.text.toString().trim().lowercase()
                    .removePrefix("http://").removePrefix("https://").removePrefix("www.")
                    .substringBefore('/')
                if (h.contains('.')) {
                    AdBlocker.addCustom(h)
                    toast("Blocked $h")
                } else toast("Enter a valid domain")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun clearData() {
        Store.clearHistory()
        CookieManager.getInstance().removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
        tabs.forEach {
            it.web.clearCache(true)
            it.web.clearFormData()
        }
        toast("Browsing data cleared")
    }

    // ---------- Bookmarks / History ----------
    private fun showBookmarks() {
        showList("Bookmarks", { Store.bookmarks() }, null, null) { Store.removeBookmark(it.url) }
    }

    private fun showHistory() {
        showList("History", { Store.history() }, "Clear", { Store.clearHistory() }) { Store.removeHistory(it.url) }
    }

    private fun showList(
        title: String,
        items: () -> List<Entry>,
        clearLabel: String?,
        onClear: (() -> Unit)?,
        onDelete: (Entry) -> Unit
    ) {
        val d = fullDialog()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cBg)
        }
        val head = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val left = tv(clearLabel ?: "", 16f, cRed).apply { minWidth = dp(60) }
        head.addView(left)
        head.addView(tv(title, 17f, cText, true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(tv("Done", 16f, cBlue, true).apply {
            gravity = Gravity.END
            minWidth = dp(60)
            setOnClickListener { d.dismiss() }
        })
        root.addView(head)

        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), dp(16))
        }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(MATCH, 0, 1f))

        fun fill() {
            list.removeAllViews()
            val l = items()
            if (l.isEmpty()) {
                list.addView(tv("Nothing here yet", 15f, cSub).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(48), 0, 0)
                }, LinearLayout.LayoutParams(MATCH, WRAP))
                return
            }
            val rows = l.map { e ->
                val r = LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(8), dp(4), dp(8))
                    setOnClickListener {
                        d.dismiss()
                        go(e.url)
                    }
                }
                val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                texts.addView(tv(e.title.ifBlank { e.url }, 16f, cText).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                texts.addView(tv(e.url, 13f, cSub).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                r.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
                r.addView(icon(Icons.CLOSE, true, cSub, 40, 12).apply {
                    setOnClickListener {
                        onDelete(e)
                        fill()
                    }
                })
                r as View
            }
            list.addView(card(rows), LinearLayout.LayoutParams(MATCH, WRAP))
        }
        if (onClear != null) {
            left.setOnClickListener {
                onClear()
                fill()
            }
        }
        fill()
        d.setContentView(root)
        d.show()
    }

    // ---------- Tab switcher ----------
    private fun showTabs() {
        snapshot(current)
        val d = fullDialog()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cBg)
        }
        val head = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(8), dp(16), dp(8))
        }
        head.addView(icon(Icons.PLUS, true, cBlue, 44, 11).apply {
            setOnClickListener {
                d.dismiss()
                openTab("")
            }
        })
        head.addView(tv("Tabs", 17f, cText, true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(tv("Done", 16f, cBlue, true).apply { setOnClickListener { d.dismiss() } })
        root.addView(head)

        val grid = GridLayout(this).apply {
            columnCount = 2
            setPadding(dp(10), dp(4), dp(10), dp(16))
        }
        root.addView(ScrollView(this).apply { addView(grid) }, LinearLayout.LayoutParams(MATCH, 0, 1f))

        fun fill() {
            grid.removeAllViews()
            tabs.forEachIndexed { i, t ->
                val lp = GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply {
                    width = 0
                    height = WRAP
                    setMargins(dp(6), dp(6), dp(6), dp(6))
                }
                grid.addView(tabCard(t, i, d) { fill() }, lp)
            }
        }
        fill()
        d.setContentView(root)
        d.show()
    }

    private fun tabCard(t: Tab, i: Int, d: Dialog, refill: () -> Unit): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(cCard, 16).also { if (i == cur) it.setStroke(dp(2), cBlue) }
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
            setOnClickListener {
                d.dismiss()
                selectTab(i)
            }
        }
        val head = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(2), 0, dp(2))
        }
        val name = if (t.isHome) "Start Page" else t.title.ifBlank { t.url }
        head.addView(tv(if (t.isPrivate) "Private · $name" else name, 13f, cText, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(icon(Icons.CLOSE, true, cSub, 36, 10).apply {
            setOnClickListener {
                closeTab(i)
                if (tabs.isEmpty()) d.dismiss() else refill()
            }
        })
        card.addView(head)

        val thumbBox = FrameLayout(this).apply { setBackgroundColor(cField) }
        val th = t.thumb
        if (th != null) {
            thumbBox.addView(ImageView(this).apply {
                setImageBitmap(th)
                scaleType = ImageView.ScaleType.CENTER_CROP
            }, FrameLayout.LayoutParams(MATCH, MATCH))
        } else {
            thumbBox.addView(tv(if (t.isHome) "YELTRA" else "", 16f, cSub, true).apply {
                gravity = Gravity.CENTER
                letterSpacing = 0.15f
            }, FrameLayout.LayoutParams(MATCH, MATCH))
        }
        card.addView(thumbBox, LinearLayout.LayoutParams(MATCH, dp(170)))
        return card
    }
}
