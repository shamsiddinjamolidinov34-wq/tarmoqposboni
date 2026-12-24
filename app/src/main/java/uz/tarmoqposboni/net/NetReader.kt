package uz.tarmoqposboni.net

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import android.telephony.CellInfoLte
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import uz.tarmoqposboni.core.NetType
import uz.tarmoqposboni.core.Operator
import uz.tarmoqposboni.core.SignalLevel
import uz.tarmoqposboni.core.operatorOf
import uz.tarmoqposboni.core.rsrpLevel
import uz.tarmoqposboni.core.wifiLevel
import uz.tarmoqposboni.dns.DnsVpnService
import java.net.Inet4Address
import java.net.InetAddress
import kotlin.math.abs

data class SimInfo(
    val subId: Int,
    val slot: Int,
    val name: String,
    val isData: Boolean,
    val rsrp: Int?,
    val rsrq: Int?,
    val sinr: Int?,
    val level: SignalLevel,
    val netType: NetType,
)

data class NetSnapshot(
    val hasNetwork: Boolean = false,
    val wifi: Boolean = false,
    val captivePortal: Boolean = false,
    val netType: NetType = NetType.NONE,
    val operatorName: String = "",
    val rsrp: Int? = null,
    val rsrq: Int? = null,
    val sinr: Int? = null,
    val signal: SignalLevel = SignalLevel.UNKNOWN,
    val wifiRssi: Int? = null,
)

/** Tarmoq, SIM va signal holatini o'qiydi. */
class NetReader(private val context: Context) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val tm = context.getSystemService(TelephonyManager::class.java)

    companion object {
        /** 5G NSA (4G ustidagi 5G) belgisi; kuzatuv xizmati yangilaydi. */
        @Volatile
        var nrNsa = false
    }

    fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** VPN bo'lmagan, internetga mo'ljallangan tarmoqlar. */
    @Suppress("DEPRECATION")
    fun physicalNetworks(): List<Pair<Network, NetworkCapabilities>> = cm.allNetworks.mapNotNull { network ->
        cm.getNetworkCapabilities(network)?.takeIf {
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }?.let { network to it }
    }

    private fun activePhysical(): Pair<Network, NetworkCapabilities>? {
        val all = physicalNetworks()
        return all.firstOrNull {
            it.second.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                it.second.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
            ?: all.firstOrNull { it.second.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) }
            ?: all.firstOrNull()
    }

    @Suppress("DEPRECATION")
    fun wifiRssi(): Int? = context.applicationContext.getSystemService(WifiManager::class.java)
        ?.connectionInfo?.rssi?.takeIf { it in -126..-1 }

    fun snapshot(): NetSnapshot {
        val active = activePhysical()
        val caps = active?.second
        val wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val sim = sims().firstOrNull { it.isData }
        val rssi = if (wifi) wifiRssi() else null
        return NetSnapshot(
            hasNetwork = active != null,
            wifi = wifi,
            captivePortal = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true,
            netType = when {
                wifi -> NetType.WIFI
                active == null -> NetType.NONE
                else -> sim?.netType ?: NetType.OTHER
            },
            operatorName = sim?.name.orEmpty(),
            rsrp = sim?.rsrp,
            rsrq = sim?.rsrq,
            sinr = sim?.sinr,
            signal = if (wifi) wifiLevel(rssi) else sim?.level ?: SignalLevel.UNKNOWN,
            wifiRssi = rssi,
        )
    }

    private fun displayName(mccMnc: String?, name: String?): String {
        val operator = operatorOf(mccMnc, name)
        return if (operator != Operator.OTHER) operator.title else name.orEmpty()
    }

    @SuppressLint("MissingPermission")
    fun sims(): List<SimInfo> {
        val dataSub = SubscriptionManager.getDefaultDataSubscriptionId()
        val infos = if (granted(Manifest.permission.READ_PHONE_STATE)) {
            runCatching {
                context.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList
            }.getOrNull().orEmpty()
        } else {
            emptyList()
        }
        if (infos.isEmpty()) {
            if (tm.simState != TelephonyManager.SIM_STATE_READY) return emptyList()
            return listOf(sim(tm, -1, 0, displayName(tm.simOperator, tm.simOperatorName), true))
        }
        return infos.map { info ->
            val t = tm.createForSubscriptionId(info.subscriptionId)
            val name = displayName(t.simOperator, t.simOperatorName.ifEmpty { info.carrierName?.toString() })
            sim(t, info.subscriptionId, info.simSlotIndex, name, info.subscriptionId == dataSub || infos.size == 1)
        }
    }

    private fun valid(v: Int): Int? = v.takeIf { it != Int.MAX_VALUE && it != Int.MIN_VALUE }

    /** Ba'zi eski qurilmalar SINR'ni 0.1 dB birligida beradi. */
    private fun sinrDb(v: Int): Int? = valid(v)?.let { if (abs(it) > 40) it / 10 else it }

    private fun fromBars(bars: Int?): SignalLevel = when (bars) {
        4 -> SignalLevel.EXCELLENT
        3 -> SignalLevel.GOOD
        2 -> SignalLevel.FAIR
        0, 1 -> SignalLevel.POOR
        else -> SignalLevel.UNKNOWN
    }

    @SuppressLint("MissingPermission")
    private fun sim(t: TelephonyManager, subId: Int, slot: Int, name: String, isData: Boolean): SimInfo {
        var rsrp: Int? = null
        var rsrq: Int? = null
        var sinr: Int? = null
        var level = SignalLevel.UNKNOWN
        if (Build.VERSION.SDK_INT >= 29) {
            val strength = runCatching { t.signalStrength }.getOrNull()
            val lte = strength?.getCellSignalStrengths(CellSignalStrengthLte::class.java)?.firstOrNull()
            val nr = strength?.getCellSignalStrengths(CellSignalStrengthNr::class.java)?.firstOrNull()
            if (lte != null && valid(lte.rsrp) != null) {
                rsrp = valid(lte.rsrp)
                rsrq = valid(lte.rsrq)
                sinr = sinrDb(lte.rssnr)
            } else if (nr != null && valid(nr.ssRsrp) != null) {
                rsrp = valid(nr.ssRsrp)
                rsrq = valid(nr.ssRsrq)
                sinr = sinrDb(nr.ssSinr)
            }
            level = if (rsrp != null) rsrpLevel(rsrp) else fromBars(strength?.level)
        } else if (isData && granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            // Android 8-9 da RSRP faqat joylashuv ruxsati bilan o'qiladi.
            val lte = runCatching { t.allCellInfo }.getOrNull().orEmpty()
                .filterIsInstance<CellInfoLte>().firstOrNull { it.isRegistered }?.cellSignalStrength
            if (lte != null) {
                rsrp = valid(lte.rsrp)
                rsrq = valid(lte.rsrq)
                sinr = sinrDb(lte.rssnr)
                level = rsrpLevel(rsrp)
            }
        }
        val type = runCatching { t.dataNetworkType }.getOrDefault(TelephonyManager.NETWORK_TYPE_UNKNOWN)
        val netType = when (type) {
            TelephonyManager.NETWORK_TYPE_GPRS, TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_CDMA,
            TelephonyManager.NETWORK_TYPE_1xRTT, TelephonyManager.NETWORK_TYPE_GSM -> NetType.G2
            TelephonyManager.NETWORK_TYPE_UMTS, TelephonyManager.NETWORK_TYPE_HSDPA,
            TelephonyManager.NETWORK_TYPE_HSUPA, TelephonyManager.NETWORK_TYPE_HSPA,
            TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_EVDO_0,
            TelephonyManager.NETWORK_TYPE_EVDO_A, TelephonyManager.NETWORK_TYPE_EVDO_B,
            TelephonyManager.NETWORK_TYPE_EHRPD, TelephonyManager.NETWORK_TYPE_TD_SCDMA -> NetType.G3
            TelephonyManager.NETWORK_TYPE_LTE -> if (isData && nrNsa) NetType.G5 else NetType.G4
            TelephonyManager.NETWORK_TYPE_NR -> NetType.G5
            else -> NetType.OTHER
        }
        return SimInfo(subId, slot, name, isData, rsrp, rsrq, sinr, level, netType)
    }

    fun airplaneMode(): Boolean =
        Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0

    @SuppressLint("MissingPermission")
    fun mobileDataOn(): Boolean {
        val sub = SubscriptionManager.getDefaultDataSubscriptionId()
        val t = if (sub != SubscriptionManager.INVALID_SUBSCRIPTION_ID) tm.createForSubscriptionId(sub) else tm
        return runCatching { t.isDataEnabled }.getOrDefault(true)
    }

    @Suppress("DEPRECATION")
    fun otherVpn(): Boolean = !DnsVpnService.running && cm.allNetworks.any {
        cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    /** Private DNS qo'lda (aniq server nomi bilan) sozlanganmi. */
    fun strictPrivateDns(): Boolean = Build.VERSION.SDK_INT >= 28 &&
        activePhysical()?.let { cm.getLinkProperties(it.first)?.privateDnsServerName } != null

    fun operatorDnsServers(): List<InetAddress> =
        activePhysical()?.let { cm.getLinkProperties(it.first)?.dnsServers }.orEmpty()
            .sortedBy { if (it is Inet4Address) 0 else 1 }

    fun dataSaver(): Boolean =
        cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED

    fun roaming(): Boolean = tm.isNetworkRoaming
}
