package uz.tarmoqposboni.dns

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import uz.tarmoqposboni.core.DnsMessage
import uz.tarmoqposboni.data.DnsChoice
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.TimeUnit

fun interface Resolver {
    fun resolve(query: ByteArray): ByteArray?
    fun reset() {}
}

/** DNS-over-HTTPS (RFC 8484). IP manzil orqali ulanadi, shuning uchun o'zi DNS so'ramaydi. */
class DohResolver(private val ips: List<String>) : Resolver {
    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .build()
    private val type = "application/dns-message".toMediaType()

    override fun resolve(query: ByteArray): ByteArray? {
        for (ip in ips) {
            val answer = runCatching {
                val request = Request.Builder()
                    .url("https://$ip/dns-query")
                    .header("Accept", "application/dns-message")
                    .post(query.toRequestBody(type))
                    .build()
                client.newCall(request).execute().use { if (it.isSuccessful) it.body?.bytes() else null }
            }.getOrNull()
            if (answer != null && answer.size >= 12) return answer
        }
        return null
    }

    override fun reset() {
        runCatching { client.connectionPool.evictAll() }
    }
}

/** Operator DNS serveriga oddiy (shifrlanmagan) UDP so'rovi. */
class UdpResolver(
    private val servers: () -> List<InetAddress>,
    private val protect: (DatagramSocket) -> Unit = {},
) : Resolver {
    override fun resolve(query: ByteArray): ByteArray? {
        for (server in servers().take(2)) {
            val answer = runCatching {
                DatagramSocket().use { socket ->
                    protect(socket)
                    socket.soTimeout = 4000
                    socket.send(DatagramPacket(query, query.size, server, 53))
                    val buffer = ByteArray(4096)
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    buffer.copyOf(packet.length)
                }
            }.getOrNull()
            if (answer != null) return answer
        }
        return null
    }
}

fun dohFor(choice: DnsChoice): DohResolver = DohResolver(
    if (choice == DnsChoice.GOOGLE) listOf("8.8.8.8", "8.8.4.4") else listOf("1.1.1.1", "1.0.0.1"),
)

data class DnsTestResult(val choice: DnsChoice, val medianMs: Int?, val failed: Int)

private val TEST_NAMES = listOf(
    "google.com", "youtube.com", "telegram.org", "instagram.com", "facebook.com",
    "wikipedia.org", "my.gov.uz", "kun.uz", "olx.uz", "whatsapp.com",
)

/** Har variantga 10 ta so'rov yuborib, median vaqtni o'lchaydi. */
suspend fun testDns(operatorServers: List<InetAddress>): List<DnsTestResult> = coroutineScope {
    val options: List<Pair<DnsChoice, Resolver>> = listOf(
        DnsChoice.OPERATOR to UdpResolver({ operatorServers }),
        DnsChoice.CLOUDFLARE to dohFor(DnsChoice.CLOUDFLARE),
        DnsChoice.GOOGLE to dohFor(DnsChoice.GOOGLE),
    )
    options.map { (choice, resolver) ->
        async(Dispatchers.IO) {
            resolver.resolve(DnsMessage.query(1, "example.com")) // ulanishni isitish
            val times = mutableListOf<Long>()
            for ((i, name) in TEST_NAMES.withIndex()) {
                val start = SystemClock.elapsedRealtime()
                if (resolver.resolve(DnsMessage.query(i + 2, name)) != null) {
                    times += SystemClock.elapsedRealtime() - start
                }
            }
            times.sort()
            DnsTestResult(choice, times.getOrNull(times.size / 2)?.toInt(), TEST_NAMES.size - times.size)
        }
    }.awaitAll()
}
