package uz.tarmoqposboni.core

enum class NetType { NONE, WIFI, G2, G3, G4, G5, OTHER }

enum class SignalLevel { UNKNOWN, POOR, FAIR, GOOD, EXCELLENT }

/** 4G/5G signalini RSRP (dBm) bo'yicha baholash (texnik topshiriq 3.1). */
fun rsrpLevel(dbm: Int?): SignalLevel = when {
    dbm == null || dbm >= 0 || dbm < -160 -> SignalLevel.UNKNOWN
    dbm >= -80 -> SignalLevel.EXCELLENT
    dbm >= -90 -> SignalLevel.GOOD
    dbm >= -100 -> SignalLevel.FAIR
    else -> SignalLevel.POOR
}

fun wifiLevel(rssi: Int?): SignalLevel = when {
    rssi == null || rssi >= 0 || rssi <= -127 -> SignalLevel.UNKNOWN
    rssi >= -55 -> SignalLevel.EXCELLENT
    rssi >= -67 -> SignalLevel.GOOD
    rssi >= -75 -> SignalLevel.FAIR
    else -> SignalLevel.POOR
}

enum class Operator(val title: String) {
    UCELL("Ucell"), BEELINE("Beeline"), UZMOBILE("Uzmobile"), MOBIUZ("Mobiuz"), PERFECTUM("Perfectum"), OTHER("")
}

/** SIM kartadan operatorni aniqlash: avval MCC+MNC, so'ng nom bo'yicha. */
fun operatorOf(mccMnc: String?, name: String?): Operator {
    when (mccMnc) {
        "43404" -> return Operator.BEELINE
        "43405" -> return Operator.UCELL
        "43406" -> return Operator.PERFECTUM
        "43407" -> return Operator.MOBIUZ
        "43408" -> return Operator.UZMOBILE
    }
    val n = name.orEmpty().lowercase()
    return when {
        "ucell" in n -> Operator.UCELL
        "beeline" in n -> Operator.BEELINE
        "uzmobile" in n || "uztelecom" in n -> Operator.UZMOBILE
        "mobiuz" in n || n.startsWith("ums") -> Operator.MOBIUZ
        "perfectum" in n -> Operator.PERFECTUM
        else -> Operator.OTHER
    }
}

data class Beep(val intervalMs: Long, val volume: Float, val hz: Int)

/** Qidiruv rejimi: signal kuchaygani sari tovush tezroq, balandroq va ingichkaroq bo'ladi. */
fun guideBeep(dbm: Int, wifi: Boolean): Beep {
    val weakest = if (wifi) -90 else -120
    val strongest = if (wifi) -40 else -70
    val x = ((dbm - weakest).toFloat() / (strongest - weakest)).coerceIn(0f, 1f)
    return Beep((1200 - 1050 * x).toLong(), 0.25f + 0.75f * x, (500 + 900 * x).toInt())
}
