package lagbao.csbackup

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

/** Plugin không có nguồn phim, chỉ có nút ⚙ để sao lưu. */
@CloudstreamPlugin
class CsBackupPlugin : Plugin() {
    override fun load(context: Context) {
        val prefs = context.getSharedPreferences(BackupSettings.PREFS, Context.MODE_PRIVATE)
        openSettings = { ctx -> BackupSettings.show(ctx, prefs) }
    }
}
