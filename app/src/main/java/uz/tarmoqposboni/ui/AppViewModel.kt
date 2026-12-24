package uz.tarmoqposboni.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uz.tarmoqposboni.R
import uz.tarmoqposboni.app
import uz.tarmoqposboni.core.Finding
import uz.tarmoqposboni.core.LinkState
import uz.tarmoqposboni.core.ProbeWindow
import uz.tarmoqposboni.core.diagnose
import uz.tarmoqposboni.core.guideBeep
import uz.tarmoqposboni.core.qualityOf
import uz.tarmoqposboni.data.AppLocale
import uz.tarmoqposboni.data.AppSettings
import uz.tarmoqposboni.data.DnsChoice
import uz.tarmoqposboni.data.Reading
import uz.tarmoqposboni.data.ReportCodec
import uz.tarmoqposboni.data.TestResult
import uz.tarmoqposboni.dns.DnsTestResult
import uz.tarmoqposboni.dns.DnsVpnService
import uz.tarmoqposboni.dns.testDns
import uz.tarmoqposboni.monitor.MonitorService
import uz.tarmoqposboni.monitor.MonitorState
import uz.tarmoqposboni.monitor.Status
import uz.tarmoqposboni.net.LOCAL_HOSTS
import uz.tarmoqposboni.net.Ndt7
import uz.tarmoqposboni.net.NetReader
import uz.tarmoqposboni.net.Prober
import uz.tarmoqposboni.net.ServiceResult
import uz.tarmoqposboni.net.WORLD_HOSTS
import uz.tarmoqposboni.net.checkServices
import uz.tarmoqposboni.net.cloudflareDownUrl
import uz.tarmoqposboni.net.collectFacts
import uz.tarmoqposboni.net.limitedDownload
import uz.tarmoqposboni.net.medianConnectMs
import uz.tarmoqposboni.places.playBeep
import uz.tarmoqposboni.traffic.AppUsage
import uz.tarmoqposboni.traffic.hasUsageAccess
import uz.tarmoqposboni.traffic.mobileUsage
import java.net.InetAddress
import java.time.LocalDate

private const val MB = 1L shl 20

/** M-Lab integratsiyalar uchun kuniga 4 tadan ko'p test tavsiya etmaydi. */
private const val MLAB_PER_DAY = 4

enum class SpeedPhase(@StringRes val label: Int) {
    LOCATE(R.string.phase_locate),
    LATENCY(R.string.phase_latency),
    DOWNLOAD(R.string.phase_download),
    UPLOAD(R.string.phase_upload),
}

enum class SpeedError(@StringRes val label: Int) {
    WIFI(R.string.speed_err_wifi),
    LIMIT(R.string.speed_err_limit),
    CAP(R.string.speed_err_cap),
    SERVER(R.string.speed_err_server),
    FAILED(R.string.speed_err_failed),
}

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val context: Context = application
    private val dao = application.app.dao
    private val prefs = application.app.prefs
    private val reader = NetReader(application)

    val settings = prefs.flow.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val outages = dao.outages().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val readings = dao.readings().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val tests = dao.tests().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val dayStats = dao.dayStats(LocalDate.now().toEpochDay() - 6)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val live = MonitorState.status

    /** Kuzatuv o'chiq paytdagi bir martalik tekshiruv natijasi. */
    var oneOff by mutableStateOf<Status?>(null)
        private set
    var checking by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch {
            if (prefs.current().monitoring) runCatching { MonitorService.start(context) } else oneOffCheck()
        }
    }

    fun update(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch { prefs.update(transform) }
    }

    // ---- Holat ----

    fun check() {
        if (settings.value.monitoring) runCatching { MonitorService.start(context) } else oneOffCheck()
    }

    private fun oneOffCheck() {
        if (checking) return
        checking = true
        viewModelScope.launch {
            try {
                val prober = Prober()
                val window = ProbeWindow()
                repeat(4) { window.add(prober.probe()) }
                val net = reader.snapshot()
                val stats = window.stats()
                val state = if (stats.lossPercent >= 100) LinkState.NO_INTERNET else LinkState.ONLINE
                oneOff = Status(
                    quality = qualityOf(state, net.hasNetwork, stats, net.signal),
                    net = net,
                    stats = stats,
                )
            } finally {
                checking = false
            }
        }
    }

    fun setMonitoring(on: Boolean) {
        viewModelScope.launch {
            prefs.update { it.copy(monitoring = on) }
            if (on) {
                runCatching { MonitorService.start(context) }
            } else {
                MonitorService.stop(context)
                oneOffCheck()
            }
        }
    }

    fun restartServices() {
        if (settings.value.monitoring) {
            MonitorService.stop(context)
            runCatching { MonitorService.start(context) }
        }
    }

    // ---- Joylar ----

    var measuring by mutableStateOf<String?>(null)
        private set
    var secondsLeft by mutableStateOf(0)
        private set
    var searching by mutableStateOf(false)
        private set
    var searchDbm by mutableStateOf<Int?>(null)
        private set
    var searchWifi by mutableStateOf(false)
        private set
    private var searchJob: Job? = null

    fun measure(place: String, speed: Boolean) {
        if (measuring != null) return
        measuring = place
        secondsLeft = 30
        viewModelScope.launch {
            try {
                val prober = Prober()
                val window = ProbeWindow(30)
                val signals = ArrayList<Int>()
                var wifi = false
                for (left in 30 downTo 1) {
                    secondsLeft = left
                    val net = reader.snapshot()
                    wifi = net.wifi
                    val now = if (net.wifi) net.wifiRssi else net.rsrp
                    if (now != null) signals.add(now)
                    if (left % 3 == 0) window.add(prober.probe())
                    delay(1000)
                }
                var down: Double? = null
                if (speed && allowedBytes(prefs.current()) >= 2 * MB) {
                    val transfer = limitedDownload(cloudflareDownUrl(2 * MB), 2 * MB)
                    if (transfer != null) {
                        down = transfer.mbps
                        countBytes(transfer.bytes)
                    }
                }
                dao.insert(
                    Reading(
                        place = place,
                        at = System.currentTimeMillis(),
                        dbm = if (signals.isEmpty()) null else signals.average().toInt(),
                        latencyMs = window.stats().avgMs,
                        downMbps = down,
                        wifi = wifi,
                    ),
                )
            } finally {
                measuring = null
            }
        }
    }

    fun setSearching(on: Boolean) {
        searchJob?.cancel()
        searchJob = null
        searching = on
        if (!on) return
        searchJob = viewModelScope.launch {
            while (isActive) {
                val net = reader.snapshot()
                searchWifi = net.wifi
                val dbm = if (net.wifi) net.wifiRssi else net.rsrp
                searchDbm = dbm
                if (dbm != null) {
                    val beep = guideBeep(dbm, net.wifi)
                    withContext(Dispatchers.Default) { playBeep(beep) }
                    delay(beep.intervalMs)
                } else {
                    delay(1000)
                }
            }
        }
    }

    fun deletePlace(place: String) {
        viewModelScope.launch { dao.deletePlace(place) }
    }

    // ---- Operatorlar ----

    var speedPhase by mutableStateOf<SpeedPhase?>(null)
        private set
    var speedError by mutableStateOf<SpeedError?>(null)
        private set
    var lastTest by mutableStateOf<TestResult?>(null)
        private set
    var routes by mutableStateOf<Pair<Int?, Int?>?>(null)
        private set
    var routesBusy by mutableStateOf(false)
        private set
    var localMbps by mutableStateOf<Double?>(null)
        private set
    var localError by mutableStateOf<Int?>(null)
        private set
    var localBusy by mutableStateOf(false)
        private set
    var fileMessage by mutableStateOf<Pair<Int, Int>?>(null)
        private set

    private fun fresh(s: AppSettings): AppSettings {
        val today = LocalDate.now().toEpochDay()
        return if (s.testDay == today) s else s.copy(testDay = today, testBytes = 0, mlabCount = 0)
    }

    private fun allowedBytes(s: AppSettings): Long = s.testCapMb * MB - fresh(s).testBytes

    private suspend fun countBytes(bytes: Long) {
        prefs.update {
            val f = fresh(it)
            f.copy(testBytes = f.testBytes + bytes)
        }
    }

    fun speedTest() {
        if (speedPhase != null) return
        speedError = null
        lastTest = null
        speedPhase = SpeedPhase.LOCATE
        viewModelScope.launch {
            try {
                speedError = runSpeedTest()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                speedError = SpeedError.FAILED
            } finally {
                speedPhase = null
            }
        }
    }

    private suspend fun runSpeedTest(): SpeedError? {
        val current = fresh(prefs.current())
        val net = reader.snapshot()
        if (net.wifi) return SpeedError.WIFI
        if (current.mlabCount >= MLAB_PER_DAY) return SpeedError.LIMIT
        val allowed = allowedBytes(current)
        if (allowed < 5 * MB) return SpeedError.CAP
        val server = Ndt7.locate() ?: return SpeedError.SERVER

        speedPhase = SpeedPhase.LATENCY
        val prober = Prober()
        val window = ProbeWindow()
        repeat(6) { window.add(prober.probe()) }

        speedPhase = SpeedPhase.DOWNLOAD
        prefs.update {
            val f = fresh(it)
            f.copy(mlabCount = f.mlabCount + 1)
        }
        val down = Ndt7.download(server.download, minOf(60 * MB, allowed * 3 / 4)) ?: return SpeedError.FAILED
        countBytes(down.bytes)

        speedPhase = SpeedPhase.UPLOAD
        val up = Ndt7.upload(server.upload, minOf(20 * MB, allowed / 4))
        if (up != null) countBytes(up.bytes)

        val operator = net.operatorName.ifBlank { reader.sims().firstOrNull { it.isData }?.name.orEmpty() }
        val week = dao.dayStats(LocalDate.now().toEpochDay() - 6).first().filter { it.operator == operator }
        val stats = window.stats()
        val result = TestResult(
            operator = operator,
            at = System.currentTimeMillis(),
            downMbps = down.mbps,
            upMbps = up?.mbps,
            latencyMs = stats.avgMs,
            jitterMs = stats.jitterMs,
            dbm = net.rsrp,
            netType = net.netType.name,
            monitoredSec = week.sumOf { it.monitoredSec },
            outageSec = week.sumOf { it.outageSec },
            outages = week.sumOf { it.outages },
        )
        dao.insert(result)
        lastTest = result
        return null
    }

    fun compareRoutes() {
        if (routesBusy) return
        routesBusy = true
        viewModelScope.launch {
            try {
                routes = medianConnectMs(LOCAL_HOSTS) to medianConnectMs(WORLD_HOSTS)
            } finally {
                routesBusy = false
            }
        }
    }

    fun localTest(url: String) {
        if (localBusy) return
        localBusy = true
        localMbps = null
        localError = null
        viewModelScope.launch {
            try {
                prefs.update { it.copy(localTestUrl = url) }
                val allowed = allowedBytes(prefs.current())
                if (allowed < MB) {
                    localError = R.string.speed_err_cap
                } else {
                    val transfer = runCatching { limitedDownload(url, minOf(10 * MB, allowed)) }.getOrNull()
                    if (transfer == null) {
                        localError = R.string.speed_err_failed
                    } else {
                        countBytes(transfer.bytes)
                        localMbps = transfer.mbps
                    }
                }
            } finally {
                localBusy = false
            }
        }
    }

    fun exportTo(uri: Uri) {
        viewModelScope.launch {
            val ok = runCatching {
                val text = ReportCodec.encode(dao.tests().first())
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) }
                }
            }.isSuccess
            fileMessage = (if (ok) R.string.export_ok else R.string.export_fail) to 0
        }
    }

    fun importFrom(uri: Uri) {
        viewModelScope.launch {
            val count = runCatching {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
                }
                val list = ReportCodec.decode(text)
                list.forEach { dao.insert(it) }
                list.size
            }.getOrNull()
            fileMessage = if (count == null) R.string.import_fail to 0 else R.string.import_ok to count
        }
    }

    // ---- Vositalar ----

    var findings by mutableStateOf<List<Finding>?>(null)
        private set
    var diagnosing by mutableStateOf(false)
        private set
    var services by mutableStateOf<List<ServiceResult>?>(null)
        private set
    var servicesBusy by mutableStateOf(false)
        private set
    var usage by mutableStateOf<List<AppUsage>?>(null)
        private set
    var usageAccess by mutableStateOf(false)
        private set

    fun diagnoseNow() {
        if (diagnosing) return
        diagnosing = true
        findings = null
        viewModelScope.launch {
            try {
                findings = diagnose(collectFacts(reader, Prober()))
            } finally {
                diagnosing = false
            }
        }
    }

    fun checkAllServices() {
        if (servicesBusy) return
        servicesBusy = true
        services = null
        viewModelScope.launch {
            try {
                services = checkServices()
            } finally {
                servicesBusy = false
            }
        }
    }

    fun loadUsage(days: Int) {
        usageAccess = hasUsageAccess(context)
        if (!usageAccess) return
        usage = null
        val since = startOfDay(days - 1L)
        viewModelScope.launch {
            usage = withContext(Dispatchers.IO) {
                runCatching { mobileUsage(AppLocale.wrap(context), since) }.getOrDefault(emptyList())
            }
        }
    }

    // ---- DNS ----

    var dnsResults by mutableStateOf<List<DnsTestResult>?>(null)
        private set
    var dnsBusy by mutableStateOf(false)
        private set
    var tunnelOk by mutableStateOf<Boolean?>(null)
        private set

    fun testDnsServers() {
        if (dnsBusy) return
        dnsBusy = true
        dnsResults = null
        viewModelScope.launch {
            try {
                dnsResults = testDns(reader.operatorDnsServers())
            } finally {
                dnsBusy = false
            }
        }
    }

    fun applyDns(choice: DnsChoice, blockAds: Boolean) {
        viewModelScope.launch {
            tunnelOk = null
            prefs.update { it.copy(dns = choice, blockAds = blockAds) }
            if (choice == DnsChoice.OPERATOR && !blockAds) {
                DnsVpnService.stop(context)
            } else {
                runCatching { DnsVpnService.start(context) }
                verifyTunnel()
            }
        }
    }

    fun saveBlockList(text: String) {
        viewModelScope.launch {
            prefs.update { it.copy(customBlock = text) }
            if (prefs.current().blockAds) runCatching { DnsVpnService.start(context) }
        }
    }

    /** Yangi nom so'rab, so'rov haqiqatan tunneldan o'tganini tekshiradi. */
    private suspend fun verifyTunnel() {
        delay(2000)
        val before = DnsVpnService.queries.value
        withContext(Dispatchers.IO) {
            runCatching { InetAddress.getByName("t${System.currentTimeMillis()}.example.com") }
        }
        delay(500)
        tunnelOk = DnsVpnService.running && DnsVpnService.queries.value > before
    }
}
