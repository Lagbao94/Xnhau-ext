package recloudstream

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Hộp thoại "Tài khoản xNhau" mở từ nút ⚙ của plugin trong CloudStream. */
object XnhauSettings {
    const val PREFS = "xnhau_prefs"
    const val KEY_USER = "username"
    const val KEY_PASS = "password"
    const val KEY_COOKIE = "cookie"    // cookie người dùng tự dán
    const val KEY_SESSION = "session"  // cookie phiên plugin tự lưu sau khi đăng nhập

    fun show(ctx: Context, prefs: SharedPreferences, onChanged: () -> Unit) {
        val pad = (16 * ctx.resources.displayMetrics.density).toInt()

        val status = TextView(ctx).apply {
            text = when {
                !prefs.getString(KEY_SESSION, "").isNullOrBlank() -> "Trạng thái: đã có phiên đăng nhập."
                !prefs.getString(KEY_COOKIE, "").isNullOrBlank() -> "Trạng thái: dùng cookie đã dán."
                !prefs.getString(KEY_USER, "").isNullOrBlank() -> "Trạng thái: sẽ đăng nhập khi phát video."
                else -> "Trạng thái: chưa đăng nhập (chỉ có 480p/720p)."
            }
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
            text = "Hoặc dán cookie đăng nhập từ trình duyệt (dùng khi đăng nhập bằng mật khẩu bị lỗi/captcha):"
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

        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(status); addView(user); addView(pass); addView(note); addView(cookie)
        }

        AlertDialog.Builder(ctx)
            .setTitle("Tài khoản xNhau")
            .setView(ScrollView(ctx).apply { addView(layout) })
            .setPositiveButton("Lưu") { _, _ ->
                prefs.edit()
                    .putString(KEY_USER, user.text.toString().trim())
                    .putString(KEY_PASS, pass.text.toString())
                    .putString(KEY_COOKIE, cookie.text.toString().trim())
                    .remove(KEY_SESSION) // bắt đăng nhập lại bằng thông tin mới
                    .apply()
                onChanged()
            }
            .setNeutralButton("Đăng xuất") { _, _ ->
                prefs.edit().clear().apply()
                onChanged()
            }
            .setNegativeButton("Huỷ", null)
            .show()
    }
}
