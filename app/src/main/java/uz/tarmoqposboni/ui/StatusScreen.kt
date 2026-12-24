package uz.tarmoqposboni.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uz.tarmoqposboni.R
import uz.tarmoqposboni.core.UseCase
import uz.tarmoqposboni.core.usableFor
import uz.tarmoqposboni.monitor.Status
import uz.tarmoqposboni.monitor.Texts
import uz.tarmoqposboni.net.NetReader

@Composable
fun StatusScreen(vm: AppViewModel, go: (Dest) -> Unit) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val outages by vm.outages.collectAsStateWithLifecycle()
    var permissionTick by remember { mutableIntStateOf(0) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionTick++
        vm.check()
    }
    val status = if (settings.monitoring) live else vm.oneOff ?: Status()
    val phoneGranted = remember(permissionTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) ==
            PackageManager.PERMISSION_GRANTED
    }
    val reader = remember { NetReader(context) }
    val otherVpn = remember(status) { reader.otherVpn() }
    val privateDns = remember(status) { reader.strictPrivateDns() }

    Page(stringResource(R.string.app_name)) {
        Text(
            Texts.headline(context, status.quality, status.net),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        val stats = status.stats
        if (stats.count > 0) {
            Info(
                stringResource(
                    R.string.stats_line,
                    stats.lastMs?.toString() ?: "—",
                    stats.jitterMs?.toString() ?: "—",
                    stats.lossPercent.toString(),
                ),
            )
        }
        val net = status.net
        if (net != null && net.wifi) {
            net.wifiRssi?.let { Info(stringResource(R.string.wifi_line, it)) }
        } else if (net != null && net.hasNetwork) {
            Info(
                stringResource(
                    R.string.signal_line,
                    net.rsrp?.toString() ?: "—",
                    Texts.level(context, net.signal),
                ),
            )
            if (net.rsrq != null || net.sinr != null) {
                Info(
                    stringResource(
                        R.string.signal_more,
                        net.rsrq?.toString() ?: "—",
                        net.sinr?.toString() ?: "—",
                    ),
                )
            }
        }
        status.outageSince?.let {
            Warning(stringResource(R.string.outage_now, Texts.duration(context, System.currentTimeMillis() - it)))
        }

        BigButton(
            stringResource(if (vm.checking) R.string.q_checking else R.string.check),
            enabled = !vm.checking,
        ) { vm.check() }
        SwitchRow(
            stringResource(R.string.monitoring),
            settings.monitoring,
            { on ->
                if (on) permissions.launch(wantedPermissions())
                vm.setMonitoring(on)
            },
            detail = stringResource(R.string.monitoring_detail),
        )

        if (!phoneGranted) {
            Section(stringResource(R.string.perm_title)) {
                Info(stringResource(R.string.perm_text))
                SecondButton(stringResource(R.string.perm_grant)) { permissions.launch(wantedPermissions()) }
            }
        }
        if (otherVpn) Warning(stringResource(R.string.warn_vpn))
        if (privateDns) Warning(stringResource(R.string.warn_private_dns))

        Section(stringResource(R.string.today)) {
            val since = startOfDay()
            val today = outages.filter { it.startedAt >= since }
            val total = today.sumOf { it.durationMs?.takeIf { d -> d > 0 } ?: 0L }
            Info(
                if (today.isEmpty()) {
                    stringResource(R.string.today_none)
                } else {
                    stringResource(R.string.today_outages, today.size, Texts.duration(context, total))
                },
            )
        }

        Section(stringResource(R.string.enough_for)) {
            usableFor(status.quality, status.stats, null).forEach { (use, ok) ->
                val name = stringResource(
                    when (use) {
                        UseCase.CHAT -> R.string.use_chat
                        UseCase.CALL -> R.string.use_call
                        UseCase.VIDEO -> R.string.use_video
                        UseCase.GAME -> R.string.use_game
                    },
                )
                val answer = stringResource(
                    when (ok) {
                        true -> R.string.yes
                        false -> R.string.no
                        null -> R.string.unknown_yet
                    },
                )
                Info("$name: $answer")
            }
        }

        LinkRow(stringResource(R.string.diag_title), stringResource(R.string.diag_detail)) { go(Dest.DIAGNOSE) }
        LinkRow(stringResource(R.string.services_title), stringResource(R.string.services_detail)) { go(Dest.SERVICES) }
        LinkRow(stringResource(R.string.journal_title)) { go(Dest.JOURNAL) }
        LinkRow(stringResource(R.string.traffic_title)) { go(Dest.TRAFFIC) }
        LinkRow(stringResource(R.string.codes_title)) { go(Dest.CODES) }
    }
}
