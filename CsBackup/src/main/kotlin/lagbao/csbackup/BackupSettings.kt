package lagbao.csbackup

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread

object BackupSettings {
    const val PREFS = "csbackup_prefs"
    private const val KEY_TOKEN = "token"
    private const val KEY_REPO = "repo"

    fun show(ctx: Context, prefs: SharedPreferences) {
        val pad = (16 * ctx.resources.displayMetrics.density).toInt()
        val main = Handler(Looper.getMainLooper())
        val found = GitHubBackup.scan(ctx)

        val status = TextView(ctx).apply {
            text = "Tìm thấy ${found.size} plugin trên máy:\n" +
                found.joinToString(", ") { "${it.name} v${it.version}" }
            setPadding(0, 0, 0, pad / 2)
            setTextIsSelectable(true)
        }
        val repo = EditText(ctx).apply {
            hint = "Repo GitHub, vd: Lagbao94/cs3-backup"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(prefs.getString(KEY_REPO, ""))
        }
        val token = EditText(ctx).apply {
            hint = "Token GitHub (github_pat_...)"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.getString(KEY_TOKEN, ""))
        }
        val note = TextView(ctx).apply {
            text = "Token chỉ nên có quyền Contents: Read and write cho đúng repo sao lưu."
            setPadding(0, pad / 2, 0, 0)
        }
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(status); addView(repo); addView(token); addView(note)
        }

        fun save() {
            prefs.edit()
                .putString(KEY_REPO, repo.text.toString().trim())
                .putString(KEY_TOKEN, token.text.toString().trim())
                .apply()
        }

        val dialog = AlertDialog.Builder(ctx)
            .setTitle("Sao lưu plugin lên GitHub")
            .setView(ScrollView(ctx).apply { addView(layout) })
            .setPositiveButton("Sao lưu", null) // gán sau show() để hộp thoại không tự đóng
            .setNeutralButton("Lưu") { _, _ -> save() }
            .setNegativeButton("Đóng", null)
            .show()

        val backupBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        backupBtn.setOnClickListener {
            save()
            backupBtn.isEnabled = false
            dialog.setCancelable(false)
            val t = token.text.toString().trim()
            val r = repo.text.toString().trim()
            val appCtx = ctx.applicationContext
            thread {
                val result = try {
                    GitHubBackup.run(appCtx, t, r) { msg -> main.post { status.text = msg } }
                } catch (e: Exception) {
                    "❌ Lỗi: ${e.message}"
                }
                main.post {
                    status.text = result
                    backupBtn.isEnabled = true
                    dialog.setCancelable(true)
                }
            }
        }
    }
}
