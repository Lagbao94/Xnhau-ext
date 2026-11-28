package recloudstream

import android.content.SharedPreferences
import android.util.Log
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.nodes.Element

/**
 * xNhau provider.
 *
 * Link phát nằm sẵn trong `var xnConf = {...}` của trang video:
 *   video_url      -> 480p  https://<domain>/get_file/3/<hash>/<nhóm>/<id>/<id>.mp4/?v-acctoken=...
 *   video_alt_url  -> 720p  .../<id>_720p.mp4/?v-acctoken=...
 *   video_alt_url2 -> 1080p: khách chỉ thấy https://<domain>/?login (bị lọc);
 *                     tài khoản thường đăng nhập thì có link /get_file/ thật.
 * Token do server ký (md5 có khoá bí mật), không tự tạo được và cũng không cần:
 * mỗi lần phát tải lại trang để lấy link mới (hết hạn sau ~5,5 giờ).
 */
class XnhauProvider : MainAPI() {
    override var mainUrl = "https://xnhau.plus"
    override var name = "xNhau"
    override var lang = "vi"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.NSFW)

    // Thêm domain mới lên ĐẦU danh sách khi site đổi.
    private val candidateDomains = listOf(
        "https://xnhau.plus",
        "https://xnhau.moda",
        "https://xnhau.meme",
        "https://xnhau.cx",
        "https://xnhau.network",
        "https://xnhau.show",
        "https://xnhau.tech",
    )

    private val ua =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    companion object {
        private const val TAG = "Xnhau_debug"
        var prefs: SharedPreferences? = null

        @Volatile
        private var settingsVersion = 0
        fun settingsChanged() { settingsVersion++ }
    }

    @Volatile
    private var resolved = false

    // ---------- Tài khoản / cookie ----------
    private val jar = java.util.concurrent.ConcurrentHashMap<String, String>()
    private var jarVersion = -1
    private var lastLoginAttempt = 0L

    private fun parseCookies(raw: String?) {
        raw?.split(';')?.forEach { part ->
            val i = part.indexOf('=')
            if (i > 0) {
                val k = part.substring(0, i).trim()
                val v = part.substring(i + 1).trim()
                if (k.isNotEmpty() && k.lowercase() !in setOf("path", "domain", "expires", "max-age")) jar[k] = v
            }
        }
    }

    // Nạp lại cookie từ cài đặt khi người dùng vừa bấm Lưu/Đăng xuất.
    private fun syncJar() {
        if (jarVersion == settingsVersion) return
        jarVersion = settingsVersion
        jar.clear()
        lastLoginAttempt = 0L
        val p = prefs ?: return
        parseCookies(p.getString(XnhauSettings.KEY_COOKIE, ""))
        parseCookies(p.getString(XnhauSettings.KEY_SESSION, ""))
    }

    private fun cookieHeader(): String = jar.entries.joinToString("; ") { "${it.key}=${it.value}" }

    private fun headers(): Map<String, String> {
        syncJar()
        val c = cookieHeader()
        return if (c.isEmpty()) mapOf("User-Agent" to ua) else mapOf("User-Agent" to ua, "Cookie" to c)
    }

    private fun absorb(cookies: Map<String, String>) {
        if (cookies.isEmpty()) return
        jar.putAll(cookies)
        prefs?.edit()?.putString(XnhauSettings.KEY_SESSION, cookieHeader())?.apply()
    }

    private fun hasCredentials(): Boolean {
        val p = prefs ?: return false
        return !p.getString(XnhauSettings.KEY_USER, "").isNullOrBlank() &&
            !p.getString(XnhauSettings.KEY_PASS, "").isNullOrBlank()
    }

    // Trang của khách có data-member="0" và menu .xnhd-guest; đã đăng nhập thì data-member khác 0.
    private fun isGuest(html: String) =
        html.contains("data-member=\"0\"") || html.contains("class=\"xnhd-guest\"")

    /**
     * Đăng nhập bằng form chuẩn của KVS (nền tảng site đang dùng).
     * CHƯA KIỂM CHỨNG tên trường; nếu site đòi captcha thì sẽ thất bại -> dùng cách dán cookie.
     * Giới hạn 1 lần / 10 phút để không bị khoá vì thử sai nhiều lần.
     */
    private suspend fun login(b: String): Boolean {
        val p = prefs ?: return false
        val now = System.currentTimeMillis()
        if (now - lastLoginAttempt < 10 * 60 * 1000L) return false
        lastLoginAttempt = now
        val user = p.getString(XnhauSettings.KEY_USER, "").orEmpty().trim()
        val pass = p.getString(XnhauSettings.KEY_PASS, "").orEmpty()
        return runCatching {
            absorb(app.get("$b/login/", headers = headers(), referer = "$b/").cookies)
            val res = app.post(
                "$b/login/",
                headers = headers() + mapOf("X-Requested-With" to "XMLHttpRequest"),
                referer = "$b/",
                data = mapOf(
                    "username" to user,
                    "pass" to pass,
                    "remember_me" to "1",
                    "action" to "login",
                    "email_link" to "$b/email/",
                    "format" to "json",
                    "mode" to "async",
                )
            )
            absorb(res.cookies)
            val body = res.text
            Log.d(TAG, "login code=${res.code} cookies=${res.cookies.keys} body=${body.take(300)}")
            body.contains("success")
        }.getOrElse {
            Log.d(TAG, "login error: ${it.message}")
            false
        }
    }

    private suspend fun base(): String {
        if (resolved) return mainUrl
        for (d in candidateDomains) {
            val ok = runCatching {
                app.get(d, headers = mapOf("User-Agent" to ua), timeout = 8L).isSuccessful
            }.getOrDefault(false)
            if (ok) {
                mainUrl = d
                resolved = true
                return d
            }
        }
        return mainUrl
    }

    // Đổi host của URL đã lưu (domain cũ) sang domain đang sống.
    private suspend fun rebase(url: String): String =
        Regex("""^https?://[^/]+""").replace(url, base())

    override val mainPage = mainPageOf(
        "/clip-sex-moi/" to "Mới",
        "/clip-sex-hay/" to "Hay",
        "/clip-sex-hot/" to "Hot",
    )

    // KVS chuẩn: trang 2 là /<mục>/2/ (chưa kiểm chứng trên site này).
    private fun pageUrl(b: String, path: String, page: Int) =
        if (page <= 1) "$b$path" else "$b$path$page/"

    // Đã đối chiếu với HTML thật:
    // <div class="item"><a href=".../video/<id>/<slug>/" title="...">
    //   <img class="thumb lazy-load" data-original=".../320x180/4.jpg" alt="...">
    private fun Element.toSearch(b: String): SearchResponse? {
        val a: Element = selectFirst("a[href*=/video/]") ?: return null
        val href = a.attr("href").ifBlank { return null }
        // Ghi rõ kiểu Element? để kiểu suy luận không mang chú thích @Nullable của jspecify
        val img: Element? = selectFirst("img.thumb, img")
        val title: String = a.attr("title")
            .ifBlank { img?.attr("alt").orEmpty() }
            .ifBlank { selectFirst(".title")?.text().orEmpty() }
            .trim()
        var poster: String? = null
        if (img != null) {
            poster = img.attr("data-original").ifBlank { img.attr("data-webp") }
                .ifBlank { img.attr("data-src") }
                .ifBlank { img.attr("src").takeIf { s -> !s.startsWith("data:") }.orEmpty() }
        }
        return newMovieSearchResponse(title.ifBlank { "Video" }, fixUrl(href), TvType.NSFW) {
            this.posterUrl = poster?.takeIf { it.isNotBlank() }
                ?.let { p -> if (p.startsWith("http")) p else b + p }
        }
    }

    // Bỏ khối "Video đã xem" (history-videos) để không lẫn vào kết quả.
    private val itemSelector = ".list-videos:not(.history-videos) .item"

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val b = base()
        val doc = app.get(pageUrl(b, request.data, page), headers = headers()).document
        val items = doc.select(itemSelector).mapNotNull { it.toSearch(b) }.distinctBy { it.url }
        return newHomePageResponse(request, items, hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val b = base()
        // Form tìm kiếm của site: data-url="https://<domain>/search/%QUERY%/"
        val q = query.trim().replace(Regex("\\s+"), "-")
        val doc = app.get("$b/search/$q/", headers = headers()).document
        return doc.select(itemSelector).mapNotNull { it.toSearch(b) }.distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse {
        val b = base()
        val u = rebase(url)
        val doc = app.get(u, referer = "$b/", headers = headers()).document
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")
            ?: doc.selectFirst("h1")?.text() ?: "Video"
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val desc = doc.selectFirst("meta[property=og:description]")?.attr("content")
        val related = doc.select("#list_videos_related_videos_items .item").mapNotNull { it.toSearch(b) }
        return newMovieLoadResponse(title, u, TvType.NSFW, u) {
            this.posterUrl = poster
            this.plot = desc
            this.recommendations = related
        }
    }

    // Đọc  key: '...'  trong xnConf (cũng khớp flashvars kiểu cũ).
    private fun confValue(html: String, key: String): String? =
        Regex("""\b$key\s*[:=]\s*['"]([^'"]*)['"]""").find(html)?.groupValues?.get(1)

    // Trang tự thêm &alt=N vào link /get_file/ để chuyển sang máy chủ khác khi lỗi.
    private fun withAlt(u: String, n: Int) = u + (if ('?' in u) "&" else "?") + "alt=$n"

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val b = base()
        val pageUrl = rebase(data)
        // Luôn tải lại trang: token v-acctoken chỉ sống vài giờ.
        var res = app.get(pageUrl, referer = "$b/", headers = headers())
        absorb(res.cookies)
        var html = res.text

        // Có tài khoản nhưng trang vẫn ở chế độ khách -> đăng nhập rồi tải lại (để có 1080p).
        if (isGuest(html) && hasCredentials() && login(b)) {
            res = app.get(pageUrl, referer = "$b/", headers = headers())
            absorb(res.cookies)
            html = res.text
        }

        // Cookie phiên (gồm cookie đăng nhập) đi kèm trình phát: link 1080p có thể kiểm tra phiên.
        val playHeaders = headers()

        Log.d(TAG, "page=$pageUrl len=${html.length} xnConf=${"xnConf" in html} guest=${isGuest(html)} cookies=${jar.keys}")

        val keys = listOf(
            "video_alt_url2" to "video_alt_url2_text", // 1080p (khách: ?login -> bị lọc)
            "video_alt_url" to "video_alt_url_text",   // 720p
            "video_url" to "video_url_text",           // 480p
            "video_alt_url3" to "video_alt_url3_text",
        )
        val links = keys.mapNotNull { (uKey, tKey) ->
            val url = confValue(html, uKey) ?: return@mapNotNull null
            Log.d(TAG, "$uKey=${url.take(140)}")
            if (!url.contains("/get_file/")) return@mapNotNull null // bỏ ?login
            if (url.startsWith("function/")) return@mapNotNull null  // KVS mã hoá: chưa hỗ trợ
            url to (confValue(html, tKey) ?: "480p")
        }.distinctBy { it.first }

        for ((url, label) in links) {
            val q = label.filter { it.isDigit() }.toIntOrNull() ?: Qualities.Unknown.value
            callback(
                newExtractorLink(name, "$name $label", url, ExtractorLinkType.VIDEO) {
                    this.referer = "$b/"
                    this.quality = q
                    this.headers = playHeaders
                }
            )
            // Máy chủ dự phòng giống cách trang tự cứu khi phát lỗi.
            callback(
                newExtractorLink(name, "$name $label (server 2)", withAlt(url, 1), ExtractorLinkType.VIDEO) {
                    this.referer = "$b/"
                    this.quality = q
                    this.headers = playHeaders
                }
            )
        }
        if (links.isNotEmpty()) return true

        // Dự phòng: thẻ <video>/<source> hoặc og:video
        val doc = res.document
        val src = doc.selectFirst("video source[src], video[src]")?.attr("abs:src")
            ?: doc.selectFirst("meta[property=og:video]")?.attr("content")
        if (!src.isNullOrBlank() && src.startsWith("http")) {
            callback(
                newExtractorLink(name, name, src, ExtractorLinkType.VIDEO) {
                    this.referer = "$b/"
                    this.headers = playHeaders
                }
            )
            return true
        }
        Log.d(TAG, "NO LINK. head=" + html.take(300).replace("\n", " "))
        return false
    }
}
