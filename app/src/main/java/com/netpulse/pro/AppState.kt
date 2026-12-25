package com.netpulse.pro

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

object AppState {

    interface Listener {
        fun onStateUpdated()
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<Listener>()

    @Volatile var keepAliveRunning: Boolean = false
    @Volatile var keepAliveStartedAtMs: Long = 0L
    @Volatile var lastPingMs: Long = -1L
    @Volatile var prevPingMs: Long = -1L
    @Volatile var minPingMs: Long = Long.MAX_VALUE
    @Volatile var avgPingMs: Long = -1L
    @Volatile var jitterMs: Long = 0L
    @Volatile var routerPingMs: Long = -1L
    @Volatile var routerGatewayIp: String? = null
    @Volatile var detectedRouterDns: String? = null
    @Volatile var networkTransport: String = "Wi-Fi"
    @Volatile var networkConnected: Boolean = true

    @Volatile var sessionTxBytes: Long = 0L
    @Volatile var sessionRxBytes: Long = 0L
    @Volatile var sessionSent: Long = 0L
    @Volatile var sessionOk: Long = 0L
    @Volatile var sessionFailed: Long = 0L

    @Volatile var dnsVpnRunning: Boolean = false
    @Volatile var dnsActiveName: String = ""
    @Volatile var dnsActivePrimary: String = ""
    @Volatile var dnsActiveSecondary: String = ""
    @Volatile var dnsActiveDot: String = ""
    @Volatile var dnsQueriesTotal: Long = 0L
    @Volatile var dnsCacheHits: Long = 0L

    @Volatile var pingHistory: List<Long> = emptyList()
    private val historyRing = ArrayDeque<Long>(48)
    private var sumOkPing: Long = 0L
    private var sumOkCount: Long = 0L
    private var jitterAccum: Long = 0L
    private var jitterCount: Long = 0L

    fun addListener(l: Listener) {
        if (!listeners.contains(l)) listeners.add(l)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    fun notifyChanged() {
        mainHandler.post {
            for (l in listeners) {
                try { l.onStateUpdated() } catch (_: Exception) {}
            }
        }
    }

    @Synchronized
    fun resetSessionStats() {
        lastPingMs = -1L
        prevPingMs = -1L
        minPingMs = Long.MAX_VALUE
        avgPingMs = -1L
        jitterMs = 0L
        routerPingMs = -1L
        sessionTxBytes = 0L
        sessionRxBytes = 0L
        sessionSent = 0L
        sessionOk = 0L
        sessionFailed = 0L
        sumOkPing = 0L
        sumOkCount = 0L
        jitterAccum = 0L
        jitterCount = 0L
        historyRing.clear()
        pingHistory = emptyList()
    }

    @Synchronized
    fun recordProbe(ok: Boolean, rttMs: Long, tx: Long, rx: Long) {
        sessionTxBytes += tx
        sessionRxBytes += rx
        sessionSent += 1L
        if (ok && rttMs >= 0L) {
            sessionOk += 1L
            if (prevPingMs >= 0L) {
                jitterAccum += abs(rttMs - prevPingMs)
                jitterCount++
                jitterMs = jitterAccum / jitterCount
            }
            prevPingMs = rttMs
            lastPingMs = rttMs
            if (rttMs < minPingMs) minPingMs = rttMs
            sumOkPing += rttMs
            sumOkCount += 1L
            avgPingMs = sumOkPing / sumOkCount
            historyRing.addLast(rttMs)
        } else {
            sessionFailed += 1L
            lastPingMs = -1L
            historyRing.addLast(-1L)
        }
        while (historyRing.size > 44) historyRing.removeFirst()
        pingHistory = historyRing.toList()
        notifyChanged()
    }

    @Synchronized
    fun recordDnsTraffic(tx: Long, rx: Long) {
        sessionTxBytes += tx
        sessionRxBytes += rx
    }
}
