package recloudstream

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Đăng nhập bằng trình duyệt trong app.
 * Người dùng tự đăng nhập và bấm ô Cloudflare Turnstile (plugin không tự vượt được),
 * plugin chỉ đọc cookie phiên từ WebView khi trang đã ở trạng thái đăng nhập.
 */
object XnhauWebLogin {

    private fun origin(url: String?): String? =
        url?.let { Regex("""^https?://[^/]+""").find(it)?.value }

    @SuppressLint("SetJavaScriptEnabled")
    fun show(ctx: Context, onCookies: (origin: String, cookie: String) -> Unit) {
        val pad = (8 * ctx.resources.displayMetrics.density).toInt()
        val dialog = Dialog(ctx, android.R.style.Theme_DeviceDefault_NoActionBar)

        val info = TextView(ctx).apply {
            text = "Bấm \"Đăng nhập\" trên trang, nhập tài khoản và bấm ô Cloudflare. " +
                "Đăng nhập xong plugin tự lưu, hoặc bấm \"Xong\"."
            setPadding(pad * 2, pad, pad * 2, pad)
        }

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)

        var finished = false
        val web = WebView(ctx)
        cm.setAcceptThirdPartyCookies(web, true)

        fun finish() {
            if (finished) return
            val o = origin(web.url) ?: XnhauAuth.baseUrl
            val c = cm.getCookie(o).orEmpty()
            if (c.isBlank()) {
                info.text = "Chưa có cookie. Hãy đăng nhập trên trang trước."
                return
            }
            finished = true
            cm.flush()
            onCookies(o, c)
            dialog.dismiss()
        }

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            userAgentString = XnhauAuth.UA // cùng User-Agent với plugin, phòng khi phiên gắn với UA
        }
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                info.text = "Đang tải: " + (origin(url) ?: "")
            }

            override fun onPageFinished(view: WebView, url: String?) {
                // Đọc trạng thái đăng nhập ngay trên trang (data-member khác 0 = đã đăng nhập)
                view.evaluateJavascript(
                    "(function(){var e=document.getElementById('xnia');" +
                        "var n=document.querySelector('.xnhd-user-name');" +
                        "return (e?e.getAttribute('data-member'):'') + '|' + (n?n.textContent.trim():'');})()"
                ) { raw ->
                    val v = raw.orEmpty().trim('"')
                    val member = v.substringBefore('|')
                    val name = v.substringAfter('|', "")
                    if (member.isNotEmpty() && member != "0") {
                        info.text = "Đã đăng nhập: $name. Đang lưu..."
                        finish()
                    } else {
                        info.text = "Chưa đăng nhập. Bấm \"Đăng nhập\" trên trang."
                    }
                }
            }
        }

        val done = Button(ctx).apply { text = "Xong"; setOnClickListener { finish() } }
        val cancel = Button(ctx).apply { text = "Huỷ"; setOnClickListener { dialog.dismiss() } }
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(cancel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(done, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(info)
            addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(bar)
        }

        dialog.setContentView(root)
        dialog.setOnDismissListener { runCatching { web.stopLoading(); web.destroy() } }
        dialog.show()
        // Cho phép bàn phím hiện khi gõ vào ô trong WebView
        dialog.window?.clearFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        )
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        web.requestFocus()
        web.loadUrl(XnhauAuth.baseUrl + "/")
    }
}
