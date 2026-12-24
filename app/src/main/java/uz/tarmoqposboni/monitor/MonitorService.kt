package uz.tarmoqposboni.monitor

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TrafficStats
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import android.util.Log
import android.view.accessibility.AccessibilityManager
import androidx.annotation.RequiresApi
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import uz.tarmoqposboni.R
import uz.tarmoqposboni.app
import uz.tarmoqposboni.core.OutageAction
import uz.tarmoqposboni.core.OutageDetector
import uz.tarmoqposboni.core.ProbeWindow
import uz.tarmoqposboni.core.Quality
import uz.tarmoqposboni.core.QualitySmoother
import uz.tarmoqposboni.core.counterDelta
import uz.tarmoqposboni.core.qualityOf
import uz.tarmoqposboni.data.AppLocale
import uz.tarmoqposboni.data.AppSettings
import uz.tarmoqposboni.data.Outage
import uz.tarmoqposboni.dns.DnsVpnService
import uz.tarmoqposboni.net.NetReader
import uz.tarmoqposboni.net.NetSnapshot
import uz.tarmoqposboni.net.Prober
import uz.tarmoqposboni.widget.StatusWidget
import java.time.LocalDate

/** Fon kuzatuvi: tekshirish, uzilishni aniqlash, tiklash, jurnal va trafik hisobi. */
class MonitorService : Service() {
    companion object {
        const val ACTION_STOP = "uz.tarmoqposboni.STOP"

        fun start(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, MonitorService::class.java))

        fun stop(context: Context) {
            context.stopService(Intent(context, MonitorService::class.java))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val detector = OutageDetector()
    private val window = ProbeWindow()
    private val smoother = QualitySmoother()
    private val prober = Prober()
    private lateinit var reader: NetReader
    private lateinit var announcer: Announcer
    private var loop: Job? = null

    @Volatile
    private var screenOn = true
    private var openOutageId: Long? = null
    private var outageOnCellular = false
    private var outageOperator = ""
    private var pendingMs = 0L
    private var lastTick = 0L
    private var lastFlush = 0L
    private var lastText = ""
    private var lastWasWifi: Boolean? = null
    private var telephonyCallback: Any? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            screenOn = intent.action == Intent.ACTION_SCREEN_ON
            if (screenOn) wake.trySend(Unit)
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            wake.trySend(Unit)
        }

        override fun onLost(network: Network) {
            // Wi-Fi dan mobilga o'tishda qisqa uzilish hisoblanmasligi uchun.
            scope.launch {
                delay(1_500)
                wake.trySend(Unit)
            }
        }
    }

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
        reader = NetReader(this)
        announcer = Announcer(this)
        screenOn = getSystemService(PowerManager::class.java).isInteractive
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(this, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        getSystemService(ConnectivityManager::class.java).registerNetworkCallback(
            NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
            networkCallback,
        )
        if (Build.VERSION.SDK_INT >= 31) registerDisplayInfo()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(
            this,
            Notifications.STATUS_ID,
            Notifications.status(this, lastText.ifEmpty { getString(R.string.q_checking) }),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        if (intent?.action == ACTION_STOP) {
            scope.launch {
                app.prefs.update { it.copy(monitoring = false) }
                stopSelf()
            }
            return START_NOT_STICKY
        }
        if (loop?.isActive != true) loop = scope.launch { monitorLoop() }
        wake.trySend(Unit)
        return START_STICKY
    }

    private suspend fun monitorLoop() {
        app.dao.closeDangling()
        lastTick = SystemClock.elapsedRealtime()
        lastFlush = lastTick
        while (scope.isActive) {
            try {
                tick()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Posbon", "tekshiruvda xato", e)
            }
            withTimeoutOrNull(detector.nextDelayMs(screenOn)) { wake.receive() }
        }
    }

    private suspend fun tick() {
        val net = reader.snapshot()
        if (lastWasWifi != null && lastWasWifi != net.wifi) window.clear()
        lastWasWifi = net.wifi
        val settings = app.prefs.current()
        val userDisconnected = !net.hasNetwork && (reader.airplaneMode() || !reader.mobileDataOn())
        if (userDisconnected) {
            if (detector.inOutage) finishOutage(System.currentTimeMillis() - detector.outageStart)
            detector.reset()
            window.clear()
        } else {
            detector.beforeProbe()?.let { recover(it.attempt) }
            if (!net.hasNetwork) handle(detector.onNetworkLost(System.currentTimeMillis()), net, settings)
            val latency = if (net.hasNetwork) prober.probe() else null
            val actions = detector.onProbe(latency != null, System.currentTimeMillis())
            if (actions.any { it is OutageAction.Ended }) window.clear()
            window.add(latency)
            handle(actions, net, settings)
        }
        account(net)
        publish(net, settings)
    }

    private suspend fun handle(actions: List<OutageAction>, net: NetSnapshot, settings: AppSettings) {
        for (action in actions) {
            when (action) {
                is OutageAction.Started -> {
                    outageOnCellular = !net.wifi
                    outageOperator = net.operatorName
                    openOutageId = app.dao.insert(
                        Outage(
                            startedAt = action.atMs,
                            durationMs = null,
                            operator = if (net.wifi) "Wi-Fi" else net.operatorName,
                            netType = net.netType.name,
                            noNetwork = action.noNetwork,
                        ),
                    )
                    recover(0)
                }
                is OutageAction.Recover -> recover(action.attempt)
                OutageAction.Alert -> {
                    Notifications.outage(this)
                    announcer.alert(settings.sound, settings.vibrate)
                    val talkBack = getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled
                    if (settings.voice && !talkBack) announcer.speak(getString(R.string.alert_voice))
                }
                is OutageAction.Ended -> {
                    finishOutage(action.durationMs)
                    Notifications.cancel(this, Notifications.ALERT_ID)
                }
            }
        }
    }

    private suspend fun finishOutage(durationMs: Long) {
        val id = openOutageId ?: return
        openOutageId = null
        app.dao.closeOutage(id, durationMs)
        if (outageOnCellular && outageOperator.isNotEmpty()) {
            app.dao.addStats(LocalDate.now().toEpochDay(), outageOperator, 0, durationMs / 1000, 1)
        }
    }

    /** Tizimdan tarmoqni qayta tekshirishni so'rash va o'z ulanishlarini qayta ochish. */
    private suspend fun recover(attempt: Int) {
        val cm = getSystemService(ConnectivityManager::class.java)
        reader.physicalNetworks().forEach { runCatching { cm.reportNetworkConnectivity(it.first, false) } }
        prober.reset()
        if (attempt <= 1) DnsVpnService.resetConnections()
    }

    private suspend fun account(net: NetSnapshot) {
        val now = SystemClock.elapsedRealtime()
        if (!net.wifi && net.operatorName.isNotEmpty() && (net.hasNetwork || detector.inOutage)) {
            pendingMs += (now - lastTick).coerceIn(0L, 120_000L)
        }
        lastTick = now
        if (now - lastFlush < 60_000) return
        lastFlush = now

        val today = LocalDate.now().toEpochDay()
        val seconds = pendingMs / 1000
        if (seconds > 0 && net.operatorName.isNotEmpty()) {
            app.dao.addStats(today, net.operatorName, seconds, 0, 0)
            pendingMs -= seconds * 1000
        }

        val rx = TrafficStats.getMobileRxBytes()
        val tx = TrafficStats.getMobileTxBytes()
        if (rx < 0 || tx < 0) return
        var warnLimit = 0
        app.prefs.update { s ->
            val delta = counterDelta(s.lastCounter, rx + tx)
            val todayBytes = (if (s.trafficDay == today) s.trafficBytes else 0L) + delta
            val warn = s.dailyLimitMb > 0 && todayBytes >= s.dailyLimitMb * (1L shl 20) && s.limitWarnedDay != today
            if (warn) warnLimit = s.dailyLimitMb
            s.copy(
                trafficDay = today,
                trafficBytes = todayBytes,
                lastCounter = rx + tx,
                planUsedBytes = if (s.planTotalMb > 0) s.planUsedBytes + delta else s.planUsedBytes,
                limitWarnedDay = if (warn) today else s.limitWarnedDay,
            )
        }
        if (warnLimit > 0) Notifications.traffic(this, getString(R.string.limit_reached, warnLimit))
    }

    private fun publish(net: NetSnapshot, settings: AppSettings) {
        val stats = window.stats()
        val quality = smoother.next(qualityOf(detector.state, net.hasNetwork, stats, net.signal))
        val previous = MonitorState.status.value.quality
        val status = Status(true, quality, net, stats, if (detector.inOutage) detector.outageStart else null)
        MonitorState.status.value = status
        val text = Texts.short(this, status)
        if (text != lastText) {
            lastText = text
            getSystemService(NotificationManager::class.java)
                .notify(Notifications.STATUS_ID, Notifications.status(this, text))
            StatusWidget.refresh(this)
        }
        // Ovozli e'lon faqat holat o'zgarganda.
        if (settings.voice && quality != previous && previous != Quality.CHECKING && quality != Quality.CHECKING) {
            announcer.speak(Texts.headline(this, quality, net))
        }
    }

    @RequiresApi(31)
    private class DisplayCallback(private val onChange: () -> Unit) :
        TelephonyCallback(), TelephonyCallback.DisplayInfoListener {
        override fun onDisplayInfoChanged(telephonyDisplayInfo: TelephonyDisplayInfo) {
            val type = telephonyDisplayInfo.overrideNetworkType
            NetReader.nrNsa = type == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA ||
                type == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED
            onChange()
        }
    }

    @RequiresApi(31)
    private fun registerDisplayInfo() {
        val callback = DisplayCallback { wake.trySend(Unit) }
        runCatching {
            getSystemService(TelephonyManager::class.java).registerTelephonyCallback(mainExecutor, callback)
            telephonyCallback = callback
        }
    }

    @RequiresApi(31)
    private fun unregisterDisplayInfo() {
        val callback = telephonyCallback as? TelephonyCallback ?: return
        runCatching { getSystemService(TelephonyManager::class.java).unregisterTelephonyCallback(callback) }
    }

    override fun onDestroy() {
        scope.cancel()
        runCatching { unregisterReceiver(screenReceiver) }
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback) }
        if (Build.VERSION.SDK_INT >= 31) unregisterDisplayInfo()
        announcer.shutdown()
        MonitorState.status.value = Status()
        StatusWidget.refresh(this)
        super.onDestroy()
    }
}
