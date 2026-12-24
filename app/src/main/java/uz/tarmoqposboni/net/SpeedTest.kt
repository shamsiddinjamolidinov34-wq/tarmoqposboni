package uz.tarmoqposboni.net

import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class Transfer(val mbps: Double, val bytes: Long)

private fun mbps(bytes: Long, ms: Long): Double = if (ms <= 0) 0.0 else bytes * 8.0 / ms / 1000.0

/**
 * M-Lab NDT7 tezlik testi (measurementlab.net). Natijalar IP manzil bilan ochiq ma'lumotlar
 * to'plamiga qo'shiladi, shuning uchun faqat foydalanuvchi roziligi bilan chaqiriladi.
 */
object Ndt7 {
    private const val LOCATE =
        "https://locate.measurementlab.net/v2/nearest/ndt/ndt7?client_name=tarmoq-posboni&client_version=1.0"
    private const val PROTOCOL = "net.measurementlab.ndt.v7"

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    data class Server(val download: String, val upload: String, val city: String)

    private fun request(url: String) = Request.Builder().url(url).header("Sec-WebSocket-Protocol", PROTOCOL).build()

    suspend fun locate(): Server? = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(Request.Builder().url(LOCATE).build()).execute().use { response ->
                if (response.code != 200) return@use null
                val first = JSONObject(response.body!!.string()).getJSONArray("results").getJSONObject(0)
                val urls = first.getJSONObject("urls")
                Server(
                    urls.getString("wss:///ndt/v7/download"),
                    urls.getString("wss:///ndt/v7/upload"),
                    first.optJSONObject("location")?.optString("city").orEmpty(),
                )
            }
        }.getOrNull()
    }

    suspend fun download(url: String, maxBytes: Long): Transfer? = withContext(Dispatchers.IO) {
        val done = CompletableDeferred<Unit>()
        val total = AtomicLong()
        val start = AtomicLong()
        val socket = client.newWebSocket(
            request(url),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    start.set(SystemClock.elapsedRealtime())
                }

                override fun onMessage(webSocket: WebSocket, text: String) = count(text.length.toLong())

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) = count(bytes.size.toLong())

                private fun count(size: Long) {
                    if (total.addAndGet(size) >= maxBytes) done.complete(Unit)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    done.complete(Unit)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    done.complete(Unit)
                }
            },
        )
        try {
            withTimeoutOrNull(11_000) { done.await() }
        } finally {
            socket.cancel()
        }
        val ms = SystemClock.elapsedRealtime() - start.get()
        if (start.get() == 0L || total.get() == 0L) null else Transfer(mbps(total.get(), ms), total.get())
    }

    suspend fun upload(url: String, maxBytes: Long): Transfer? = withContext(Dispatchers.IO) {
        val opened = CompletableDeferred<Boolean>()
        val closed = CompletableDeferred<Unit>()
        var serverMbps: Double? = null
        val socket = client.newWebSocket(
            request(url),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    opened.complete(true)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val tcp = runCatching { JSONObject(text).optJSONObject("TCPInfo") }.getOrNull() ?: return
                    val received = tcp.optLong("BytesReceived")
                    val micros = tcp.optLong("ElapsedTime")
                    if (received > 0 && micros > 0) serverMbps = received * 8.0 / micros
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    closed.complete(Unit)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    opened.complete(false)
                    closed.complete(Unit)
                }
            },
        )
        try {
            if (withTimeoutOrNull(8_000) { opened.await() } != true) return@withContext null
            var size = 8192
            var chunk = ByteArray(size).toByteString()
            var sent = 0L
            val start = SystemClock.elapsedRealtime()
            while (!closed.isCompleted && sent < maxBytes && SystemClock.elapsedRealtime() - start < 10_000) {
                if (socket.queueSize() < 4L * size) {
                    if (!socket.send(chunk)) break
                    sent += size
                    if (size < (1 shl 18) && sent > 16L * size) {
                        size *= 2
                        chunk = ByteArray(size).toByteString()
                    }
                } else {
                    delay(2)
                }
            }
            val transferred = (sent - socket.queueSize()).coerceAtLeast(0L)
            val ms = SystemClock.elapsedRealtime() - start
            if (transferred == 0L) null else Transfer(serverMbps ?: mbps(transferred, ms), transferred)
        } finally {
            socket.cancel()
        }
    }
}

fun cloudflareDownUrl(bytes: Long): String = "https://speed.cloudflare.com/__down?bytes=$bytes"

/** Cheklangan hajmli yuklab olish testi (xona o'lchovi va mahalliy test uchun). */
suspend fun limitedDownload(url: String, maxBytes: Long, maxMs: Long = 6_000): Transfer? =
    withContext(Dispatchers.IO) {
        runCatching {
            val client = httpClient(10).newBuilder().followRedirects(true).build()
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val input = response.body!!.byteStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                val start = SystemClock.elapsedRealtime()
                while (total < maxBytes && SystemClock.elapsedRealtime() - start < maxMs) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                }
                val ms = SystemClock.elapsedRealtime() - start
                if (total == 0L) null else Transfer(mbps(total, ms), total)
            }
        }.getOrNull()
    }
