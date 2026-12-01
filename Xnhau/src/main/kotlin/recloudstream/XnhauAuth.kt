package recloudstream

import android.content.SharedPreferences
import android.util.Log
import com.lagradost.cloudstream3.app
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.util.concurrent.ConcurrentHashMap

/**
 * Quản lý đăng nhập xNhau: giữ cookie, đăng nhập, kiểm tra trạng thái.
 * Dùng chung cho XnhauProvider (khi phát) và XnhauSettings (nút "Kiểm tra").
 */
object XnhauAuth {
    const val TAG = "Xnhau_debug"
    const val UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    var prefs: SharedPreferences? = null

    @Volatile
    var baseUrl = "https://xnhau.plus"

    // ---------- Cookie ----------
    private val jar = ConcurrentHashMap<String, String>()

    @Volatile
    private var settingsVersion = 0
    private var jarVersion = -1
    private var lastLoginAttempt = 0L

    fun settingsChanged() {
        settingsVersion++
    }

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

    fun headers(): Map<String, String> {
        syncJar()
        val c = cookieHeader()
        return if (c.isEmpty()) mapOf("User-Agent" to UA) else mapOf("User-Agent" to UA, "Cookie" to c)
    }

    fun absorb(cookies: Map<String, String>) {
        if (cookies.isEmpty()) return
        jar.putAll(cookies)
        prefs?.edit()?.putString(XnhauSettings.KEY_SESSION, cookieHeader())?.apply()
    }

    fun hasCredentials(): Boolean {
        val p = prefs ?: return false
        return !p.getString(XnhauSettings.KEY_USER, "").isNullOrBlank() &&
            !p.getString(XnhauSettings.KEY_PASS, "").isNullOrBlank()
    }

    // ---------- Trạng thái ----------
    data class Status(val loggedIn: Boolean, val user: String?, val member: String?)

    // Khách: data-member="0" + menu .xnhd-guest. Đã đăng nhập: data-member="2" + tên ở .xnhd-user-name
    fun parseStatus(html: String): Status {
        val member = Regex("""data-member="(\d+)"""").find(html)?.groupValues?.get(1)
        val user = Regex("""class="xnhd-user-name"[^>]*>([^<]+)<""").find(html)?.groupValues?.get(1)?.trim()
        val guest = member == "0" || html.contains("class=\"xnhd-guest\"")
        val logged = !guest && (user != null || (member != null && member != "0"))
        return Status(logged, user, member)
    }

    fun isGuest(html: String) = !parseStatus(html).loggedIn

    suspend fun check(): Status {
        val res = app.get("$baseUrl/", headers = headers())
        absorb(res.cookies)
        return parseStatus(res.text).also { Log.d(TAG, "check -> $it") }
    }

    // ---------- Đăng nhập ----------
    data class LoginResult(val ok: Boolean, val message: String)

    private fun decodeUnicode(s: String): String =
        Regex("""\\u([0-9a-fA-F]{4})""").replace(s) { it.groupValues[1].toInt(16).toChar().toString() }
            .replace("\\/", "/")

    /**
     * Đọc form đăng nhập thật của site (không đoán tên trường), điền tài khoản, gửi đi,
     * rồi tải lại trang chủ để xác nhận. force = true: bỏ qua giới hạn 10 phút (nút Kiểm tra).
     */
    suspend fun login(force: Boolean = false): LoginResult {
        syncJar()
        val p = prefs ?: return LoginResult(false, "Chưa khởi tạo cài đặt.")
        val user = p.getString(XnhauSettings.KEY_USER, "").orEmpty().trim()
        val pass = p.getString(XnhauSettings.KEY_PASS, "").orEmpty()
        if (user.isEmpty() || pass.isEmpty()) return LoginResult(false, "Chưa nhập tên đăng nhập hoặc mật khẩu.")

        val now = System.currentTimeMillis()
        if (!force && now - lastLoginAttempt < 10 * 60 * 1000L) {
            return LoginResult(false, "Vừa thử đăng nhập, đợi 10 phút để tránh bị khoá.")
        }
        lastLoginAttempt = now

        return try {
            val b = baseUrl
            // Đăng nhập bằng mật khẩu: bỏ cookie phiên cũ để thử sạch.
            jar.clear()
            parseCookies(p.getString(XnhauSettings.KEY_COOKIE, ""))

            val ajax = mapOf("X-Requested-With" to "XMLHttpRequest")
            val formRes = app.get("$b/login/", headers = headers() + ajax, referer = "$b/")
            absorb(formRes.cookies)
            val doc: Document = Jsoup.parse(formRes.text, "$b/")

            val form: Element = doc.select("form").firstOrNull { f: Element ->
                f.selectFirst("input[type=password]") != null
            } ?: run {
                Log.d(TAG, "login: no form. code=${formRes.code} head=${formRes.text.take(300)}")
                return LoginResult(false, "Không tìm thấy form đăng nhập (HTTP ${formRes.code}). Site có thể đã đổi.")
            }

            val formHtml: String = form.outerHtml()
            val hasCaptcha = Regex("(?i)cf-turnstile|g-recaptcha|h-captcha|data-sitekey|name=\"[^\"]*captcha")
                .containsMatchIn(formHtml)

            // Lấy mọi trường có sẵn (ẩn, remember_me...), rồi điền tên + mật khẩu.
            val fields = LinkedHashMap<String, String>()
            for (input: Element in form.select("input[name]")) {
                val n: String = input.attr("name")
                val type: String = input.attr("type").lowercase()
                if (type == "checkbox" || type == "radio") {
                    if (input.hasAttr("checked") || n.contains("remember")) fields[n] = input.attr("value").ifBlank { "1" }
                } else if (type != "submit" && type != "button") {
                    fields[n] = input.attr("value")
                }
            }
            val passInput: Element? = form.selectFirst("input[type=password]")
            val passName: String = passInput?.attr("name").orEmpty().ifBlank { "pass" }
            val userInput: Element? =
                form.selectFirst("input[type=text][name], input[type=email][name], input:not([type])[name]")
            val userName: String = userInput?.attr("name").orEmpty().ifBlank { "username" }
            fields[userName] = user
            fields[passName] = pass
            if (!fields.containsKey("format")) fields["format"] = "json"
            if (!fields.containsKey("mode")) fields["mode"] = "async"

            val action: String = form.attr("abs:action").ifBlank { "$b/login/" }
            Log.d(TAG, "login: action=$action fields=${fields.keys} captcha=$hasCaptcha")

            val res = app.post(action, headers = headers() + ajax, referer = "$b/", data = fields)
            absorb(res.cookies)
            val body = decodeUnicode(res.text)
            Log.d(TAG, "login: code=${res.code} cookies=${res.cookies.keys} body=${body.take(400)}")

            // Xác nhận bằng trang chủ: đây mới là kết quả thật.
            val st = check()
            if (st.loggedIn) {
                LoginResult(true, "Đăng nhập thành công" + (st.user?.let { ": $it" } ?: "") + ".")
            } else {
                prefs?.edit()?.remove(XnhauSettings.KEY_SESSION)?.apply()
                val errors = Regex(""""message"\s*:\s*"([^"]+)"""").findAll(body)
                    .map { it.groupValues[1] }.distinct().toList()
                val msg = when {
                    errors.isNotEmpty() -> "Site báo: " + errors.joinToString("; ") +
                        ". Nếu báo ô bắt buộc thì đó là ô xác minh Cloudflare: hãy dùng \"Đăng nhập bằng trình duyệt\"."
                    hasCaptcha || body.contains("captcha", ignoreCase = true) ->
                        "Site yêu cầu xác minh Cloudflare, plugin không tự vượt được. Hãy dùng \"Đăng nhập bằng trình duyệt\"."
                    else -> "Đăng nhập không thành công (HTTP ${res.code}). Kiểm tra lại tên/mật khẩu, hoặc dùng cookie."
                }
                LoginResult(false, msg)
            }
        } catch (e: Exception) {
            Log.d(TAG, "login error: ${e.message}")
            LoginResult(false, "Lỗi kết nối: ${e.message}")
        }
    }
}
