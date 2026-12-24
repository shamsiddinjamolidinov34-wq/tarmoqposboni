package uz.tarmoqposboni.widget

import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import uz.tarmoqposboni.R
import uz.tarmoqposboni.app
import uz.tarmoqposboni.data.AppLocale
import uz.tarmoqposboni.monitor.MonitorService
import uz.tarmoqposboni.monitor.MonitorState
import uz.tarmoqposboni.monitor.Status
import uz.tarmoqposboni.monitor.Texts

/** Tezkor sozlamalar tugmasi: kuzatuvni yoqish va o'chirish. */
class CheckTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    override fun onStartListening() {
        job = scope.launch { MonitorState.status.collect { render(it) } }
    }

    override fun onStopListening() {
        job?.cancel()
    }

    override fun onClick() {
        val running = MonitorState.status.value.running
        scope.launch { app.prefs.update { it.copy(monitoring = !running) } }
        if (running) MonitorService.stop(this) else runCatching { MonitorService.start(this) }
    }

    private fun render(status: Status) {
        val tile = qsTile ?: return
        tile.state = if (status.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.app_name)
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = if (status.running) Texts.quality(this, status.quality) else getString(R.string.widget_off)
        }
        tile.updateTile()
    }
}
