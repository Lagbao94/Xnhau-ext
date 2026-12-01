package recloudstream

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.os.Handler
import android.os.Looper
import kotlin.concurrent.thread
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/** Hộp thoại "Tài khoản xNhau" mở từ nút ⚙ của plugin trong CloudStream. */
object XnhauSettings {
    const val PREFS = "xnhau_prefs"
    const val KEY_USER = "username"
    const val KEY_PASS = "password"
    const val KEY_COOKIE = "cookie"    // cookie người dùng tự dán
    const val KEY_SESSION = "session"  // cookie phiên plugin tự lưu sau khi đăng nhập

    private fun savedStatus(prefs: SharedPreferences) = when {
        !prefs.getString(KEY_SESSION, "").isNullOrBlank() -> "Trạng thái: đã lưu phiên. Bấm Kiểm tra để xác nhận."
        !prefs.getString(KEY_COOKIE, "").isNullOrBlank() -> "Trạng thái: dùng cookie đã dán. Bấm Kiểm tra để xác nhận."
        !prefs.getString(KEY_USER, "").isNullOrBlank() -> "Trạng thái: có tài khoản, chưa đăng nhập. Bấm Kiểm tra."
        else -> "Trạng thái: chưa đăng nhập (chỉ có 480p/720p)."
    }

    /**
     * Chạy một hàm suspend ở luồng nền rồi trả kết quả về luồng giao diện.
     * Chỉ dùng thư viện chuẩn Kotlin (không cần kotlinx.coroutines lúc biên dịch).
     */
    private fun runInBackground(work: suspend () -> String, onDone: (String) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        thread {
            work.startCoroutine(Continuation(EmptyCoroutineContext) { result ->
                val msg = result.getOrElse { e -> "❌ Lỗi: ${e.message}" }
                main.post { onDone(msg) }
            })
        }
    }

    fun show(ctx: Context, prefs: SharedPreferences) {
        val pad = (16 * ctx.resources.displayMetrics.density).toInt()

        val status = TextView(ctx).apply {
            text = savedStatus(prefs)
            setPadding(0, 0, 0, pad / 2)
        }
        val user = EditText(ctx).apply {
            hint = "Tên đăng nhập hoặc e-mail"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            setText(prefs.getString(KEY_USER, ""))
        }
        val pass = EditText(ctx).apply {
            hint = "Mật khẩu"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString(KEY_PASS, ""))
        }
        val note = TextView(ctx).apply {
            text = "Hoặc dán cookie đăng nhập từ trình duyệt (khi đăng nhập bằng mật khẩu bị lỗi/captcha):"
            setPadding(0, pad, 0, 0)
        }
        val cookie = EditText(ctx).apply {
            hint = "PHPSESSID=...; kt_member=..."
            minLines = 2
            maxLines = 5
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(prefs.getString(KEY_COOKIE, ""))
        }
        val logout = Button(ctx).apply { text = "Đăng xuất / xoá tài khoản" }

        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(status); addView(user); addView(pass); addView(note); addView(cookie); addView(logout)
        }

        fun save() {
            prefs.edit()
                .putString(KEY_USER, user.text.toString().trim())
                .putString(KEY_PASS, pass.text.toString())
                .putString(KEY_COOKIE, cookie.text.toString().trim())
                .remove(KEY_SESSION)
                .apply()
            XnhauAuth.settingsChanged()
        }

        val dialog = AlertDialog.Builder(ctx)
            .setTitle("Tài khoản xNhau")
            .setView(ScrollView(ctx).apply { addView(layout) })
            .setPositiveButton("Lưu") { _, _ -> save() }
            .setNeutralButton("Kiểm tra", null) // gán xử lý sau show() để hộp thoại không tự đóng
            .setNegativeButton("Đóng", null)
            .show()

        logout.setOnClickListener {
            prefs.edit().clear().apply()
            XnhauAuth.settingsChanged()
            user.setText(""); pass.setText(""); cookie.setText("")
            status.text = "Đã đăng xuất. " + savedStatus(prefs)
        }

        val checkBtn = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
        checkBtn.setOnClickListener {
            save()
            checkBtn.isEnabled = false
            val usePassword = user.text.isNotBlank() && pass.text.isNotEmpty()
            status.text = if (usePassword) "Đang đăng nhập..." else "Đang kiểm tra cookie..."
            val hasCookie = cookie.text.isNotBlank()
            runInBackground(work = {
                if (usePassword) {
                    val r = XnhauAuth.login(force = true)
                    (if (r.ok) "✅ " else "❌ ") + r.message
                } else if (hasCookie) {
                    val st = XnhauAuth.check()
                    if (st.loggedIn) "✅ Cookie hợp lệ" + (st.user?.let { u -> ": $u" } ?: "") + "."
                    else "❌ Cookie không hợp lệ hoặc đã hết hạn. Lấy lại cookie mới từ trình duyệt."
                } else {
                    "Nhập tài khoản hoặc dán cookie trước khi kiểm tra."
                }
            }, onDone = { msg ->
                status.text = msg
                checkBtn.isEnabled = true
            })
        }
    }
}
