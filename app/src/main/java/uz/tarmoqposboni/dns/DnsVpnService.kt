package uz.tarmoqposboni.dns

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import uz.tarmoqposboni.R
import uz.tarmoqposboni.app
import uz.tarmoqposboni.core.BlockList
import uz.tarmoqposboni.core.DnsCache
import uz.tarmoqposboni.core.DnsMessage
import uz.tarmoqposboni.core.UdpPacket
import uz.tarmoqposboni.core.buildTcpReset
import uz.tarmoqposboni.core.buildUdp
import uz.tarmoqposboni.core.parseTcpSyn
import uz.tarmoqposboni.core.parseUdp
import uz.tarmoqposboni.data.AppLocale
import uz.tarmoqposboni.data.DnsChoice
import uz.tarmoqposboni.monitor.Notifications
import uz.tarmoqposboni.net.NetReader
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Lokal DNS tunnel: faqat virtual DNS manziliga yuborilgan so'rovlar tunneldan o'tadi,
 * qolgan trafik to'g'ridan-to'g'ri ketadi. Tashqi VPN server yo'q.
 */
class DnsVpnService : VpnService() {
    companion object {
        private const val ACTION_STOP = "uz.tarmoqposboni.DNS_STOP"
        private const val ADDRESS = "10.111.222.1"
        private const val SERVER = "10.111.222.2"

        @Volatile
        var running = false
            private set

        val queries = MutableStateFlow(0L)
        val blocked = MutableStateFlow(0L)

        @Volatile
        private var resolver: Resolver? = null
        private val cache = DnsCache()

        fun start(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, DnsVpnService::class.java))

        fun stop(context: Context) {
            if (running) context.startService(Intent(context, DnsVpnService::class.java).setAction(ACTION_STOP))
        }

        fun resetConnections() {
            resolver?.reset()
            cache.clear()
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pool = Dispatchers.IO.limitedParallelism(16)
    private val lock = Mutex()
    private var tunnel: ParcelFileDescriptor? = null
    private var readJob: Job? = null

    @Volatile
    private var blockList: BlockList? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            resetConnections()
        }
    }

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
        getSystemService(ConnectivityManager::class.java).registerNetworkCallback(
            NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
            networkCallback,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            close()
            scope.launch {
                app.prefs.update { it.copy(dns = DnsChoice.OPERATOR, blockAds = false) }
                stopSelf()
            }
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this,
            Notifications.VPN_ID,
            notification(),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED else 0,
        )
        scope.launch { restart() }
        return START_STICKY
    }

    private suspend fun restart() = lock.withLock {
        val settings = app.prefs.current()
        close()
        if (settings.dns == DnsChoice.OPERATOR && !settings.blockAds) {
            stopSelf()
            return@withLock
        }
        blockList = if (settings.blockAds) {
            BlockList(BlockList.DEFAULT + BlockList.parse(settings.customBlock))
        } else {
            null
        }
        val reader = NetReader(this)
        resolver = if (settings.dns == DnsChoice.OPERATOR) {
            UdpResolver({ reader.operatorDnsServers() }) { protect(it) }
        } else {
            dohFor(settings.dns)
        }
        cache.clear()
        val fd = establish()
        if (fd == null) {
            stopSelf()
            return@withLock
        }
        tunnel = fd
        running = true
        readJob = scope.launch { readLoop(fd) }
    }

    private fun establish(): ParcelFileDescriptor? = runCatching {
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .addAddress(ADDRESS, 32)
            .addDnsServer(SERVER)
            .addRoute(SERVER, 32)
            .setMtu(4096)
            // Ikkala protokol oilasiga ruxsat: aks holda IPv6 trafik bloklanib qoladi.
            .allowFamily(OsConstants.AF_INET)
            .allowFamily(OsConstants.AF_INET6)
            .allowBypass()
            .setConfigureIntent(Notifications.openApp(this))
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false)
        builder.establish()
    }.getOrNull()

    private suspend fun readLoop(fd: ParcelFileDescriptor) {
        val input = FileInputStream(fd.fileDescriptor)
        val output = FileOutputStream(fd.fileDescriptor)
        val buffer = ByteArray(32767)
        val poll = StructPollfd()
        poll.fd = fd.fileDescriptor
        poll.events = OsConstants.POLLIN.toShort()
        try {
            while (currentCoroutineContext().isActive) {
                poll.revents = 0
                if (Os.poll(arrayOf(poll), 1000) <= 0) continue
                val length = input.read(buffer)
                if (length <= 0) continue
                val udp = parseUdp(buffer, length)
                if (udp != null && udp.dstPort == 53) {
                    scope.launch(pool) { answer(udp, output) }
                } else {
                    parseTcpSyn(buffer, length)?.let { write(output, buildTcpReset(it)) }
                }
            }
        } catch (e: Exception) {
            // Tunnel yopildi.
        }
    }

    private fun answer(packet: UdpPacket, output: FileOutputStream) {
        val question = DnsMessage.question(packet.payload) ?: return
        val response = if (blockList?.matches(question.name) == true) {
            blocked.update { it + 1 }
            DnsMessage.emptyResponse(packet.payload, question, 3)
        } else {
            cache.get(question)
                ?: resolver?.resolve(packet.payload)?.also { cache.put(question, it) }
                ?: DnsMessage.emptyResponse(packet.payload, question, 2)
        }
        queries.update { it + 1 }
        write(output, buildUdp(packet.dstIp, packet.srcIp, packet.dstPort, packet.srcPort, response))
    }

    private fun write(output: FileOutputStream, data: ByteArray) {
        synchronized(output) { runCatching { output.write(data) } }
    }

    private fun notification(): Notification {
        val stop = PendingIntent.getService(
            this, 3, Intent(this, DnsVpnService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, Notifications.STATUS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(getString(R.string.dns_on_title))
            .setContentText(getString(R.string.dns_on_text))
            .setOngoing(true)
            .setContentIntent(Notifications.openApp(this))
            .addAction(0, getString(R.string.stop), stop)
            .build()
    }

    private fun close() {
        running = false
        readJob?.cancel()
        readJob = null
        runCatching { tunnel?.close() }
        tunnel = null
    }

    /** Boshqa VPN yoqilganda tizim chaqiradi. */
    override fun onRevoke() {
        close()
        scope.launch {
            app.prefs.update { it.copy(dns = DnsChoice.OPERATOR, blockAds = false) }
            stopSelf()
        }
    }

    override fun onDestroy() {
        close()
        scope.cancel()
        runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback) }
        super.onDestroy()
    }
}
