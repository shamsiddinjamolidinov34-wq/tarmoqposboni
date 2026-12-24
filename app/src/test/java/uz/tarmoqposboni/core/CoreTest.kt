package uz.tarmoqposboni.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {
    @Test
    fun rsrpChegaralari() {
        assertEquals(SignalLevel.EXCELLENT, rsrpLevel(-80))
        assertEquals(SignalLevel.GOOD, rsrpLevel(-81))
        assertEquals(SignalLevel.GOOD, rsrpLevel(-90))
        assertEquals(SignalLevel.FAIR, rsrpLevel(-100))
        assertEquals(SignalLevel.POOR, rsrpLevel(-101))
        assertEquals(SignalLevel.UNKNOWN, rsrpLevel(Int.MAX_VALUE))
    }

    @Test
    fun operatorAniqlash() {
        assertEquals(Operator.UCELL, operatorOf("43405", null))
        assertEquals(Operator.BEELINE, operatorOf(null, "Beeline UZ"))
        assertEquals(Operator.UZMOBILE, operatorOf("43408", "x"))
        assertEquals(Operator.MOBIUZ, operatorOf(null, "UMS"))
        assertEquals(Operator.OTHER, operatorOf("25001", "MTS RUS"))
    }

    @Test
    fun pingVaJitter() {
        val w = ProbeWindow()
        listOf(100, 120, null, 110).forEach { w.add(it) }
        val s = w.stats()
        assertEquals(110, s.avgMs)
        assertEquals(15, s.jitterMs)
        assertEquals(25, s.lossPercent)
    }

    @Test
    fun uchXatodanKeyinUzilishVaTiklashTartibi() {
        val d = OutageDetector()
        d.onProbe(true, 0)
        assertEquals(10_000L, d.nextDelayMs(true))
        assertEquals(60_000L, d.nextDelayMs(false))
        assertTrue(d.onProbe(false, 10_000).isEmpty())
        assertEquals(3_000L, d.nextDelayMs(true))
        assertTrue(d.onProbe(false, 14_000).isEmpty())
        assertEquals(listOf(OutageAction.Started(10_000, false)), d.onProbe(false, 18_000))
        val delays = mutableListOf<Long>()
        var alerts = 0
        repeat(3) {
            delays += d.nextDelayMs(true)
            assertNotNull(d.beforeProbe())
            alerts += d.onProbe(false, 30_000).count { it == OutageAction.Alert }
        }
        assertEquals(listOf(5_000L, 15_000L, 30_000L), delays)
        assertEquals(1, alerts)
        assertNull(d.beforeProbe())
        assertEquals(listOf(OutageAction.Ended(10_000, 80_000)), d.onProbe(true, 90_000))
    }

    @Test
    fun toliqUzilishDarhol() {
        val d = OutageDetector()
        assertEquals(listOf(OutageAction.Started(5_000, true)), d.onNetworkLost(5_000))
        assertTrue(d.onNetworkLost(6_000).isEmpty())
        d.reset()
        assertEquals(LinkState.UNKNOWN, d.state)
    }

    @Test
    fun aniqlashVaqti40SoniyadanOshmaydi() {
        // Eng yomon holat: muvaffaqiyatli so'rovdan so'ng darhol uzilish, har so'rov 4 s da tugaydi.
        val d = OutageDetector()
        d.onProbe(true, 0)
        var t = 0L
        while (!d.inOutage) {
            t += d.nextDelayMs(true) + 4_000
            d.onProbe(false, t)
        }
        assertTrue("aniqlash $t ms", t <= 40_000)
    }

    @Test
    fun holatBahosiVaSillqlash() {
        val good = ProbeStats(40, 40, 5, 0, 5)
        assertEquals(Quality.GOOD, qualityOf(LinkState.ONLINE, true, good, SignalLevel.GOOD))
        assertEquals(Quality.FAIR, qualityOf(LinkState.ONLINE, true, good, SignalLevel.POOR))
        assertEquals(Quality.NO_NETWORK, qualityOf(LinkState.ONLINE, false, good, SignalLevel.GOOD))
        val s = QualitySmoother()
        assertEquals(Quality.GOOD, s.next(Quality.GOOD))
        assertEquals(Quality.GOOD, s.next(Quality.FAIR))
        assertEquals(Quality.FAIR, s.next(Quality.FAIR))
        assertEquals(Quality.NO_INTERNET, s.next(Quality.NO_INTERNET))
    }

    @Test
    fun ballHisobi() {
        assertEquals(100, operatorScore(30.0, 10.0, 30, 5, 3600, 0, 0)!!.total)
        assertNull(operatorScore(null, null, null, null, 0, 0, 0))
        assertEquals(70, operatorScore(null, null, null, null, 86_400, 864, 5)!!.stability)
    }

    @Test
    fun joylarXulosasi() {
        val v = placesVerdict(
            listOf(
                PlaceReading("balkon", -80, 40, 20.0, false),
                PlaceReading("yotoqxona", -112, 200, 1.0, false),
                PlaceReading("oshxona", -95, 90, 8.0, false),
            ),
        )!!
        assertEquals("balkon", v.best)
        assertEquals(listOf("yotoqxona"), v.weak)
        assertNull(placesVerdict(listOf(PlaceReading("a", -80, null, null, false))))
    }

    @Test
    fun tashxis() {
        assertEquals(listOf(Finding.AIRPLANE), diagnose(Facts(airplaneMode = true)))
        assertEquals(listOf(Finding.DNS_BROKEN), diagnose(Facts(httpsOk = false, dnsOk = false)))
        assertEquals(listOf(Finding.BALANCE), diagnose(Facts(httpsOk = false, ipOk = false, dnsOk = false)))
        assertEquals(listOf(Finding.DATA_OFF), diagnose(Facts(hasNetwork = false, mobileDataOn = false)))
        assertEquals(listOf(Finding.ALL_OK), diagnose(Facts()))
    }

    @Test
    fun paketVaHisoblagich() {
        val gb = 1L shl 30
        val p = planStatus(10 * gb, 4 * gb, 100, 105)
        assertEquals(6, p.daysLeft)
        assertEquals(gb, p.perDayBytes)
        assertEquals(0L, planStatus(gb, 0, 10, 5).leftBytes)
        assertEquals(50L, counterDelta(100, 150))
        assertEquals(30L, counterDelta(100, 30))
        assertEquals(0L, counterDelta(-1, 500))
        assertEquals("1.5 GB", formatBytes(3 * gb / 2))
    }

    @Test
    fun dnsSorovJavobVaKesh() {
        val query = DnsMessage.query(0x1234, "example.com")
        val q = DnsMessage.question(query)!!
        assertEquals("example.com", q.name)
        assertEquals(1, q.type)
        val nx = DnsMessage.emptyResponse(query, q, 3)
        assertEquals(3, DnsMessage.rcode(nx))
        assertEquals(30, DnsMessage.ttlSeconds(nx))

        // Bitta A yozuvli javob, TTL = 300.
        val answer = byteArrayOf(0xC0.toByte(), 0x0C, 0, 1, 0, 1, 0, 0, 1, 44, 0, 4, 93, -72, -40, 34)
        val response = DnsMessage.emptyResponse(query, q, 0) + answer
        response[7] = 1
        assertEquals(300, DnsMessage.ttlSeconds(response))

        var now = 0L
        val cache = DnsCache(now = { now })
        cache.put(q, response)
        val hit = cache.get(q.copy(id = 7))!!
        assertEquals(7, hit.u16(0))
        now = 301_000
        assertNull(cache.get(q))
    }

    @Test
    fun bloklashRoyxati() {
        val list = BlockList(BlockList.DEFAULT)
        assertTrue(list.matches("ad.DoubleClick.net"))
        assertTrue(!list.matches("doubleclick.net.example.org"))
        assertTrue(!list.matches("google.com"))
        assertEquals(
            listOf("ads.example.com", "track.example.org"),
            BlockList.parse("# izoh\n0.0.0.0 ads.example.com\ntrack.example.org\n127.0.0.1 localhost\n"),
        )
    }

    @Test
    fun ipPaketlari() {
        val a = byteArrayOf(10, 111, -34, 1)
        val b = byteArrayOf(10, 111, -34, 2)
        val payload = DnsMessage.query(1, "kun.uz")
        val packet = buildUdp(a, b, 40000, 53, payload)
        val parsed = parseUdp(packet, packet.size)!!
        assertEquals(53, parsed.dstPort)
        assertEquals(40000, parsed.srcPort)
        assertTrue(payload.contentEquals(parsed.payload))
        assertEquals(0, inetChecksum(packet, 0, 20))
        val udpLen = packet.size - 20
        assertEquals(0, inetChecksum(packet, 20, udpLen, pseudoHeaderSum(packet, 17, udpLen)))

        val reset = buildTcpReset(TcpSyn(a, b, 41000, 853, 999))
        assertEquals(853, reset.u16(20))
        assertEquals(1000, reset.u16(30))
        assertEquals(0, inetChecksum(reset, 20, 20, pseudoHeaderSum(reset, 6, 20)))
        assertNull(parseUdp(reset, reset.size))
    }
}
