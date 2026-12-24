package uz.tarmoqposboni.ui

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uz.tarmoqposboni.R
import uz.tarmoqposboni.data.AppLocale
import uz.tarmoqposboni.data.DnsChoice
import uz.tarmoqposboni.dns.DnsVpnService

@Composable
private fun dnsName(choice: DnsChoice): String = stringResource(
    when (choice) {
        DnsChoice.OPERATOR -> R.string.dns_operator
        DnsChoice.CLOUDFLARE -> R.string.dns_cloudflare
        DnsChoice.GOOGLE -> R.string.dns_google
    },
)

@Composable
fun SettingsScreen(vm: AppViewModel, go: (Dest) -> Unit) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    Page(stringResource(R.string.tab_settings)) {
        SwitchRow(stringResource(R.string.monitoring), settings.monitoring, { on ->
            if (on) permissions.launch(wantedPermissions())
            vm.setMonitoring(on)
        }, detail = stringResource(R.string.monitoring_detail))
        SwitchRow(stringResource(R.string.set_boot), settings.startOnBoot, { on ->
            vm.update { it.copy(startOnBoot = on) }
        })
        SwitchRow(stringResource(R.string.set_voice), settings.voice, { on ->
            vm.update { it.copy(voice = on) }
        })
        SwitchRow(stringResource(R.string.set_sound), settings.sound, { on ->
            vm.update { it.copy(sound = on) }
        })
        SwitchRow(stringResource(R.string.set_vibrate), settings.vibrate, { on ->
            vm.update { it.copy(vibrate = on) }
        })

        LinkRow(stringResource(R.string.dns_title), dnsName(settings.dns)) { go(Dest.DNS) }
        LinkRow(stringResource(R.string.traffic_title)) { go(Dest.TRAFFIC) }
        LinkRow(stringResource(R.string.battery_title), stringResource(R.string.battery_detail)) { go(Dest.BATTERY) }
        LinkRow(stringResource(R.string.codes_title)) { go(Dest.CODES) }

        Heading(stringResource(R.string.cap_title))
        listOf(100, 200, 500).forEach { cap ->
            RadioRow(stringResource(R.string.cap_value, cap), settings.testCapMb == cap) {
                vm.update { it.copy(testCapMb = cap) }
            }
        }

        Heading(stringResource(R.string.lang_title))
        val current = AppLocale.get(context)
        listOf("" to R.string.lang_system, "uz" to R.string.lang_uz, "ru" to R.string.lang_ru).forEach { (code, label) ->
            RadioRow(stringResource(label), current == code) {
                if (current != code) {
                    AppLocale.set(context, code)
                    vm.restartServices()
                    (context as? Activity)?.recreate()
                }
            }
        }

        LinkRow(stringResource(R.string.about_title)) { go(Dest.ABOUT) }
    }
}

@Composable
fun DnsPage(vm: AppViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val queries by DnsVpnService.queries.collectAsStateWithLifecycle()
    val blocked by DnsVpnService.blocked.collectAsStateWithLifecycle()
    var pending by rememberSaveable { mutableStateOf<Pair<DnsChoice, Boolean>?>(null) }
    var denied by remember { mutableStateOf(false) }
    var custom by rememberSaveable(settings.customBlock) { mutableStateOf(settings.customBlock) }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val wanted = pending
        pending = null
        if (result.resultCode == Activity.RESULT_OK && wanted != null) {
            vm.applyDns(wanted.first, wanted.second)
        } else {
            denied = true
        }
    }

    fun choose(choice: DnsChoice, blockAds: Boolean) {
        denied = false
        val tunnel = choice != DnsChoice.OPERATOR || blockAds
        val intent = if (tunnel) VpnService.prepare(context) else null
        if (intent == null) {
            vm.applyDns(choice, blockAds)
        } else {
            pending = choice to blockAds
            consent.launch(intent)
        }
    }

    Page(stringResource(R.string.dns_title), onBack) {
        Info(stringResource(R.string.dns_intro))
        DnsChoice.entries.forEach { choice ->
            RadioRow(dnsName(choice), settings.dns == choice) { choose(choice, settings.blockAds) }
        }
        SwitchRow(
            stringResource(R.string.block_ads),
            settings.blockAds,
            { on -> choose(settings.dns, on) },
            detail = stringResource(R.string.block_ads_detail),
        )
        if (denied) Warning(stringResource(R.string.vpn_denied))
        vm.tunnelOk?.let {
            if (it) Announce(stringResource(R.string.tunnel_ok)) else Warning(stringResource(R.string.tunnel_fail))
        }
        if (settings.dns != DnsChoice.OPERATOR || settings.blockAds) {
            Info(stringResource(R.string.dns_counts, queries, blocked))
        }

        BigButton(
            stringResource(if (vm.dnsBusy) R.string.q_checking else R.string.dns_test),
            enabled = !vm.dnsBusy,
        ) { vm.testDnsServers() }
        vm.dnsResults?.let { results ->
            results.forEach {
                Info(
                    stringResource(
                        R.string.dns_line,
                        dnsName(it.choice),
                        it.medianMs?.toString() ?: "—",
                        it.failed,
                    ),
                )
            }
            val best = results.filter { it.medianMs != null }
                .minByOrNull { it.failed * 1000 + (it.medianMs ?: 0) }
            if (best != null) Announce(stringResource(R.string.dns_best, dnsName(best.choice)))
        }

        OutlinedTextField(
            value = custom,
            onValueChange = { custom = it.take(4000) },
            label = { Text(stringResource(R.string.block_custom)) },
            minLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )
        SecondButton(stringResource(R.string.save)) { vm.saveBlockList(custom) }
    }
}

@Composable
fun BatteryPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val maker = Build.MANUFACTURER.lowercase()
    val xiaomi = "xiaomi" in maker || "redmi" in maker || "poco" in maker
    val guide = when {
        "samsung" in maker -> R.string.battery_samsung
        xiaomi -> R.string.battery_xiaomi
        "honor" in maker || "huawei" in maker -> R.string.battery_honor
        "tecno" in maker || "infinix" in maker || "itel" in maker -> R.string.battery_tecno
        else -> R.string.battery_generic
    }
    Page(stringResource(R.string.battery_title), onBack) {
        Info(stringResource(R.string.battery_intro))
        Section(Build.MANUFACTURER) { Info(stringResource(guide)) }
        BigButton(stringResource(R.string.battery_open)) {
            context.startSafely(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
        SecondButton(stringResource(R.string.app_settings)) {
            context.startSafely(appDetails(context.packageName))
        }
        if (xiaomi) {
            SecondButton(stringResource(R.string.autostart)) {
                context.startSafely(
                    Intent().setClassName(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.autostart.AutoStartManagementActivity",
                    ),
                )
            }
        }
    }
}

@Composable
fun AboutPage(onBack: () -> Unit) {
    val context = LocalContext.current
    Page(stringResource(R.string.about_title), onBack) {
        Info(stringResource(R.string.about_text))
        Section(stringResource(R.string.privacy_title)) {
            Info(stringResource(R.string.privacy_local))
            Info(stringResource(R.string.privacy_servers))
        }
        SecondButton(stringResource(R.string.mlab_policy)) { context.startSafely(viewUrl(MLAB_PRIVACY)) }
    }
}
