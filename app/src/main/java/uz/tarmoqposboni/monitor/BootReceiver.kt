package uz.tarmoqposboni.monitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import uz.tarmoqposboni.app
import uz.tarmoqposboni.data.DnsChoice
import uz.tarmoqposboni.dns.DnsVpnService

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val settings = context.app.prefs.current()
                if (settings.monitoring && settings.startOnBoot) runCatching { MonitorService.start(context) }
                val dnsWanted = settings.dns != DnsChoice.OPERATOR || settings.blockAds
                if (dnsWanted && VpnService.prepare(context) == null) runCatching { DnsVpnService.start(context) }
            } finally {
                pending.finish()
            }
        }
    }
}
