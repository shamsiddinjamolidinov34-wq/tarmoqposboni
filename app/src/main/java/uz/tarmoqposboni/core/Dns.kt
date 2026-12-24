package uz.tarmoqposboni.core

internal fun ByteArray.u16(i: Int): Int = ((this[i].toInt() and 0xFF) shl 8) or (this[i + 1].toInt() and 0xFF)

internal fun ByteArray.put16(i: Int, v: Int) {
    this[i] = (v shr 8).toByte()
    this[i + 1] = v.toByte()
}

data class DnsQuestion(val id: Int, val name: String, val type: Int, val qclass: Int, val end: Int)

object DnsMessage {
    fun question(msg: ByteArray): DnsQuestion? {
        if (msg.size < 17 || msg.u16(4) < 1) return null
        var i = 12
        val name = StringBuilder()
        while (true) {
            if (i >= msg.size) return null
            val len = msg[i].toInt() and 0xFF
            if (len == 0) break
            if (len > 63 || i + 1 + len > msg.size) return null
            if (name.isNotEmpty()) name.append('.')
            name.append(String(msg, i + 1, len, Charsets.US_ASCII))
            i += 1 + len
        }
        if (i + 5 > msg.size) return null
        return DnsQuestion(msg.u16(0), name.toString(), msg.u16(i + 1), msg.u16(i + 3), i + 5)
    }

    /** So'rov asosida bo'sh javob: rcode 3 = bunday nom yo'q, 2 = server xatosi. */
    fun emptyResponse(query: ByteArray, q: DnsQuestion, rcode: Int): ByteArray {
        val out = query.copyOf(q.end)
        out[2] = (0x80 or (query[2].toInt() and 0x79)).toByte() // QR=1, opcode va RD saqlanadi
        out[3] = (0x80 or rcode).toByte() // RA=1
        out.put16(4, 1)
        out.put16(6, 0)
        out.put16(8, 0)
        out.put16(10, 0)
        return out
    }

    fun rcode(msg: ByteArray): Int = if (msg.size < 12) 2 else msg[3].toInt() and 0x0F

    fun withId(msg: ByteArray, id: Int): ByteArray = msg.copyOf().also { it.put16(0, id) }

    private fun skipName(m: ByteArray, from: Int): Int {
        var i = from
        while (i < m.size) {
            val len = m[i].toInt() and 0xFF
            if (len == 0) return i + 1
            if (len and 0xC0 == 0xC0) return i + 2
            i += 1 + len
        }
        return -1
    }

    /** Javobni necha soniya keshda saqlash mumkin; 0 = saqlanmaydi. */
    fun ttlSeconds(response: ByteArray): Int {
        if (response.size < 12) return 0
        val code = rcode(response)
        if (code != 0 && code != 3) return 0
        if (response[2].toInt() and 0x02 != 0) return 0 // kesilgan javob
        var i = 12
        repeat(response.u16(4)) {
            i = skipName(response, i)
            if (i < 0) return 0
            i += 4
        }
        var min = Int.MAX_VALUE
        repeat(response.u16(6)) {
            i = skipName(response, i)
            if (i < 0 || i + 10 > response.size) return 0
            val ttl = (response.u16(i + 4) shl 16) or response.u16(i + 6)
            min = minOf(min, ttl.coerceAtLeast(0))
            i += 10 + response.u16(i + 8)
        }
        return if (min == Int.MAX_VALUE) 30 else min.coerceAtMost(3600)
    }

    fun query(id: Int, name: String, type: Int = 1): ByteArray {
        val labels = name.trimEnd('.').split('.')
        val out = ByteArray(12 + labels.sumOf { it.length + 1 } + 5)
        out.put16(0, id)
        out[2] = 1 // RD
        out.put16(4, 1)
        var i = 12
        for (label in labels) {
            out[i++] = label.length.toByte()
            for (c in label) out[i++] = c.code.toByte()
        }
        i++ // yakuniy nol
        out.put16(i, type)
        out.put16(i + 2, 1)
        return out
    }
}

class DnsCache(private val maxEntries: Int = 500, private val now: () -> Long = System::currentTimeMillis) {
    private class Entry(val response: ByteArray, val expiresAt: Long)

    private val map = object : java.util.LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean = size > maxEntries
    }

    private fun key(q: DnsQuestion) = "${q.name}/${q.type}/${q.qclass}"

    @Synchronized
    fun get(q: DnsQuestion): ByteArray? {
        val entry = map[key(q)] ?: return null
        if (entry.expiresAt <= now()) {
            map.remove(key(q))
            return null
        }
        return DnsMessage.withId(entry.response, q.id)
    }

    @Synchronized
    fun put(q: DnsQuestion, response: ByteArray) {
        val ttl = DnsMessage.ttlSeconds(response)
        if (ttl > 0) map[key(q)] = Entry(response, now() + ttl * 1000L)
    }

    @Synchronized
    fun clear() = map.clear()
}

class BlockList(domains: Iterable<String>) {
    private val set: Set<String> = domains.map { it.trim().lowercase().trimEnd('.') }.filter { '.' in it }.toHashSet()

    fun matches(name: String): Boolean {
        var n = name.lowercase()
        while ('.' in n) {
            if (n in set) return true
            n = n.substringAfter('.')
        }
        return false
    }

    companion object {
        /** "hosts" fayli yoki har qatorda bitta domen. */
        fun parse(text: String): List<String> = text.lineSequence()
            .map { it.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { line ->
                val parts = line.split(Regex("\\s+"))
                val domain = if (parts.size > 1) parts[1] else parts[0]
                domain.takeIf { d -> '.' in d && !d.all { it.isDigit() || it == '.' } && d != "localhost.localdomain" }
            }.toList()

        /** Keng tarqalgan reklama va kuzatuv domenlari. */
        val DEFAULT = listOf(
            "doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com",
            "adservice.google.com", "app-measurement.com", "adnxs.com", "adsrvr.org", "criteo.com",
            "taboola.com", "outbrain.com", "scorecardresearch.com", "mc.yandex.ru", "an.yandex.ru", "adfox.ru",
            "top-fwz1.mail.ru", "unityads.unity3d.com", "applovin.com", "vungle.com", "chartboost.com",
            "inmobi.com", "startappservice.com", "mopub.com", "smaato.net", "pubmatic.com",
            "rubiconproject.com", "openx.net", "moatads.com", "hotjar.com",
        )
    }
}
