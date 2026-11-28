package com.yeltra.browser

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * YELTRA Shield. Layers:
 *  1. Network blocking by domain (built-in list + downloadable list + your own domains)
 *  2. URL pattern blocking for ad paths and tracker beacons
 *  3. Cosmetic filtering (hides ad containers, auto-skips YouTube ads)
 *  4. Pop-up and ad-redirect blocking (handled in MainActivity)
 */
object AdBlocker {
    private const val HOSTS_URL = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"

    private val builtin = HashSet<String>()
    @Volatile private var extra: Set<String> = emptySet()
    private val custom: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val strongKeywords = listOf(
        "doubleclick.net", "googlesyndication", "googleadservices", "/pagead/",
        "adservice.google.", "/adsbygoogle", "facebook.com/tr", "/ads/ga-audiences",
        "/adserver/", "/adframe.", "popunder", "pop-under", "/banners/ads/"
    )

    private val thirdPartyKeywords = listOf(
        "/ads/", "/adv/", "/advert", "/adserve", "ads.js", "/sponsored/",
        "/tracker.", "/tracking.js", "pixel.gif", "/beacon.", "/collect?v=", "/ad-frame"
    )

    fun init(ctx: Context) {
        if (builtin.isNotEmpty()) return
        try {
            ctx.assets.open("blocklist.txt").bufferedReader().useLines { lines ->
                lines.map { it.trim().lowercase() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
                    .forEach { builtin.add(it) }
            }
        } catch (e: Exception) {
        }
        custom.addAll(Store.customBlocked())
        Thread {
            try {
                val f = File(ctx.filesDir, "hosts_extra.txt")
                if (f.exists()) extra = f.useLines { parseHosts(it) }
            } catch (e: Exception) {
            }
        }.start()
    }

    fun totalRules(): Int = builtin.size + extra.size + custom.size

    fun addCustom(host: String) {
        custom.add(host)
        Store.addCustomBlocked(host)
    }

    private fun parseHosts(lines: Sequence<String>): HashSet<String> {
        val out = HashSet<String>(100_000)
        for (raw in lines) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val parts = line.split(Regex("\\s+"))
            val host = when {
                parts.size >= 2 && (parts[0] == "0.0.0.0" || parts[0] == "127.0.0.1") -> parts[1]
                parts.size == 1 && parts[0].contains('.') && !parts[0].contains('/') -> parts[0]
                else -> continue
            }.lowercase()
            if (host != "localhost" && host.contains('.')) out.add(host)
        }
        return out
    }

    /** Downloads a large community hosts list. Returns number of domains, or -1 on failure. */
    fun update(ctx: Context): Int {
        return try {
            val conn = URL(HOSTS_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            val tmp = File(ctx.filesDir, "hosts_extra.tmp")
            conn.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            val set = tmp.useLines { parseHosts(it) }
            if (set.size < 1000) {
                tmp.delete()
                -1
            } else {
                tmp.renameTo(File(ctx.filesDir, "hosts_extra.txt"))
                extra = set
                set.size
            }
        } catch (e: Exception) {
            -1
        }
    }

    fun hostBlocked(host: String): Boolean {
        var h = host.lowercase()
        while (true) {
            if (builtin.contains(h) || extra.contains(h) || custom.contains(h)) return true
            val i = h.indexOf('.')
            if (i < 0) return false
            h = h.substring(i + 1)
        }
    }

    fun sameSite(a: String, b: String): Boolean {
        if (a == b) return true
        return siteKey(a) == siteKey(b)
    }

    private fun siteKey(host: String): String {
        val p = host.lowercase().split('.')
        if (p.size <= 2) return host.lowercase()
        val takeThree = p[p.size - 1].length == 2 && p[p.size - 2].length <= 3
        val n = if (takeThree) 3 else 2
        return p.takeLast(n).joinToString(".")
    }

    fun shouldBlock(url: Uri, pageHost: String?): Boolean {
        val host = url.host ?: return false
        val third = pageHost == null || !sameSite(host, pageHost)
        if (third && hostBlocked(host)) return true
        val s = url.toString().lowercase()
        for (k in strongKeywords) if (s.contains(k)) return true
        if (third) for (k in thirdPartyKeywords) if (s.contains(k)) return true
        return false
    }

    fun emptyResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", 403, "Blocked", HashMap(), ByteArrayInputStream(ByteArray(0)))

    private const val CSS = "ins.adsbygoogle,.adsbygoogle,[id^=\"google_ads\"],[id^=\"div-gpt-ad\"]," +
        "iframe[src*=\"doubleclick.net\"],iframe[src*=\"googlesyndication\"],iframe[id^=\"google_ads\"]," +
        ".ad-banner,.ad_banner,.ad-slot,.adslot,.ad-container,.ad-wrapper,.ad-box,.ad-placeholder," +
        ".advertisement,#advertisement,.banner-ad,.banner_ad,.sticky-ad,.adsbox,.google-auto-placed," +
        "[data-ad-slot],[data-ad-client],[data-ad-unit],[aria-label=\"advertisement\" i]," +
        "[id*=\"taboola\"],[class*=\"taboola\"],[id*=\"outbrain\"],[class*=\"outbrain\"],.OUTBRAIN,[class*=\"mgid\"]," +
        ".popup-ad,.interstitial-ad,.ytd-ad-slot-renderer,ytd-ad-slot-renderer,ytd-banner-promo-renderer," +
        "#masthead-ad,.ytp-ad-overlay-container,.ytd-promoted-sparkles-web-renderer"

    val COSMETIC_JS: String = """
        (function(){
          if (window.__yeltra) return; window.__yeltra = 1;
          var s = document.createElement('style');
          s.textContent = '%CSS%{display:none!important;height:0!important;min-height:0!important;visibility:hidden!important}';
          (document.head || document.documentElement).appendChild(s);
          if (/(^|\.)youtube\.com${'$'}/.test(location.hostname)) {
            setInterval(function(){
              var v = document.querySelector('.ad-showing video');
              if (v) { v.muted = true; if (isFinite(v.duration) && v.duration > 0) v.currentTime = v.duration; }
              var b = document.querySelector('.ytp-ad-skip-button,.ytp-skip-ad-button,.ytp-ad-skip-button-modern');
              if (b) b.click();
              var o = document.querySelector('.ytp-ad-overlay-close-button');
              if (o) o.click();
            }, 400);
          }
        })();
    """.trimIndent().replace("%CSS%", CSS)
}
