package uz.tarmoqposboni.data

import android.content.Context
import android.content.res.Configuration
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.Locale

enum class DnsChoice { OPERATOR, CLOUDFLARE, GOOGLE }

data class AppSettings(
    val monitoring: Boolean = false,
    val startOnBoot: Boolean = true,
    val voice: Boolean = true,
    val sound: Boolean = true,
    val vibrate: Boolean = true,
    val dns: DnsChoice = DnsChoice.OPERATOR,
    val blockAds: Boolean = false,
    val customBlock: String = "",
    val speedConsent: Boolean = false,
    val testCapMb: Int = 200,
    val testDay: Long = 0,
    val testBytes: Long = 0,
    val mlabCount: Int = 0,
    val dailyLimitMb: Int = 0,
    val limitWarnedDay: Long = 0,
    val planTotalMb: Int = 0,
    val planUsedBytes: Long = 0,
    val planEndDay: Long = 0,
    val trafficDay: Long = 0,
    val trafficBytes: Long = 0,
    val lastCounter: Long = -1,
    val places: String = "",
    val localTestUrl: String = "",
)

private val Context.store by preferencesDataStore(name = "settings")

private object Keys {
    val monitoring = booleanPreferencesKey("monitoring")
    val startOnBoot = booleanPreferencesKey("start_on_boot")
    val voice = booleanPreferencesKey("voice")
    val sound = booleanPreferencesKey("sound")
    val vibrate = booleanPreferencesKey("vibrate")
    val dns = stringPreferencesKey("dns")
    val blockAds = booleanPreferencesKey("block_ads")
    val customBlock = stringPreferencesKey("custom_block")
    val speedConsent = booleanPreferencesKey("speed_consent")
    val testCapMb = intPreferencesKey("test_cap_mb")
    val testDay = longPreferencesKey("test_day")
    val testBytes = longPreferencesKey("test_bytes")
    val mlabCount = intPreferencesKey("mlab_count")
    val dailyLimitMb = intPreferencesKey("daily_limit_mb")
    val limitWarnedDay = longPreferencesKey("limit_warned_day")
    val planTotalMb = intPreferencesKey("plan_total_mb")
    val planUsedBytes = longPreferencesKey("plan_used")
    val planEndDay = longPreferencesKey("plan_end_day")
    val trafficDay = longPreferencesKey("traffic_day")
    val trafficBytes = longPreferencesKey("traffic_bytes")
    val lastCounter = longPreferencesKey("last_counter")
    val places = stringPreferencesKey("places")
    val localTestUrl = stringPreferencesKey("local_test_url")
}

private fun Preferences.read(): AppSettings {
    val d = AppSettings()
    return AppSettings(
        monitoring = this[Keys.monitoring] ?: d.monitoring,
        startOnBoot = this[Keys.startOnBoot] ?: d.startOnBoot,
        voice = this[Keys.voice] ?: d.voice,
        sound = this[Keys.sound] ?: d.sound,
        vibrate = this[Keys.vibrate] ?: d.vibrate,
        dns = DnsChoice.entries.firstOrNull { it.name == this[Keys.dns] } ?: d.dns,
        blockAds = this[Keys.blockAds] ?: d.blockAds,
        customBlock = this[Keys.customBlock] ?: d.customBlock,
        speedConsent = this[Keys.speedConsent] ?: d.speedConsent,
        testCapMb = this[Keys.testCapMb] ?: d.testCapMb,
        testDay = this[Keys.testDay] ?: d.testDay,
        testBytes = this[Keys.testBytes] ?: d.testBytes,
        mlabCount = this[Keys.mlabCount] ?: d.mlabCount,
        dailyLimitMb = this[Keys.dailyLimitMb] ?: d.dailyLimitMb,
        limitWarnedDay = this[Keys.limitWarnedDay] ?: d.limitWarnedDay,
        planTotalMb = this[Keys.planTotalMb] ?: d.planTotalMb,
        planUsedBytes = this[Keys.planUsedBytes] ?: d.planUsedBytes,
        planEndDay = this[Keys.planEndDay] ?: d.planEndDay,
        trafficDay = this[Keys.trafficDay] ?: d.trafficDay,
        trafficBytes = this[Keys.trafficBytes] ?: d.trafficBytes,
        lastCounter = this[Keys.lastCounter] ?: d.lastCounter,
        places = this[Keys.places] ?: d.places,
        localTestUrl = this[Keys.localTestUrl] ?: d.localTestUrl,
    )
}

private fun MutablePreferences.write(s: AppSettings) {
    this[Keys.monitoring] = s.monitoring
    this[Keys.startOnBoot] = s.startOnBoot
    this[Keys.voice] = s.voice
    this[Keys.sound] = s.sound
    this[Keys.vibrate] = s.vibrate
    this[Keys.dns] = s.dns.name
    this[Keys.blockAds] = s.blockAds
    this[Keys.customBlock] = s.customBlock
    this[Keys.speedConsent] = s.speedConsent
    this[Keys.testCapMb] = s.testCapMb
    this[Keys.testDay] = s.testDay
    this[Keys.testBytes] = s.testBytes
    this[Keys.mlabCount] = s.mlabCount
    this[Keys.dailyLimitMb] = s.dailyLimitMb
    this[Keys.limitWarnedDay] = s.limitWarnedDay
    this[Keys.planTotalMb] = s.planTotalMb
    this[Keys.planUsedBytes] = s.planUsedBytes
    this[Keys.planEndDay] = s.planEndDay
    this[Keys.trafficDay] = s.trafficDay
    this[Keys.trafficBytes] = s.trafficBytes
    this[Keys.lastCounter] = s.lastCounter
    this[Keys.places] = s.places
    this[Keys.localTestUrl] = s.localTestUrl
}

class Prefs(private val context: Context) {
    val flow: Flow<AppSettings> = context.store.data.map { it.read() }

    suspend fun current(): AppSettings = flow.first()

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.store.edit { it.write(transform(it.read())) }
    }
}

/** Ilova tili: "" = telefon tili, "uz" yoki "ru". */
object AppLocale {
    private fun prefs(c: Context) = c.getSharedPreferences("lang", Context.MODE_PRIVATE)

    fun get(c: Context): String = prefs(c).getString("lang", "") ?: ""

    fun set(c: Context, lang: String) = prefs(c).edit().putString("lang", lang).apply()

    fun wrap(base: Context): Context {
        val lang = get(base)
        if (lang.isEmpty()) return base
        val config = Configuration(base.resources.configuration)
        config.setLocale(Locale.forLanguageTag(lang))
        return base.createConfigurationContext(config)
    }
}
