package uz.tarmoqposboni.traffic

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process
import android.telephony.TelephonyManager
import uz.tarmoqposboni.R

data class AppUsage(val uid: Int, val packageName: String?, val label: String, val bytes: Long)

@Suppress("DEPRECATION")
fun hasUsageAccess(context: Context): Boolean {
    val ops = context.getSystemService(AppOpsManager::class.java)
    val mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
    return mode == AppOpsManager.MODE_ALLOWED
}

/** Berilgan vaqtdan beri ilovalar bo'yicha mobil trafik. */
@SuppressLint("MissingPermission", "HardwareIds")
@Suppress("DEPRECATION")
fun mobileUsage(context: Context, since: Long): List<AppUsage> {
    val manager = context.getSystemService(NetworkStatsManager::class.java)
    // Android 10 dan past versiyalarda abonent identifikatori kerak.
    val subscriber: String? = if (Build.VERSION.SDK_INT < 29) {
        runCatching { context.getSystemService(TelephonyManager::class.java).subscriberId }.getOrNull()
    } else {
        null
    }
    val totals = HashMap<Int, Long>()
    runCatching {
        val result = manager.querySummary(ConnectivityManager.TYPE_MOBILE, subscriber, since, System.currentTimeMillis())
        val bucket = NetworkStats.Bucket()
        while (result.hasNextBucket()) {
            result.getNextBucket(bucket)
            totals[bucket.uid] = (totals[bucket.uid] ?: 0L) + bucket.rxBytes + bucket.txBytes
        }
        result.close()
    }
    val pm = context.packageManager
    return totals.entries.filter { it.value > 0 }.sortedByDescending { it.value }.take(30).map { (uid, bytes) ->
        val pkg = pm.getPackagesForUid(uid)?.firstOrNull()
        val label = when {
            uid == NetworkStats.Bucket.UID_REMOVED -> context.getString(R.string.uid_removed)
            uid == NetworkStats.Bucket.UID_TETHERING -> context.getString(R.string.uid_tethering)
            uid == Process.SYSTEM_UID -> context.getString(R.string.uid_system)
            pkg != null -> runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }
                .getOrDefault(pkg)
            else -> context.getString(R.string.uid_other, uid)
        }
        AppUsage(uid, pkg, label, bytes)
    }
}
