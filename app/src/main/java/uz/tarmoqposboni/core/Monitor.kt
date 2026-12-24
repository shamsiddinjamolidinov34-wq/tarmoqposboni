package uz.tarmoqposboni.core

import kotlin.math.abs
import kotlin.math.roundToInt

data class ProbeStats(
    val lastMs: Int? = null,
    val avgMs: Int? = null,
    val jitterMs: Int? = null,
    val lossPercent: Int = 0,
    val count: Int = 0,
)

/** Oxirgi [size] ta so'rov bo'yicha ping, jitter va javobsizlar foizi. */
class ProbeWindow(private val size: Int = 12) {
    private val items = ArrayDeque<Int?>()

    @Synchronized
    fun add(latencyMs: Int?) {
        items.addLast(latencyMs)
        while (items.size > size) items.removeFirst()
    }

    @Synchronized
    fun clear() = items.clear()

    @Synchronized
    fun stats(): ProbeStats {
        if (items.isEmpty()) return ProbeStats()
        val ok = items.filterNotNull()
        return ProbeStats(
            lastMs = items.last(),
            avgMs = if (ok.isEmpty()) null else ok.average().roundToInt(),
            jitterMs = if (ok.size < 2) null else ok.zipWithNext { a, b -> abs(a - b) }.average().roundToInt(),
            lossPercent = (items.size - ok.size) * 100 / items.size,
            count = items.size,
        )
    }
}

enum class LinkState { UNKNOWN, ONLINE, NO_NETWORK, NO_INTERNET }

sealed interface OutageAction {
    data class Started(val atMs: Long, val noNetwork: Boolean) : OutageAction
    data class Recover(val attempt: Int) : OutageAction
    data object Alert : OutageAction
    data class Ended(val startedMs: Long, val durationMs: Long) : OutageAction
}

/**
 * Uzilish holat mashinasi: 3 marta ketma-ket javob bo'lmasa "internet yo'q",
 * tiklash 5, 15 va 30 soniyadan keyin takrorlanadi, so'ng ogohlantiriladi.
 */
class OutageDetector(
    private val failThreshold: Int = 3,
    private val retryDelaysSec: List<Int> = listOf(5, 15, 30),
) {
    var state = LinkState.UNKNOWN
        private set
    var outageStart = 0L
        private set
    private var failures = 0
    private var firstFailureAt = 0L
    private var retries = 0
    private var alerted = false

    val inOutage: Boolean get() = state == LinkState.NO_NETWORK || state == LinkState.NO_INTERNET

    fun onNetworkLost(now: Long): List<OutageAction> = when (state) {
        LinkState.NO_NETWORK -> emptyList()
        LinkState.NO_INTERNET -> {
            state = LinkState.NO_NETWORK
            emptyList()
        }
        else -> begin(LinkState.NO_NETWORK, now)
    }

    /** Har tekshiruvdan oldin chaqiriladi: tiklash urinishi kerakmi. */
    fun beforeProbe(): OutageAction.Recover? =
        if (inOutage && retries < retryDelaysSec.size) OutageAction.Recover(++retries) else null

    fun onProbe(ok: Boolean, now: Long): List<OutageAction> {
        if (ok) {
            val actions = if (inOutage) listOf(OutageAction.Ended(outageStart, now - outageStart)) else emptyList()
            state = LinkState.ONLINE
            failures = 0
            return actions
        }
        if (failures == 0) firstFailureAt = now
        failures++
        return when {
            inOutage && retries >= retryDelaysSec.size && !alerted -> {
                alerted = true
                listOf(OutageAction.Alert)
            }
            !inOutage && failures >= failThreshold -> begin(LinkState.NO_INTERNET, firstFailureAt)
            else -> emptyList()
        }
    }

    private fun begin(kind: LinkState, at: Long): List<OutageAction> {
        state = kind
        outageStart = at
        retries = 0
        alerted = false
        return listOf(OutageAction.Started(at, kind == LinkState.NO_NETWORK))
    }

    /** Foydalanuvchi internetni o'zi o'chirgan: bu uzilish hisoblanmaydi. */
    fun reset() {
        state = LinkState.UNKNOWN
        failures = 0
        retries = 0
        alerted = false
    }

    fun nextDelayMs(screenOn: Boolean): Long = when {
        inOutage && retries < retryDelaysSec.size -> retryDelaysSec[retries] * 1000L
        !inOutage && failures > 0 -> 3_000L
        screenOn -> 10_000L
        else -> 60_000L
    }
}

enum class Quality { CHECKING, GOOD, FAIR, POOR, NO_INTERNET, NO_NETWORK }

fun qualityOf(state: LinkState, hasNetwork: Boolean, stats: ProbeStats, signal: SignalLevel): Quality {
    if (!hasNetwork) return Quality.NO_NETWORK
    if (state == LinkState.NO_INTERNET || state == LinkState.NO_NETWORK) return Quality.NO_INTERNET
    val avg = stats.avgMs ?: return Quality.CHECKING
    val jitter = stats.jitterMs ?: 0
    return when {
        stats.lossPercent >= 25 || avg > 600 -> Quality.POOR
        stats.lossPercent >= 10 || avg > 250 || jitter > 100 || signal == SignalLevel.POOR -> Quality.FAIR
        else -> Quality.GOOD
    }
}

/** Holat "sakrab" ovozli e'lon takrorlanmasligi uchun: yangi baho ikki marta ketma-ket kelsa qabul qilinadi. */
class QualitySmoother {
    private var shown = Quality.CHECKING
    private var candidate = Quality.CHECKING

    fun next(q: Quality): Quality {
        val urgent = q == Quality.NO_INTERNET || q == Quality.NO_NETWORK ||
            shown == Quality.NO_INTERNET || shown == Quality.NO_NETWORK || shown == Quality.CHECKING
        if (urgent || q == candidate) shown = q
        candidate = q
        return shown
    }
}

enum class UseCase { CHAT, CALL, VIDEO, GAME }

/** Hozirgi ulanish nimaga yetadi; null = baholash uchun ma'lumot yetarli emas. */
fun usableFor(q: Quality, stats: ProbeStats, downMbps: Double?): Map<UseCase, Boolean?> {
    if (q == Quality.NO_INTERNET || q == Quality.NO_NETWORK) return UseCase.entries.associateWith { false }
    val avg = stats.avgMs
    val jitter = stats.jitterMs ?: 0
    return mapOf(
        UseCase.CHAT to avg?.let { stats.lossPercent < 30 },
        UseCase.CALL to avg?.let { it < 300 && jitter < 60 && stats.lossPercent < 10 },
        UseCase.VIDEO to downMbps?.let { it >= 3.0 },
        UseCase.GAME to avg?.let { it < 100 && jitter < 30 && stats.lossPercent < 5 },
    )
}
