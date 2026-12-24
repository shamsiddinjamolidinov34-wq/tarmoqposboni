package uz.tarmoqposboni.data

import org.json.JSONArray
import org.json.JSONObject

/** Operator o'lchovlarini boshqa telefonga o'tkazish uchun hisobot fayli (joylashuvsiz). */
object ReportCodec {
    private const val APP = "tarmoq-posboni"

    fun encode(results: List<TestResult>): String {
        val items = JSONArray()
        results.forEach { r ->
            val o = JSONObject()
            o.put("operator", r.operator)
            o.put("at", r.at)
            o.put("down", r.downMbps)
            o.put("up", r.upMbps)
            o.put("latency", r.latencyMs)
            o.put("jitter", r.jitterMs)
            o.put("dbm", r.dbm)
            o.put("netType", r.netType)
            o.put("monitoredSec", r.monitoredSec)
            o.put("outageSec", r.outageSec)
            o.put("outages", r.outages)
            items.put(o)
        }
        return JSONObject().put("app", APP).put("version", 1).put("results", items).toString(2)
    }

    /** Noto'g'ri fayl bo'lsa istisno tashlaydi. */
    fun decode(text: String): List<TestResult> {
        require(text.length < 200_000)
        val root = JSONObject(text)
        require(root.getString("app") == APP)
        val items = root.getJSONArray("results")
        require(items.length() in 1..50)
        return (0 until items.length()).map { i ->
            val o = items.getJSONObject(i)
            fun int(key: String): Int? = if (o.isNull(key)) null else o.getInt(key)
            val down = o.getDouble("down")
            require(down in 0.0..10_000.0)
            TestResult(
                operator = o.getString("operator").take(30),
                at = o.getLong("at"),
                downMbps = down,
                upMbps = if (o.isNull("up")) null else o.getDouble("up").coerceIn(0.0, 10_000.0),
                latencyMs = int("latency")?.coerceIn(0, 60_000),
                jitterMs = int("jitter")?.coerceIn(0, 60_000),
                dbm = int("dbm")?.coerceIn(-160, 0),
                netType = o.optString("netType").take(10),
                imported = true,
                monitoredSec = o.optLong("monitoredSec").coerceAtLeast(0L),
                outageSec = o.optLong("outageSec").coerceAtLeast(0L),
                outages = o.optInt("outages").coerceAtLeast(0),
            )
        }
    }
}
