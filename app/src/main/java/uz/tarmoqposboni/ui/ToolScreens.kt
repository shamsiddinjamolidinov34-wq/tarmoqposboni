package uz.tarmoqposboni.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import uz.tarmoqposboni.R
import uz.tarmoqposboni.core.Finding
import uz.tarmoqposboni.core.NetType
import uz.tarmoqposboni.core.Operator
import uz.tarmoqposboni.core.formatBytes
import uz.tarmoqposboni.core.planStatus
import uz.tarmoqposboni.monitor.Notifications
import uz.tarmoqposboni.monitor.Texts
import uz.tarmoqposboni.net.NetReader
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private fun findingText(finding: Finding): Int = when (finding) {
    Finding.AIRPLANE -> R.string.f_airplane
    Finding.NO_SIM -> R.string.f_no_sim
    Finding.DATA_OFF -> R.string.f_data_off
    Finding.NO_NETWORK -> R.string.f_no_network
    Finding.CAPTIVE_PORTAL -> R.string.f_captive
    Finding.DNS_BROKEN -> R.string.f_dns
    Finding.PRIVATE_DNS -> R.string.f_private_dns
    Finding.VPN -> R.string.f_vpn
    Finding.BALANCE -> R.string.f_balance
    Finding.NO_INTERNET -> R.string.f_no_internet
    Finding.WEAK_SIGNAL -> R.string.f_weak
    Finding.SLOW_2G -> R.string.f_2g
    Finding.ROAMING -> R.string.f_roaming
    Finding.DATA_SAVER -> R.string.f_data_saver
    Finding.ALL_OK -> R.string.f_ok
}

@Composable
fun DiagnosePage(vm: AppViewModel, onBack: () -> Unit, go: (Dest) -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { vm.diagnoseNow() }
    Page(stringResource(R.string.diag_title), onBack) {
        if (vm.diagnosing) {
            Announce(stringResource(R.string.q_checking))
        } else {
            BigButton(stringResource(R.string.diag_again)) { vm.diagnoseNow() }
        }
        val findings = vm.findings
        if (findings != null) {
            findings.forEach { Announce(stringResource(findingText(it))) }
            if (Finding.BALANCE in findings) {
                SecondButton(stringResource(R.string.codes_title)) { go(Dest.CODES) }
            }
            if (Finding.ALL_OK !in findings) {
                SecondButton(stringResource(R.string.internet_settings)) {
                    context.startSafely(Notifications.internetSettings())
                }
            }
        }
    }
}

@Composable
fun ServicesPage(vm: AppViewModel, onBack: () -> Unit) {
    LaunchedEffect(Unit) { vm.checkAllServices() }
    Page(stringResource(R.string.services_title), onBack) {
        if (vm.servicesBusy) {
            Announce(stringResource(R.string.q_checking))
        } else {
            BigButton(stringResource(R.string.check)) { vm.checkAllServices() }
        }
        vm.services?.forEach {
            val ms = it.ms
            Info(
                if (ms != null) {
                    stringResource(R.string.service_ok, it.name, ms)
                } else {
                    stringResource(R.string.service_fail, it.name)
                },
            )
        }
    }
}

@Composable
fun JournalPage(vm: AppViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val outages by vm.outages.collectAsStateWithLifecycle()
    Page(stringResource(R.string.journal_title), onBack) {
        if (outages.isEmpty()) Info(stringResource(R.string.journal_empty))

        val weekStart = startOfDay(6)
        val week = outages.filter { it.startedAt >= weekStart && it.operator != "Wi-Fi" }
        val operator = week.groupingBy { it.operator }.eachCount().maxByOrNull { it.value }?.key
        if (operator != null) {
            val mine = week.filter { it.operator == operator }
            val total = mine.sumOf { it.durationMs?.takeIf { d -> d > 0 } ?: 0L }
            val lines = mine.take(15).joinToString("\n") {
                "• ${formatTime(it.startedAt)} — ${Texts.duration(context, it.durationMs ?: -1L)}"
            }
            val complaint = stringResource(
                R.string.complaint_text,
                operator,
                mine.size,
                Texts.duration(context, total),
                lines,
            )
            val title = stringResource(R.string.complaint_share)
            BigButton(title) {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, complaint)
                context.startSafely(Intent.createChooser(send, title))
            }
        }
        if (outages.size >= 3) {
            val hours = outages
                .groupingBy { Instant.ofEpochMilli(it.startedAt).atZone(ZoneId.systemDefault()).hour }
                .eachCount()
                .entries
                .sortedByDescending { it.value }
                .take(3)
                .joinToString(", ") { "${it.key}:00" }
            Info(stringResource(R.string.busy_hours, hours))
        }
        outages.take(60).forEach { outage ->
            val type = NetType.entries.firstOrNull { it.name == outage.netType }
                ?.let { Texts.netType(context, it) } ?: outage.netType
            val duration = outage.durationMs?.let { Texts.duration(context, it) }
                ?: stringResource(R.string.ongoing)
            val kind = stringResource(if (outage.noNetwork) R.string.q_no_network else R.string.q_no_internet)
            Section {
                Info("${formatTime(outage.startedAt)}, $duration. $kind. ${outage.operator} $type")
            }
        }
    }
}

@Composable
fun TrafficPage(vm: AppViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    var period by rememberSaveable { mutableStateOf(1) }
    var limit by rememberSaveable(settings.dailyLimitMb) {
        mutableStateOf(if (settings.dailyLimitMb > 0) settings.dailyLimitMb.toString() else "")
    }
    var gigabytes by rememberSaveable { mutableStateOf("") }
    var daysLeft by rememberSaveable { mutableStateOf("") }
    LifecycleResumeEffect(period) {
        vm.loadUsage(period)
        onPauseOrDispose { }
    }
    val today = LocalDate.now().toEpochDay()

    Page(stringResource(R.string.traffic_title), onBack) {
        Info(stringResource(R.string.traffic_note))
        val todayBytes = if (settings.trafficDay == today) settings.trafficBytes else 0L
        Info(stringResource(R.string.traffic_today, formatBytes(todayBytes)))

        Section(stringResource(R.string.plan_title)) {
            if (settings.planTotalMb > 0) {
                val plan = planStatus(
                    settings.planTotalMb * (1L shl 20),
                    settings.planUsedBytes,
                    today,
                    settings.planEndDay,
                )
                Info(
                    stringResource(
                        R.string.plan_state,
                        formatBytes(plan.leftBytes),
                        plan.daysLeft,
                        formatBytes(plan.perDayBytes),
                    ),
                )
            }
            NumberField(gigabytes, stringResource(R.string.plan_left_gb)) { gigabytes = it }
            NumberField(daysLeft, stringResource(R.string.plan_days)) { daysLeft = it }
            val gb = gigabytes.replace(',', '.').toDoubleOrNull()
            val days = daysLeft.toIntOrNull()
            SecondButton(stringResource(R.string.save), enabled = gb != null && days != null && days > 0) {
                if (gb != null && days != null) {
                    vm.update {
                        it.copy(
                            planTotalMb = (gb * 1024).toInt(),
                            planUsedBytes = 0,
                            planEndDay = today + days - 1,
                        )
                    }
                }
            }
        }

        Section(stringResource(R.string.limit_title)) {
            NumberField(limit, stringResource(R.string.limit_field)) { limit = it }
            SecondButton(stringResource(R.string.save)) {
                vm.update { it.copy(dailyLimitMb = limit.toIntOrNull() ?: 0, limitWarnedDay = 0) }
            }
        }

        Heading(stringResource(R.string.apps_title))
        if (!vm.usageAccess) {
            Info(stringResource(R.string.usage_needed))
            BigButton(stringResource(R.string.usage_grant)) {
                context.startSafely(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
        } else {
            listOf(1 to R.string.today, 7 to R.string.days_7, 30 to R.string.days_30).forEach { (days, label) ->
                RadioRow(stringResource(label), period == days) { period = days }
            }
            val list = vm.usage
            when {
                list == null -> Info(stringResource(R.string.q_checking))
                list.isEmpty() -> Info(stringResource(R.string.no_data))
                else -> {
                    Info(stringResource(R.string.apps_hint))
                    list.sortedByDescending { it.bytes }.take(20).forEach { item ->
                        LinkRow(item.label, formatBytes(item.bytes)) {
                            item.packageName?.let { context.startSafely(appDetails(it)) }
                        }
                    }
                }
            }
        }
    }
}

private val CODES: List<Pair<Operator, List<Pair<Int, String>>>> = listOf(
    Operator.UCELL to listOf(
        R.string.code_balance to "*100#",
        R.string.code_internet to "*107#",
        R.string.code_support to "8123",
    ),
    Operator.BEELINE to listOf(
        R.string.code_balance to "*102#",
        R.string.code_internet to "*103#",
        R.string.code_minutes to "*106#",
        R.string.code_sms to "*105#",
        R.string.code_menu to "*111#",
        R.string.code_tariff to "*110*05#",
        R.string.code_support to "0611",
    ),
    Operator.UZMOBILE to listOf(
        R.string.code_packages to "*100*2#",
        R.string.code_limit to "*107#",
        R.string.code_menu to "*111#",
        R.string.code_balance_unofficial to "*100#",
        R.string.code_support_unofficial to "1099",
    ),
    Operator.MOBIUZ to listOf(
        R.string.code_balance to "*100#",
        R.string.code_internet to "*102#",
        R.string.code_minutes to "*103#",
        R.string.code_menu to "*111#",
    ),
)

@Composable
fun CodesPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val mine = remember { NetReader(context).sims().firstOrNull { it.isData }?.name }
    Page(stringResource(R.string.codes_title), onBack) {
        Info(stringResource(R.string.codes_hint))
        CODES.sortedByDescending { it.first.title == mine }.forEach { (operator, codes) ->
            Heading(operator.title)
            codes.forEach { (label, code) ->
                SecondButton("${stringResource(label)}: $code") {
                    context.startSafely(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(code))))
                }
            }
        }
    }
}
