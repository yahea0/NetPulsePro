package com.netpulse.pro

import android.content.Context
import android.content.SharedPreferences
import java.util.Calendar

class PrefsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("netpulse_prefs", Context.MODE_PRIVATE)

    @Synchronized
    private fun todayKey(): String {
        val c = Calendar.getInstance()
        return "${c.get(Calendar.YEAR)}-${c.get(Calendar.MONTH) + 1}-${c.get(Calendar.DAY_OF_MONTH)}"
    }

    var intervalMs: Long
        get() = prefs.getLong(KEY_INTERVAL, 1000L).coerceIn(250L, 60000L)
        set(value) = prefs.edit().putLong(KEY_INTERVAL, value.coerceIn(250L, 60000L)).apply()

    var protocol: KeepAliveProtocol
        get() = KeepAliveProtocol.fromCode(prefs.getString(KEY_PROTO, KeepAliveProtocol.UDP_DNS.code))
        set(value) = prefs.edit().putString(KEY_PROTO, value.code).apply()

    var targetHost: String
        get() = prefs.getString(KEY_TARGET_HOST, "1.1.1.1") ?: "1.1.1.1"
        set(value) = prefs.edit().putString(KEY_TARGET_HOST, value).apply()

    var targetName: String
        get() = prefs.getString(KEY_TARGET_NAME, "Cloudflare Edge") ?: "Cloudflare Edge"
        set(value) = prefs.edit().putString(KEY_TARGET_NAME, value).apply()

    var targetPort: Int
        get() = prefs.getInt(KEY_TARGET_PORT, 443)
        set(value) = prefs.edit().putInt(KEY_TARGET_PORT, value).apply()

    var keepAliveWantRunning: Boolean
        get() = prefs.getBoolean(KEY_KA_WANT, false)
        set(value) = prefs.edit().putBoolean(KEY_KA_WANT, value).apply()

    var bootAutoStart: Boolean
        get() = prefs.getBoolean(KEY_BOOT_AUTO, true)
        set(value) = prefs.edit().putBoolean(KEY_BOOT_AUTO, value).apply()

    var autoRestartOnSwipe: Boolean
        get() = prefs.getBoolean(KEY_AUTO_RESTART, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_RESTART, value).apply()

    var dnsWantActive: Boolean
        get() = prefs.getBoolean(KEY_DNS_WANT, false)
        set(value) = prefs.edit().putBoolean(KEY_DNS_WANT, value).apply()

    var dnsName: String
        get() = prefs.getString(KEY_DNS_NAME, "Cloudflare") ?: "Cloudflare"
        set(value) = prefs.edit().putString(KEY_DNS_NAME, value).apply()

    var dnsPrimary: String
        get() = prefs.getString(KEY_DNS_PRIMARY, "1.1.1.1") ?: "1.1.1.1"
        set(value) = prefs.edit().putString(KEY_DNS_PRIMARY, value).apply()

    var dnsSecondary: String
        get() = prefs.getString(KEY_DNS_SECONDARY, "1.0.0.1") ?: "1.0.0.1"
        set(value) = prefs.edit().putString(KEY_DNS_SECONDARY, value).apply()

    var dnsDotHost: String
        get() = prefs.getString(KEY_DNS_DOT, "one.one.one.one") ?: "one.one.one.one"
        set(value) = prefs.edit().putString(KEY_DNS_DOT, value).apply()

    @Synchronized
    fun getTotalTx(): Long = prefs.getLong(KEY_TOTAL_TX, 0L)

    @Synchronized
    fun getTotalRx(): Long = prefs.getLong(KEY_TOTAL_RX, 0L)

    @Synchronized
    fun getTodayBytes(): Long {
        val savedDay = prefs.getString(KEY_TODAY_DATE, "")
        val nowDay = todayKey()
        return if (savedDay == nowDay) prefs.getLong(KEY_TODAY_BYTES, 0L) else 0L
    }

    @Synchronized
    fun getTotalSent(): Long = prefs.getLong(KEY_TOTAL_SENT, 0L)

    @Synchronized
    fun getTotalOk(): Long = prefs.getLong(KEY_TOTAL_OK, 0L)

    @Synchronized
    fun getTotalFailed(): Long = prefs.getLong(KEY_TOTAL_FAIL, 0L)

    @Synchronized
    fun addTraffic(deltaTx: Long, deltaRx: Long, sentDelta: Long, okDelta: Long, failDelta: Long) {
        val nowDay = todayKey()
        val prevDay = prefs.getString(KEY_TODAY_DATE, "")
        val prevToday = if (prevDay == nowDay) prefs.getLong(KEY_TODAY_BYTES, 0L) else 0L
        prefs.edit()
            .putLong(KEY_TOTAL_TX, getTotalTx() + deltaTx)
            .putLong(KEY_TOTAL_RX, getTotalRx() + deltaRx)
            .putString(KEY_TODAY_DATE, nowDay)
            .putLong(KEY_TODAY_BYTES, prevToday + deltaTx + deltaRx)
            .putLong(KEY_TOTAL_SENT, getTotalSent() + sentDelta)
            .putLong(KEY_TOTAL_OK, getTotalOk() + okDelta)
            .putLong(KEY_TOTAL_FAIL, getTotalFailed() + failDelta)
            .apply()
    }

    @Synchronized
    fun resetAllCounters() {
        prefs.edit()
            .putLong(KEY_TOTAL_TX, 0L)
            .putLong(KEY_TOTAL_RX, 0L)
            .putLong(KEY_TODAY_BYTES, 0L)
            .putString(KEY_TODAY_DATE, todayKey())
            .putLong(KEY_TOTAL_SENT, 0L)
            .putLong(KEY_TOTAL_OK, 0L)
            .putLong(KEY_TOTAL_FAIL, 0L)
            .apply()
    }

    @Synchronized
    fun getLogs(): List<LogEntry> {
        val raw = prefs.getString(KEY_LOGS, "") ?: ""
        if (raw.isEmpty()) return emptyList()
        return raw.split("\n").mapNotNull { line ->
            val parts = line.split("|", limit = 3)
            if (parts.size == 3) {
                val ts = parts[0].toLongOrNull() ?: return@mapNotNull null
                LogEntry(ts, parts[1], parts[2])
            } else null
        }
    }

    @Synchronized
    fun appendLog(title: String, detail: String) {
        val safeTitle = title.replace("|", "/").replace("\n", " ").take(60)
        val safeDetail = detail.replace("|", "/").replace("\n", " ").take(120)
        val newLine = "${System.currentTimeMillis()}|$safeTitle|$safeDetail"
        val existing = (prefs.getString(KEY_LOGS, "") ?: "")
            .split("\n")
            .filter { it.isNotBlank() }
        val updated = (listOf(newLine) + existing).take(120).joinToString("\n")
        prefs.edit().putString(KEY_LOGS, updated).apply()
    }

    @Synchronized
    fun clearLogs() {
        prefs.edit().remove(KEY_LOGS).apply()
    }

    companion object {
        private const val KEY_INTERVAL = "interval_ms"
        private const val KEY_PROTO = "proto"
        private const val KEY_TARGET_HOST = "target_host"
        private const val KEY_TARGET_NAME = "target_name"
        private const val KEY_TARGET_PORT = "target_port"
        private const val KEY_KA_WANT = "ka_want_running"
        private const val KEY_BOOT_AUTO = "boot_auto"
        private const val KEY_AUTO_RESTART = "auto_restart"
        private const val KEY_DNS_WANT = "dns_want"
        private const val KEY_DNS_NAME = "dns_name"
        private const val KEY_DNS_PRIMARY = "dns_primary"
        private const val KEY_DNS_SECONDARY = "dns_secondary"
        private const val KEY_DNS_DOT = "dns_dot"
        private const val KEY_TOTAL_TX = "total_tx"
        private const val KEY_TOTAL_RX = "total_rx"
        private const val KEY_TODAY_DATE = "today_date"
        private const val KEY_TODAY_BYTES = "today_bytes"
        private const val KEY_TOTAL_SENT = "total_sent"
        private const val KEY_TOTAL_OK = "total_ok"
        private const val KEY_TOTAL_FAIL = "total_fail"
        private const val KEY_LOGS = "event_logs"
    }
}
