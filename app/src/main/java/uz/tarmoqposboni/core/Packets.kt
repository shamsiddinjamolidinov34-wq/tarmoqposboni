package uz.tarmoqposboni.core

class UdpPacket(val srcIp: ByteArray, val dstIp: ByteArray, val srcPort: Int, val dstPort: Int, val payload: ByteArray)

class TcpSyn(val srcIp: ByteArray, val dstIp: ByteArray, val srcPort: Int, val dstPort: Int, val seq: Long)

/** Internet nazorat yig'indisi (RFC 1071). */
fun inetChecksum(data: ByteArray, from: Int, length: Int, initial: Long = 0L): Int {
    var sum = initial
    var i = from
    val end = from + length
    while (i + 1 < end) {
        sum += data.u16(i)
        i += 2
    }
    if (i < end) sum += (data[i].toInt() and 0xFF) shl 8
    while (sum shr 16 != 0L) sum = (sum and 0xFFFF) + (sum shr 16)
    return (sum.inv() and 0xFFFF).toInt()
}

private fun ipHeaderLength(b: ByteArray, len: Int, protocol: Int): Int {
    if (len < 20 || (b[0].toInt() shr 4) and 0xF != 4) return -1
    val ihl = (b[0].toInt() and 0xF) * 4
    if (ihl < 20 || len < ihl + 8 || (b[9].toInt() and 0xFF) != protocol) return -1
    if (b.u16(6) and 0x3FFF != 0) return -1 // bo'laklangan paket
    return ihl
}

fun parseUdp(b: ByteArray, len: Int): UdpPacket? {
    val h = ipHeaderLength(b, len, 17)
    if (h < 0) return null
    val udpLen = b.u16(h + 4)
    if (udpLen < 8 || h + udpLen > len) return null
    return UdpPacket(
        b.copyOfRange(12, 16), b.copyOfRange(16, 20), b.u16(h), b.u16(h + 2), b.copyOfRange(h + 8, h + udpLen),
    )
}

fun parseTcpSyn(b: ByteArray, len: Int): TcpSyn? {
    val h = ipHeaderLength(b, len, 6)
    if (h < 0 || len < h + 20) return null
    if (b[h + 13].toInt() and 0x12 != 0x02) return null // faqat SYN
    val seq = (b.u16(h + 4).toLong() shl 16) or b.u16(h + 6).toLong()
    return TcpSyn(b.copyOfRange(12, 16), b.copyOfRange(16, 20), b.u16(h), b.u16(h + 2), seq)
}

private fun ipPacket(src: ByteArray, dst: ByteArray, protocol: Int, bodyLength: Int): ByteArray {
    val p = ByteArray(20 + bodyLength)
    p[0] = 0x45
    p.put16(2, p.size)
    p.put16(6, 0x4000)
    p[8] = 64
    p[9] = protocol.toByte()
    src.copyInto(p, 12)
    dst.copyInto(p, 16)
    p.put16(10, inetChecksum(p, 0, 20))
    return p
}

internal fun pseudoHeaderSum(p: ByteArray, protocol: Int, length: Int): Long =
    (p.u16(12) + p.u16(14) + p.u16(16) + p.u16(18) + protocol + length).toLong()

fun buildUdp(src: ByteArray, dst: ByteArray, srcPort: Int, dstPort: Int, payload: ByteArray): ByteArray {
    val udpLen = 8 + payload.size
    val p = ipPacket(src, dst, 17, udpLen)
    p.put16(20, srcPort)
    p.put16(22, dstPort)
    p.put16(24, udpLen)
    payload.copyInto(p, 28)
    val sum = inetChecksum(p, 20, udpLen, pseudoHeaderSum(p, 17, udpLen))
    p.put16(26, if (sum == 0) 0xFFFF else sum)
    return p
}

/** TCP orqali kelgan DNS/DoT urinishiga darhol rad javobi (tizim kutib qolmasligi uchun). */
fun buildTcpReset(syn: TcpSyn): ByteArray {
    val p = ipPacket(syn.dstIp, syn.srcIp, 6, 20)
    p.put16(20, syn.dstPort)
    p.put16(22, syn.srcPort)
    val ack = (syn.seq + 1) and 0xFFFFFFFFL
    p.put16(28, (ack shr 16).toInt())
    p.put16(30, (ack and 0xFFFF).toInt())
    p[32] = 0x50
    p[33] = 0x14 // RST + ACK
    p.put16(36, inetChecksum(p, 20, 20, pseudoHeaderSum(p, 6, 20)))
    return p
}
