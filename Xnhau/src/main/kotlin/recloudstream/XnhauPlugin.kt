package recloudstream

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class XnhauPlugin : Plugin() {
    override fun load(context: Context) {
        val prefs = context.getSharedPreferences(XnhauSettings.PREFS, Context.MODE_PRIVATE)
        XnhauProvider.prefs = prefs
        registerMainAPI(XnhauProvider())

        // Hiện nút ⚙ cạnh plugin trong Cài đặt -> Extensions
        openSettings = { ctx ->
            XnhauSettings.show(ctx, prefs) { XnhauProvider.settingsChanged() }
        }
    }
}
