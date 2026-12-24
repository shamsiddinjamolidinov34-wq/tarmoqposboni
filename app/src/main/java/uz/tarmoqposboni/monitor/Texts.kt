package uz.tarmoqposboni.monitor

import android.content.Context
import uz.tarmoqposboni.R
import uz.tarmoqposboni.core.NetType
import uz.tarmoqposboni.core.ProbeStats
import uz.tarmoqposboni.core.Quality
import uz.tarmoqposboni.core.SignalLevel
import uz.tarmoqposboni.net.NetSnapshot
import kotlinx.coroutines.flow.MutableStateFlow

data class Status(
    val running: Boolean = false,
    val quality: Quality = Quality.CHECKING,
    val net: NetSnapshot? = null,
    val stats: ProbeStats = ProbeStats(),
    val outageSince: Long? = null,
)

/** Xizmat, ekran, vidjet va tezkor tugma uchun umumiy holat. */
object MonitorState {
    val status = MutableStateFlow(Status())
}

/** Holatni so'z bilan ifodalash. */
object Texts {
    fun netType(c: Context, type: NetType): String = when (type) {
        NetType.WIFI -> "Wi-Fi"
        NetType.G2 -> "2G"
        NetType.G3 -> "3G"
        NetType.G4 -> "4G"
        NetType.G5 -> "5G"
        NetType.NONE, NetType.OTHER -> c.getString(R.string.net_unknown)
    }

    fun level(c: Context, level: SignalLevel): String = c.getString(
        when (level) {
            SignalLevel.EXCELLENT -> R.string.level_excellent
            SignalLevel.GOOD -> R.string.level_good
            SignalLevel.FAIR -> R.string.level_fair
            SignalLevel.POOR -> R.string.level_poor
            SignalLevel.UNKNOWN -> R.string.level_unknown
        },
    )

    fun quality(c: Context, quality: Quality): String = c.getString(
        when (quality) {
            Quality.CHECKING -> R.string.q_checking
            Quality.GOOD -> R.string.q_good
            Quality.FAIR -> R.string.q_fair
            Quality.POOR -> R.string.q_poor
            Quality.NO_INTERNET -> R.string.q_no_internet
            Quality.NO_NETWORK -> R.string.q_no_network
        },
    )

    /** "Internet yaxshi, Ucell 4G" */
    fun headline(c: Context, quality: Quality, net: NetSnapshot?): String {
        val carrier = when {
            net == null || !net.hasNetwork -> ""
            net.wifi -> "Wi-Fi"
            else -> listOf(net.operatorName, netType(c, net.netType)).filter { it.isNotBlank() }.joinToString(" ")
        }
        return if (carrier.isEmpty()) quality(c, quality) else "${quality(c, quality)}, $carrier"
    }

    /** "4G, yaxshi, ping 45 ms" */
    fun short(c: Context, status: Status): String {
        val net = status.net ?: return quality(c, status.quality)
        val word = c.getString(
            when (status.quality) {
                Quality.CHECKING -> R.string.s_checking
                Quality.GOOD -> R.string.s_good
                Quality.FAIR -> R.string.s_fair
                Quality.POOR -> R.string.s_poor
                Quality.NO_INTERNET -> R.string.q_no_internet
                Quality.NO_NETWORK -> R.string.q_no_network
            },
        )
        val parts = mutableListOf<String>()
        if (net.hasNetwork) parts += netType(c, net.netType)
        parts += word
        status.stats.lastMs?.let { parts += "ping $it ms" }
        return parts.joinToString(", ")
    }

    fun duration(c: Context, ms: Long): String {
        if (ms < 0) return c.getString(R.string.unknown_duration)
        val s = ms / 1000
        return when {
            s < 60 -> c.getString(R.string.dur_s, s)
            s < 3600 -> c.getString(R.string.dur_ms, s / 60, s % 60)
            else -> c.getString(R.string.dur_hm, s / 3600, s % 3600 / 60)
        }
    }
}
