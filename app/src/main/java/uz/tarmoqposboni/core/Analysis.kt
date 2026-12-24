package uz.tarmoqposboni.core

import java.util.Locale
import kotlin.math.roundToInt

data class OperatorScore(val total: Int, val speed: Int?, val response: Int?, val stability: Int?)

private fun ratio(x: Double) = x.coerceIn(0.0, 1.0)

/** Umumiy ball: tezlik 40%, kechikish va jitter 30%, uzilishlar 30%. Yo'q qism qolganlariga taqsimlanadi. */
fun operatorScore(
    downMbps: Double?, upMbps: Double?, latencyMs: Int?, jitterMs: Int?,
    monitoredSec: Long, outageSec: Long, outages: Int,
): OperatorScore? {
    val speed = downMbps?.let { d ->
        val down = ratio(d / 30.0)
        (upMbps?.let { 0.8 * down + 0.2 * ratio(it / 10.0) } ?: down) * 100
    }
    val response = latencyMs?.let { l ->
        val lat = ratio((300.0 - l) / 270.0)
        (jitterMs?.let { 0.7 * lat + 0.3 * ratio((100.0 - it) / 95.0) } ?: lat) * 100
    }
    // Kamida 30 daqiqa kuzatilmagan bo'lsa barqarorlik baholanmaydi.
    val stability = if (monitoredSec < 1800) null else {
        val perDay = outages * 86_400.0 / monitoredSec
        val downPercent = outageSec * 100.0 / monitoredSec
        (100 - perDay * 4 - downPercent * 10).coerceIn(0.0, 100.0)
    }
    val parts = listOfNotNull(speed?.to(40), response?.to(30), stability?.to(30))
    if (parts.isEmpty()) return null
    val total = parts.sumOf { it.first * it.second } / parts.sumOf { it.second }
    return OperatorScore(total.roundToInt(), speed?.roundToInt(), response?.roundToInt(), stability?.roundToInt())
}

data class PlaceReading(val place: String, val dbm: Int?, val latencyMs: Int?, val downMbps: Double?, val wifi: Boolean)

data class PlacesVerdict(val best: String, val weak: List<String>, val scores: Map<String, Int>)

fun readingScore(r: PlaceReading): Double? {
    val level = if (r.wifi) wifiLevel(r.dbm) else rsrpLevel(r.dbm)
    val signal = if (level == SignalLevel.UNKNOWN || r.dbm == null) null
    else ratio((r.dbm - (if (r.wifi) -90 else -120)) / 50.0)
    val latency = r.latencyMs?.let { ratio((400.0 - it) / 370.0) }
    val speed = r.downMbps?.let { ratio(it / 30.0) }
    val parts = listOfNotNull(signal?.to(5), speed?.to(3), latency?.to(2))
    if (parts.isEmpty()) return null
    return parts.sumOf { it.first * it.second } / parts.sumOf { it.second } * 100
}

/** Har joy bo'yicha o'rtacha baho, eng yaxshi va signali yomon joylar. Kamida ikki joy kerak. */
fun placesVerdict(readings: List<PlaceReading>): PlacesVerdict? {
    val scores = readings.groupBy { it.place }
        .mapNotNull { (place, list) ->
            val values = list.mapNotNull { readingScore(it) }
            if (values.isEmpty()) null else place to values.average()
        }.toMap()
    if (scores.size < 2) return null
    val best = scores.maxBy { it.value }.key
    val weak = scores.keys.filter { place ->
        if (place == best) return@filter false
        val mine = readings.filter { it.place == place }
        val values = mine.mapNotNull { it.dbm }
        if (values.isEmpty()) return@filter false
        val avg = values.average().roundToInt()
        (if (mine.first().wifi) wifiLevel(avg) else rsrpLevel(avg)) == SignalLevel.POOR
    }
    return PlacesVerdict(best, weak, scores.mapValues { it.value.roundToInt() })
}

data class Facts(
    val airplaneMode: Boolean = false,
    val hasSim: Boolean = true,
    val mobileDataOn: Boolean = true,
    val onWifi: Boolean = false,
    val hasNetwork: Boolean = true,
    val captivePortal: Boolean = false,
    val ipOk: Boolean = true,
    val dnsOk: Boolean = true,
    val httpsOk: Boolean = true,
    val signal: SignalLevel = SignalLevel.GOOD,
    val netType: NetType = NetType.G4,
    val roaming: Boolean = false,
    val privateDnsStrict: Boolean = false,
    val otherVpn: Boolean = false,
    val dataSaver: Boolean = false,
)

enum class Finding {
    AIRPLANE, NO_SIM, DATA_OFF, NO_NETWORK, CAPTIVE_PORTAL, DNS_BROKEN, PRIVATE_DNS, VPN, BALANCE, NO_INTERNET,
    WEAK_SIGNAL, SLOW_2G, ROAMING, DATA_SAVER, ALL_OK,
}

/** Muammoni aniqlash: ehtimoliy sabablar muhimlik tartibida. */
fun diagnose(f: Facts): List<Finding> {
    if (f.airplaneMode) return listOf(Finding.AIRPLANE)
    if (!f.hasNetwork) {
        return listOf(
            when {
                !f.hasSim -> Finding.NO_SIM
                !f.mobileDataOn -> Finding.DATA_OFF
                else -> Finding.NO_NETWORK
            },
        )
    }
    val found = mutableListOf<Finding>()
    if (f.captivePortal) {
        found += Finding.CAPTIVE_PORTAL
    } else if (!f.httpsOk) {
        found += when {
            f.ipOk && !f.dnsOk -> if (f.privateDnsStrict) Finding.PRIVATE_DNS else Finding.DNS_BROKEN
            f.otherVpn -> Finding.VPN
            !f.onWifi -> Finding.BALANCE
            else -> Finding.NO_INTERNET
        }
    }
    if (!f.onWifi) {
        if (f.signal == SignalLevel.POOR) found += Finding.WEAK_SIGNAL
        if (f.netType == NetType.G2) found += Finding.SLOW_2G
        if (f.roaming) found += Finding.ROAMING
        if (f.dataSaver) found += Finding.DATA_SAVER
    }
    return found.ifEmpty { listOf(Finding.ALL_OK) }
}

data class PlanStatus(val leftBytes: Long, val daysLeft: Int, val perDayBytes: Long)

/** Internet-paket: qancha qoldi va kuniga qancha ishlatsa yetadi. */
fun planStatus(totalBytes: Long, usedBytes: Long, today: Long, endDay: Long): PlanStatus {
    val days = (endDay - today + 1).coerceAtLeast(0).toInt()
    val left = if (days == 0) 0L else (totalBytes - usedBytes).coerceAtLeast(0L)
    return PlanStatus(left, days, if (days == 0) 0L else left / days)
}

/** TrafficStats hisoblagichi farqi; telefon qayta yoqilsa hisoblagich noldan boshlanadi. */
fun counterDelta(previous: Long, current: Long): Long = when {
    previous < 0 || current < 0 -> 0L
    current >= previous -> current - previous
    else -> current
}

fun formatBytes(bytes: Long): String =
    if (bytes >= 1L shl 30) String.format(Locale.US, "%.1f GB", bytes / (1L shl 30).toDouble())
    else "${bytes / (1L shl 20)} MB"
