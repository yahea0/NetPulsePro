package com.netpulse.pro

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

object NetworkUtils {

    private val txSeq = AtomicInteger(100)

    data class NetworkMeta(
        val connected: Boolean,
        val transportLabel: String,
        val gatewayIp: String?,
        val primaryDnsIp: String?
    )

    fun inspectNetwork(context: Context): NetworkMeta {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val active = cm.activeNetwork
            val caps = if (active != null) cm.getNetworkCapabilities(active) else null
            val connected = caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val label = when {
                caps == null -> "غير متصل"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "بيانات"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "إيثرنت"
                else -> "متصل"
            }

            // Pick underlying physical network (skip TUN VPN when inspecting router gateway/DNS)
            var physLp = if (active != null && caps != null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                cm.getLinkProperties(active)
            } else null

            if (physLp == null) {
                @Suppress("DEPRECATION")
                for (net in cm.allNetworks) {
                    val c = cm.getNetworkCapabilities(net) ?: continue
                    if (!c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                        (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                            c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
                    ) {
                        physLp = cm.getLinkProperties(net)
                        break
                    }
                }
            }

            val gw = physLp?.routes
                ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
                ?.gateway?.hostAddress

            val dns = physLp?.dnsServers
                ?.firstOrNull { it is Inet4Address && it.hostAddress != "10.99.99.1" }
                ?.hostAddress

            NetworkMeta(connected, label, gw, dns)
        } catch (_: Exception) {
            NetworkMeta(false, "غير معروف", null, null)
        }
    }

    fun buildDnsQuery(domain: String): Pair<Int, ByteArray> {
        val txId = txSeq.incrementAndGet() and 0xFFFF
        val out = ByteArrayOutputStream(64)
        out.write((txId ushr 8) and 0xFF)
        out.write(txId and 0xFF)
        // Flags: standard query, RD=1
        out.write(0x01)
        out.write(0x00)
        // QDCOUNT = 1
        out.write(0x00)
        out.write(0x01)
        // ANCOUNT, NSCOUNT, ARCOUNT = 0
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)

        for (label in domain.split('.')) {
            if (label.isNotEmpty() && label.length <= 63) {
                val bytes = label.toByteArray(Charsets.US_ASCII)
                out.write(bytes.size)
                out.write(bytes)
            }
        }
        out.write(0x00) // terminator
        out.write(0x00); out.write(0x01) // QTYPE A
        out.write(0x00); out.write(0x01) // QCLASS IN
        return txId to out.toByteArray()
    }

    data class ProbeResult(
        val ok: Boolean,
        val rttMs: Long,
        val txBytes: Long,
        val rxBytes: Long
    )

    fun probeUdpDns(serverIp: String, domain: String = "one.one.one.one", timeoutMs: Int = 1800): ProbeResult {
        val (txId, query) = buildDnsQuery(domain)
        val wireTx = 28L + query.size.toLong() // IPv4 (20) + UDP (8) + payload
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket()
            socket.soTimeout = timeoutMs
            val addr = InetAddress.getByName(serverIp)
            val sendPkt = DatagramPacket(query, query.size, addr, 53)
            val recvBuf = ByteArray(512)
            val recvPkt = DatagramPacket(recvBuf, recvBuf.size)
            val start = System.nanoTime()
            socket.send(sendPkt)
            socket.receive(recvPkt)
            val elapsedMs = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
            val len = recvPkt.length
            val wireRx = 28L + len.toLong()
            if (len >= 12) {
                val rxId = ((recvBuf[0].toInt() and 0xFF) shl 8) or (recvBuf[1].toInt() and 0xFF)
                val isResp = (recvBuf[2].toInt() and 0x80) != 0
                val rcode = recvBuf[3].toInt() and 0x0F
                if (rxId == txId && isResp && (rcode == 0 || rcode == 3)) {
                    return ProbeResult(true, elapsedMs, wireTx, wireRx)
                }
            }
            ProbeResult(false, -1L, wireTx, wireRx)
        } catch (_: Exception) {
            ProbeResult(false, -1L, wireTx, 0L)
        } finally {
            try { socket?.close() } catch (_: Exception) {}
        }
    }

    fun probeTcp(host: String, port: Int, timeoutMs: Int = 2000): ProbeResult {
        var socket: Socket? = null
        return try {
            socket = Socket()
            socket.tcpNoDelay = true
            val start = System.nanoTime()
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            val elapsedMs = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
            // SYN + ACK + FIN (~120 tx / 100 rx IP+TCP headers)
            ProbeResult(true, elapsedMs, 120L, 100L)
        } catch (_: Exception) {
            ProbeResult(false, -1L, 100L, 0L)
        } finally {
            try { socket?.close() } catch (_: Exception) {}
        }
    }

    fun probeRouterGateway(gatewayIp: String, timeoutMs: Int = 900): Long {
        val ports = intArrayOf(80, 53, 443)
        for (p in ports) {
            val res = probeTcp(gatewayIp, p, timeoutMs)
            if (res.ok) return res.rttMs
        }
        return -1L
    }

    fun probeHttp204(host: String = "connectivitycheck.gstatic.com", timeoutMs: Int = 2400): ProbeResult {
        val req = ("HEAD /generate_204 HTTP/1.1\r\n" +
            "Host: $host\r\n" +
            "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
        var socket: Socket? = null
        return try {
            socket = Socket()
            socket.tcpNoDelay = true
            socket.soTimeout = timeoutMs
            val start = System.nanoTime()
            socket.connect(InetSocketAddress(host, 80), timeoutMs)
            val out = socket.getOutputStream()
            out.write(req)
            out.flush()
            val inp = socket.getInputStream()
            val buf = ByteArray(256)
            val n = inp.read(buf)
            val elapsedMs = ((System.nanoTime() - start) / 1_000_000L).coerceAtLeast(1L)
            val tx = 160L + req.size.toLong()
            val rx = 160L + (if (n > 0) n.toLong() else 0L)
            val status = if (n > 0) String(buf, 0, n, Charsets.US_ASCII) else ""
            val ok = status.contains("204") || status.contains("200") || status.contains("301")
            ProbeResult(ok, if (ok) elapsedMs else -1L, tx, rx)
        } catch (_: Exception) {
            ProbeResult(false, -1L, 160L + req.size.toLong(), 0L)
        } finally {
            try { socket?.close() } catch (_: Exception) {}
        }
    }

    fun formatBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        return when {
            b < 1024L -> "$b B"
            b < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", b / 1024.0)
            b < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f MB", b / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
        }
    }

    fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0) String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }

    fun formatTime(tsMs: Long): String {
        return SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(tsMs))
    }

    fun estimateBytesPerHour(protocol: KeepAliveProtocol, intervalMs: Long): Long {
        val reqPerHour = 3_600_000.0 / intervalMs.coerceAtLeast(250L).toDouble()
        val avgBytesPerReq = when (protocol) {
            KeepAliveProtocol.UDP_DNS -> 124.0
            KeepAliveProtocol.TCP_443 -> 220.0
            KeepAliveProtocol.HTTP_204 -> 520.0
            KeepAliveProtocol.DUAL -> 344.0
        }
        return (reqPerHour * avgBytesPerReq).toLong()
    }

    fun computeJitter(samples: List<Long>): Long {
        if (samples.size < 2) return 0L
        var diffSum = 0L
        var count = 0
        for (i in 1 until samples.size) {
            val a = samples[i - 1]
            val b = samples[i]
            if (a >= 0 && b >= 0) {
                diffSum += abs(b - a)
                count++
            }
        }
        return if (count == 0) 0L else diffSum / count
    }
}
