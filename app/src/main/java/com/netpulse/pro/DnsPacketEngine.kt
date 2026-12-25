package com.netpulse.pro

import java.util.Locale

object DnsPacketEngine {

    private var ipIdCounter = 1

    data class CacheEntry(
        val response: ByteArray,
        val expiresAtMs: Long
    )

    private val cache = object : LinkedHashMap<String, CacheEntry>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean {
            return size > 256
        }
    }

    @Synchronized
    fun clearCache() {
        cache.clear()
    }

    @Synchronized
    fun getCached(key: String): ByteArray? {
        val entry = cache[key] ?: return null
        if (System.currentTimeMillis() > entry.expiresAtMs) {
            cache.remove(key)
            return null
        }
        return entry.response.copyOf()
    }

    @Synchronized
    fun putCache(key: String, response: ByteArray) {
        if (response.size < 12 || response.size > 1400) return
        val rcode = response[3].toInt() and 0x0F
        if (rcode != 0) return // cache NOERROR only
        val ttlSec = parseMinAnswerTtl(response).coerceIn(20, 300)
        cache[key] = CacheEntry(response.copyOf(), System.currentTimeMillis() + ttlSec * 1000L)
    }

    fun extractQuestionKey(dns: ByteArray, offset: Int, len: Int): String? {
        if (len < 17) return null
        val qdCount = readU16(dns, offset + 4)
        if (qdCount != 1) return null
        val end = offset + len
        var pos = offset + 12
        val sb = StringBuilder(48)
        var safety = 0
        while (pos < end && safety++ < 64) {
            val l = dns[pos].toInt() and 0xFF
            if (l == 0) {
                pos++
                break
            }
            if ((l and 0xC0) != 0) return null
            pos++
            if (pos + l > end) return null
            if (sb.isNotEmpty()) sb.append('.')
            for (i in 0 until l) {
                sb.append((dns[pos + i].toInt() and 0xFF).toChar())
            }
            pos += l
        }
        if (pos + 4 > end) return null
        val qtype = readU16(dns, pos)
        val qclass = readU16(dns, pos + 2)
        return "${sb.toString().lowercase(Locale.US)}:$qtype:$qclass"
    }

    private fun parseMinAnswerTtl(dns: ByteArray): Int {
        return try {
            val anCount = readU16(dns, 6)
            if (anCount <= 0) return 45
            var pos = 12
            // Skip question section
            val qdCount = readU16(dns, 4)
            repeat(qdCount) {
                while (pos < dns.size) {
                    val l = dns[pos].toInt() and 0xFF
                    if (l == 0) {
                        pos++
                        break
                    }
                    if ((l and 0xC0) == 0xC0) {
                        pos += 2
                        break
                    }
                    pos += l + 1
                }
                pos += 4 // QTYPE + QCLASS
            }
            var minTtl = Int.MAX_VALUE
            repeat(anCount.coerceAtMost(8)) {
                if (pos >= dns.size) return@repeat
                val first = dns[pos].toInt() and 0xFF
                if ((first and 0xC0) == 0xC0) {
                    pos += 2
                } else {
                    while (pos < dns.size) {
                        val l = dns[pos].toInt() and 0xFF
                        if (l == 0) {
                            pos++
                            break
                        }
                        if ((l and 0xC0) == 0xC0) {
                            pos += 2
                            break
                        }
                        pos += l + 1
                    }
                }
                if (pos + 10 > dns.size) return@repeat
                val ttl = readU32(dns, pos + 4).toInt()
                val rdLen = readU16(dns, pos + 8)
                if (ttl in 1 until minTtl) minTtl = ttl
                pos += 10 + rdLen
            }
            if (minTtl == Int.MAX_VALUE) 45 else minTtl
        } catch (_: Exception) {
            45
        }
    }

    fun buildUdpDnsResponse(
        origPkt: ByteArray,
        ihl: Int,
        origSrcPort: Int,
        origDstPort: Int,
        dnsResp: ByteArray
    ): ByteArray {
        val udpLen = 8 + dnsResp.size
        val totalLen = 20 + udpLen
        val out = ByteArray(totalLen)

        // IPv4 Header
        out[0] = 0x45
        out[1] = 0x00
        writeU16(out, 2, totalLen)
        val id = (ipIdCounter++) and 0xFFFF
        writeU16(out, 4, id)
        out[6] = 0x40
        out[7] = 0x00
        out[8] = 64
        out[9] = 17 // UDP
        out[10] = 0
        out[11] = 0
        // Swap src and dst IP
        System.arraycopy(origPkt, 16, out, 12, 4)
        System.arraycopy(origPkt, 12, out, 16, 4)
        writeU16(out, 10, ipHeaderChecksum(out, 20))

        // UDP Header
        writeU16(out, 20, origDstPort)
        writeU16(out, 22, origSrcPort)
        writeU16(out, 24, udpLen)
        writeU16(out, 26, 0)

        // DNS Payload
        System.arraycopy(dnsResp, 0, out, 28, dnsResp.size)

        val udpSum = transportChecksum(out, 12, 16, 17, 20, udpLen)
        writeU16(out, 26, if (udpSum == 0) 0xFFFF else udpSum)
        return out
    }

    fun buildTcpRstResponse(origPkt: ByteArray, totalLen: Int, ihl: Int): ByteArray? {
        if (totalLen < ihl + 20) return null
        val srcPort = readU16(origPkt, ihl)
        val dstPort = readU16(origPkt, ihl + 2)
        val seqNum = readU32(origPkt, ihl + 4)
        val ackNum = readU32(origPkt, ihl + 8)
        val dataOffset = ((origPkt[ihl + 12].toInt() and 0xFF) ushr 4) * 4
        if (dataOffset < 20 || ihl + dataOffset > totalLen) return null
        val flags = origPkt[ihl + 13].toInt() and 0xFF
        if ((flags and 0x04) != 0) return null // Already RST

        val isSyn = (flags and 0x02) != 0
        val isFin = (flags and 0x01) != 0
        val isAck = (flags and 0x10) != 0
        val payloadLen = (totalLen - ihl - dataOffset).coerceAtLeast(0)

        val replySeq: Long
        val replyAck: Long
        val replyFlags: Int
        if (isAck) {
            replySeq = ackNum
            replyAck = 0L
            replyFlags = 0x04 // RST
        } else {
            replySeq = 0L
            replyAck = (seqNum + payloadLen + (if (isSyn) 1L else 0L) + (if (isFin) 1L else 0L)) and 0xFFFFFFFFL
            replyFlags = 0x14 // RST + ACK
        }

        val out = ByteArray(40)
        // IPv4 Header (20B)
        out[0] = 0x45
        out[1] = 0x00
        writeU16(out, 2, 40)
        writeU16(out, 4, (ipIdCounter++) and 0xFFFF)
        out[6] = 0x40
        out[7] = 0x00
        out[8] = 64
        out[9] = 6 // TCP
        System.arraycopy(origPkt, 16, out, 12, 4)
        System.arraycopy(origPkt, 12, out, 16, 4)
        writeU16(out, 10, ipHeaderChecksum(out, 20))

        // TCP Header (20B)
        writeU16(out, 20, dstPort)
        writeU16(out, 22, srcPort)
        writeU32(out, 24, replySeq)
        writeU32(out, 28, replyAck)
        out[32] = 0x50 // data offset 5 (20 bytes)
        out[33] = replyFlags.toByte()
        writeU16(out, 34, 0) // window
        writeU16(out, 36, 0) // checksum
        writeU16(out, 38, 0) // urgent ptr

        val tcpSum = transportChecksum(out, 12, 16, 6, 20, 20)
        writeU16(out, 36, tcpSum)
        return out
    }

    fun readU16(b: ByteArray, off: Int): Int {
        return ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
    }

    fun readU32(b: ByteArray, off: Int): Long {
        return ((b[off].toLong() and 0xFF) shl 24) or
            ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or
            (b[off + 3].toLong() and 0xFF)
    }

    private fun writeU16(b: ByteArray, off: Int, v: Int) {
        b[off] = ((v ushr 8) and 0xFF).toByte()
        b[off + 1] = (v and 0xFF).toByte()
    }

    private fun writeU32(b: ByteArray, off: Int, v: Long) {
        b[off] = ((v ushr 24) and 0xFF).toByte()
        b[off + 1] = ((v ushr 16) and 0xFF).toByte()
        b[off + 2] = ((v ushr 8) and 0xFF).toByte()
        b[off + 3] = (v and 0xFF).toByte()
    }

    private fun ipHeaderChecksum(buf: ByteArray, len: Int): Int {
        var sum = 0
        var i = 0
        while (i < len) {
            sum += readU16(buf, i)
            i += 2
        }
        while ((sum ushr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        return sum.inv() and 0xFFFF
    }

    private fun transportChecksum(
        buf: ByteArray,
        srcIpOff: Int,
        dstIpOff: Int,
        proto: Int,
        payloadOff: Int,
        payloadLen: Int
    ): Int {
        var sum = 0
        sum += readU16(buf, srcIpOff)
        sum += readU16(buf, srcIpOff + 2)
        sum += readU16(buf, dstIpOff)
        sum += readU16(buf, dstIpOff + 2)
        sum += proto
        sum += payloadLen

        var i = payloadOff
        val end = payloadOff + payloadLen
        while (i + 1 < end) {
            sum += readU16(buf, i)
            i += 2
        }
        if (i < end) {
            sum += (buf[i].toInt() and 0xFF) shl 8
        }
        while ((sum ushr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        return sum.inv() and 0xFFFF
    }
}
