package uz.tarmoqposboni.net

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import uz.tarmoqposboni.core.Facts
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

fun httpClient(timeoutSec: Long): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(timeoutSec, TimeUnit.SECONDS)
    .readTimeout(timeoutSec, TimeUnit.SECONDS)
    .writeTimeout(timeoutSec, TimeUnit.SECONDS)
    .callTimeout(timeoutSec, TimeUnit.SECONDS)
    .followRedirects(false)
    .retryOnConnectionFailure(false)
    .build()

/** generate_204 manziliga yengil HTTPS so'rov. */
class Prober {
    private val urls = listOf(
        "https://connectivitycheck.gstatic.com/generate_204",
        "https://cp.cloudflare.com/generate_204",
        "https://www.google.com/generate_204",
    )

    @Volatile
    private var index = 0

    @Volatile
    private var client = httpClient(4)

    /** Javob vaqti (ms) yoki javob bo'lmasa null. Xatodan keyin boshqa manzil sinaladi. */
    suspend fun probe(): Int? = withContext(Dispatchers.IO) {
        val start = SystemClock.elapsedRealtime()
        val ok = runCatching {
            client.newCall(Request.Builder().url(urls[index]).build()).execute().use { it.code == 204 }
        }.getOrDefault(false)
        if (ok) {
            (SystemClock.elapsedRealtime() - start).toInt()
        } else {
            index = (index + 1) % urls.size
            null
        }
    }

    /** Eski ulanishlarni tashlab, yangidan ochish. */
    suspend fun reset() = withContext(Dispatchers.IO) {
        runCatching { client.connectionPool.evictAll() }
        client = httpClient(4)
    }
}

data class ServiceResult(val name: String, val ms: Int?)

private val SERVICES = listOf(
    "Telegram" to "https://api.telegram.org",
    "YouTube" to "https://www.youtube.com/generate_204",
    "Instagram" to "https://www.instagram.com",
    "WhatsApp" to "https://web.whatsapp.com",
    "Facebook" to "https://www.facebook.com",
    "Google" to "https://www.google.com/generate_204",
    "my.gov.uz" to "https://my.gov.uz",
    "kun.uz" to "https://kun.uz",
)

/** Mashhur xizmatlar ochilyaptimi: har qanday HTTP javob "ochiladi" deb hisoblanadi. */
suspend fun checkServices(): List<ServiceResult> = coroutineScope {
    val client = httpClient(8)
    SERVICES.map { (name, url) ->
        async(Dispatchers.IO) {
            val start = SystemClock.elapsedRealtime()
            val ok = runCatching {
                client.newCall(Request.Builder().url(url).head().build()).execute().close()
            }.isSuccess
            ServiceResult(name, if (ok) (SystemClock.elapsedRealtime() - start).toInt() else null)
        }
    }.awaitAll()
}

/** TCP ulanish vaqti (taxminiy RTT), DNS vaqtisiz. */
suspend fun tcpConnectMs(host: String, port: Int = 443): Int? = withContext(Dispatchers.IO) {
    runCatching {
        val address = InetSocketAddress(InetAddress.getByName(host), port)
        val start = SystemClock.elapsedRealtime()
        Socket().use { it.connect(address, 4000) }
        (SystemClock.elapsedRealtime() - start).toInt()
    }.getOrNull()
}

val LOCAL_HOSTS = listOf("my.gov.uz", "lex.uz", "uzinfocom.uz")
val WORLD_HOSTS = listOf("www.wikipedia.org", "github.com", "www.debian.org")

suspend fun medianConnectMs(hosts: List<String>): Int? {
    val times = hosts.mapNotNull { tcpConnectMs(it) }.sorted()
    return times.getOrNull(times.size / 2)
}

/** "Muammoni aniqlash" uchun faktlarni yig'adi. */
suspend fun collectFacts(reader: NetReader, prober: Prober): Facts {
    val snapshot = reader.snapshot()
    val online = snapshot.hasNetwork
    val ipOk = online && (tcpConnectMs("1.1.1.1") != null || tcpConnectMs("8.8.8.8") != null)
    val dnsOk = online && withContext(Dispatchers.IO) {
        runCatching { InetAddress.getByName("www.google.com") }.isSuccess
    }
    val httpsOk = online && (prober.probe() != null || prober.probe() != null)
    return Facts(
        airplaneMode = reader.airplaneMode(),
        hasSim = reader.sims().isNotEmpty(),
        mobileDataOn = reader.mobileDataOn(),
        onWifi = snapshot.wifi,
        hasNetwork = online,
        captivePortal = snapshot.captivePortal,
        ipOk = ipOk,
        dnsOk = dnsOk,
        httpsOk = httpsOk,
        signal = snapshot.signal,
        netType = snapshot.netType,
        roaming = !snapshot.wifi && reader.roaming(),
        privateDnsStrict = reader.strictPrivateDns(),
        otherVpn = reader.otherVpn(),
        dataSaver = reader.dataSaver(),
    )
}
