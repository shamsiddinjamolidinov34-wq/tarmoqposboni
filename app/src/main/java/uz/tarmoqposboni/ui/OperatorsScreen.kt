package uz.tarmoqposboni.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uz.tarmoqposboni.R
import uz.tarmoqposboni.core.OperatorScore
import uz.tarmoqposboni.core.operatorScore
import uz.tarmoqposboni.data.DayStat
import uz.tarmoqposboni.data.TestResult
import uz.tarmoqposboni.monitor.Texts
import uz.tarmoqposboni.net.NetReader

/** Oxirgi 5 ta test va 7 kunlik barqarorlik bo'yicha baho. */
private fun score(list: List<TestResult>, stats: List<DayStat>, operator: String): OperatorScore? {
    val recent = list.take(5)
    val local = stats.filter { it.operator == operator }
    val monitored = local.sumOf { it.monitoredSec }
    val source = list.firstOrNull { it.monitoredSec > 0 }
    return operatorScore(
        downMbps = recent.map { it.downMbps }.average(),
        upMbps = recent.mapNotNull { it.upMbps }.takeIf { it.isNotEmpty() }?.average(),
        latencyMs = recent.mapNotNull { it.latencyMs }.takeIf { it.isNotEmpty() }?.average()?.toInt(),
        jitterMs = recent.mapNotNull { it.jitterMs }.takeIf { it.isNotEmpty() }?.average()?.toInt(),
        monitoredSec = if (monitored > 0) monitored else source?.monitoredSec ?: 0L,
        outageSec = if (monitored > 0) local.sumOf { it.outageSec } else source?.outageSec ?: 0L,
        outages = if (monitored > 0) local.sumOf { it.outages } else source?.outages ?: 0,
    )
}

@Composable
fun OperatorsScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val tests by vm.tests.collectAsStateWithLifecycle()
    val stats by vm.dayStats.collectAsStateWithLifecycle()
    var consent by remember { mutableStateOf(false) }
    var url by rememberSaveable(settings.localTestUrl) { mutableStateOf(settings.localTestUrl) }
    var refresh by remember { mutableIntStateOf(0) }
    val reader = remember { NetReader(context) }
    val sims = remember(refresh) { reader.sims() }
    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose { }
    }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) vm.exportTo(uri)
    }
    val opener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importFrom(uri)
    }

    if (consent) {
        ConsentDialog(
            onAgree = {
                consent = false
                vm.update { it.copy(speedConsent = true) }
                vm.speedTest()
            },
            onDismiss = { consent = false },
        )
    }

    Page(stringResource(R.string.tab_operators)) {
        if (sims.isEmpty()) Info(stringResource(R.string.no_sim))
        sims.forEach { sim ->
            Section(stringResource(R.string.sim_title, sim.slot + 1, sim.name)) {
                Info(
                    stringResource(
                        R.string.signal_line,
                        sim.rsrp?.toString() ?: "—",
                        Texts.level(context, sim.level),
                    ),
                )
                Info(Texts.netType(context, sim.netType))
                if (sim.isData) Info(stringResource(R.string.sim_data))
            }
        }
        SecondButton(stringResource(R.string.refresh)) { refresh++ }

        Heading(stringResource(R.string.speed_test))
        Info(stringResource(R.string.speed_note))
        val phase = vm.speedPhase
        if (phase != null) {
            Announce(stringResource(phase.label))
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            BigButton(stringResource(R.string.speed_start)) {
                if (settings.speedConsent) vm.speedTest() else consent = true
            }
        }
        vm.speedError?.let { Warning(stringResource(it.label)) }
        vm.lastTest?.let {
            Announce(
                stringResource(
                    R.string.speed_result,
                    it.downMbps.one(),
                    it.upMbps?.one() ?: "—",
                    it.latencyMs?.toString() ?: "—",
                ),
            )
        }
        Info(stringResource(R.string.switch_sim_hint))
        SecondButton(stringResource(R.string.sim_settings)) {
            context.startSafely(Intent(Settings.ACTION_WIRELESS_SETTINGS))
        }

        Heading(stringResource(R.string.routes_title))
        SecondButton(stringResource(R.string.routes_check), enabled = !vm.routesBusy) { vm.compareRoutes() }
        vm.routes?.let { (local, world) ->
            Announce(stringResource(R.string.routes_result, local?.toString() ?: "—", world?.toString() ?: "—"))
        }
        OutlinedTextField(
            value = url,
            onValueChange = { url = it.trim() },
            label = { Text(stringResource(R.string.local_url)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        SecondButton(
            stringResource(R.string.local_test),
            enabled = url.startsWith("https://") && !vm.localBusy,
        ) { vm.localTest(url) }
        vm.localError?.let { Warning(stringResource(it)) }
        vm.localMbps?.let { Announce(stringResource(R.string.local_result, it.one())) }

        if (tests.isNotEmpty()) Heading(stringResource(R.string.compare))
        tests.groupBy { it.operator }
            .map { (operator, list) -> Triple(operator, list, score(list, stats, operator)) }
            .sortedByDescending { it.third?.total ?: -1 }
            .forEach { (operator, list, result) ->
                Section(operator) {
                    if (result != null) {
                        Info(stringResource(R.string.score_total, result.total))
                        Info(
                            stringResource(
                                R.string.score_parts,
                                result.speed?.toString() ?: "—",
                                result.response?.toString() ?: "—",
                                result.stability?.toString() ?: "—",
                            ),
                        )
                        if (result.stability == null) Info(stringResource(R.string.stability_hint))
                    }
                    val last = list.first()
                    Info(
                        formatTime(last.at) + ". " + stringResource(
                            R.string.speed_result,
                            last.downMbps.one(),
                            last.upMbps?.one() ?: "—",
                            last.latencyMs?.toString() ?: "—",
                        ),
                    )
                    if (list.all { it.imported }) Info(stringResource(R.string.imported))
                }
            }

        Heading(stringResource(R.string.file_title))
        Info(stringResource(R.string.file_hint))
        SecondButton(stringResource(R.string.export), enabled = tests.isNotEmpty()) {
            saver.launch("tarmoq-posboni-hisobot.json")
        }
        SecondButton(stringResource(R.string.import_file)) {
            opener.launch(arrayOf("application/json", "text/*", "application/octet-stream"))
        }
        vm.fileMessage?.let { (message, count) -> Announce(stringResource(message, count)) }
    }
}
