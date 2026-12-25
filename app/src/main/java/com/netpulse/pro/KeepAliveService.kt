package com.netpulse.pro

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean

class KeepAliveService : Service() {

    private lateinit var prefs: PrefsStore
    private var workerThread: Thread? = null
    private val running = AtomicBoolean(false)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private var lastNotifUpdateMs = 0L
    private var lastRouterCheckMs = 0L
    private var consecutiveFailures = 0

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsStore(this)
        ensureChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                prefs.keepAliveWantRunning = false
                prefs.appendLog("إيقاف المحرك", "تم إيقاف النبضات يدوياً • الاستهلاك: ${NetworkUtils.formatBytes(AppState.sessionTxBytes + AppState.sessionRxBytes)}")
                stopEngine()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_CONFIG -> {
                updateNotification(force = true)
                if (!running.get() && prefs.keepAliveWantRunning) {
                    startEngine()
                }
                return START_STICKY
            }
            ACTION_START, null -> {
                prefs.keepAliveWantRunning = true
                startFg()
                if (!running.get()) {
                    startEngine()
                }
                return START_STICKY
            }
        }
        return START_STICKY
    }

    private fun startFg() {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "netpulse:keepalive_wake").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {}

        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= 29) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "netpulse:keepalive_wifi").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {}
    }

    private fun releaseLocks() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Exception) {}
        wifiLock = null
    }

    private fun registerNetworkWatcher() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val meta = NetworkUtils.inspectNetwork(this@KeepAliveService)
                    AppState.networkConnected = meta.connected
                    AppState.networkTransport = meta.transportLabel
                    AppState.routerGatewayIp = meta.gatewayIp
                    AppState.detectedRouterDns = meta.primaryDnsIp
                    AppState.notifyChanged()
                }

                override fun onLost(network: Network) {
                    val meta = NetworkUtils.inspectNetwork(this@KeepAliveService)
                    AppState.networkConnected = meta.connected
                    AppState.notifyChanged()
                }
            }
            cm.registerNetworkCallback(req, cb)
            netCallback = cb
        } catch (_: Exception) {}
    }

    private fun unregisterNetworkWatcher() {
        try {
            val cb = netCallback ?: return
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.unregisterNetworkCallback(cb)
        } catch (_: Exception) {}
        netCallback = null
    }

    private fun startEngine() {
        running.set(true)
        AppState.resetSessionStats()
        AppState.keepAliveRunning = true
        AppState.keepAliveStartedAtMs = System.currentTimeMillis()
        consecutiveFailures = 0

        val meta = NetworkUtils.inspectNetwork(this)
        AppState.networkConnected = meta.connected
        AppState.networkTransport = meta.transportLabel
        AppState.routerGatewayIp = meta.gatewayIp
        AppState.detectedRouterDns = meta.primaryDnsIp

        acquireLocks()
        registerNetworkWatcher()
        prefs.appendLog(
            "تشغيل المحرك",
            "${prefs.protocol.label} كل ${prefs.intervalMs}ms • الهدف: ${prefs.targetName}"
        )
        AppState.notifyChanged()

        workerThread = Thread({ runKeepAliveLoop() }, "np-keepalive").apply {
            isDaemon = true
            start()
        }
    }

    private fun runKeepAliveLoop() {
        while (running.get()) {
            val cycleStart = SystemClock.elapsedRealtime()
            val interval = prefs.intervalMs
            val proto = prefs.protocol
            val targetHost = prefs.targetHost
            val targetPort = prefs.targetPort
            val dnsProbeIp = if (AppState.dnsVpnRunning && AppState.dnsActivePrimary.isNotBlank()) {
                AppState.dnsActivePrimary
            } else {
                prefs.dnsPrimary.ifBlank { "1.1.1.1" }
            }

            // Refresh router gateway info periodically (every 10s)
            val now = SystemClock.elapsedRealtime()
            if (now - lastRouterCheckMs > 10_000L) {
                lastRouterCheckMs = now
                val meta = NetworkUtils.inspectNetwork(this)
                AppState.networkConnected = meta.connected
                AppState.networkTransport = meta.transportLabel
                AppState.routerGatewayIp = meta.gatewayIp
                AppState.detectedRouterDns = meta.primaryDnsIp
                if (!meta.gatewayIp.isNullOrBlank()) {
                    AppState.routerPingMs = NetworkUtils.probeRouterGateway(meta.gatewayIp, 700)
                }
            }

            val result: NetworkUtils.ProbeResult = when (proto) {
                KeepAliveProtocol.UDP_DNS -> {
                    NetworkUtils.probeUdpDns(dnsProbeIp, "one.one.one.one", 1800)
                }
                KeepAliveProtocol.TCP_443 -> {
                    NetworkUtils.probeTcp(targetHost, targetPort, 2000)
                }
                KeepAliveProtocol.HTTP_204 -> {
                    NetworkUtils.probeHttp204("connectivitycheck.gstatic.com", 2200)
                }
                KeepAliveProtocol.DUAL -> {
                    val gw = AppState.routerGatewayIp
                    var extraTx = 0L
                    var extraRx = 0L
                    if (!gw.isNullOrBlank()) {
                        val rttGw = NetworkUtils.probeRouterGateway(gw, 650)
                        AppState.routerPingMs = rttGw
                        extraTx = 120L
                        extraRx = if (rttGw >= 0L) 100L else 0L
                    }
                    val netRes = NetworkUtils.probeUdpDns(dnsProbeIp, "one.one.one.one", 1800)
                    NetworkUtils.ProbeResult(
                        ok = netRes.ok,
                        rttMs = netRes.rttMs,
                        txBytes = netRes.txBytes + extraTx,
                        rxBytes = netRes.rxBytes + extraRx
                    )
                }
            }

            if (result.ok) {
                if (consecutiveFailures >= 3) {
                    prefs.appendLog("عودة الاتصال", "استعاد النت الاستجابة (${result.rttMs} ms)")
                }
                consecutiveFailures = 0
                prefs.addTraffic(result.txBytes, result.rxBytes, 1L, 1L, 0L)
            } else {
                consecutiveFailures++
                if (consecutiveFailures == 3) {
                    val source = if (AppState.routerPingMs >= 0L) "برج 3G / رامي ليفي" else "رابط الواي فاي DWR-921"
                    prefs.appendLog("انقطاع لحظي", "فقد 3 نبضات متتالية • السبب المحتمل: $source")
                }
                prefs.addTraffic(result.txBytes, result.rxBytes, 1L, 0L, 1L)
            }

            AppState.recordProbe(result.ok, result.rttMs, result.txBytes, result.rxBytes)
            updateNotification(force = false)

            val elapsed = SystemClock.elapsedRealtime() - cycleStart
            val sleepMs = (interval - elapsed).coerceAtLeast(80L)
            try {
                Thread.sleep(sleepMs)
            } catch (_: InterruptedException) {
                if (!running.get()) break
            }
        }
    }

    private fun stopEngine() {
        running.set(false)
        AppState.keepAliveRunning = false
        try { workerThread?.interrupt() } catch (_: Exception) {}
        workerThread = null
        unregisterNetworkWatcher()
        releaseLocks()
        AppState.notifyChanged()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (prefs.keepAliveWantRunning && prefs.autoRestartOnSwipe) {
            try {
                val restartIntent = Intent(applicationContext, KeepAliveService::class.java).apply {
                    action = ACTION_START
                }
                val pi = PendingIntent.getForegroundService(
                    applicationContext, 99, restartIntent,
                    PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
                )
                val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 1500L, pi)
            } catch (_: Exception) {}
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stopEngine()
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_keepalive),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun updateNotification(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastNotifUpdateMs < 2000L) return
        lastNotifUpdateMs = now
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification())
        } catch (_: Exception) {}
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 2,
            Intent(this, KeepAliveService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pingStr = if (AppState.lastPingMs >= 0L) "${AppState.lastPingMs} ms" else "جاري الفحص..."
        val dataStr = NetworkUtils.formatBytes(AppState.sessionTxBytes + AppState.sessionRxBytes)
        val dnsPart = if (AppState.dnsVpnRunning) " • DNS: ${AppState.dnsActiveName}" else ""
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_pulse)
            .setContentTitle("النت نشط • $pingStr")
            .setContentText("الصرف: $dataStr • كل ${prefs.intervalMs}ms$dnsPart")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null, "إيقاف", stopIntent).build())
            .build()
    }

    companion object {
        const val CHANNEL_ID = "netpulse_keepalive"
        const val NOTIF_ID = 1001
        const val ACTION_START = "com.netpulse.pro.KA_START"
        const val ACTION_STOP = "com.netpulse.pro.KA_STOP"
        const val ACTION_REFRESH_CONFIG = "com.netpulse.pro.KA_REFRESH"

        fun start(context: Context) {
            val intent = Intent(context, KeepAliveService::class.java).setAction(ACTION_START)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, KeepAliveService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }

        fun refreshConfig(context: Context) {
            if (AppState.keepAliveRunning) {
                val intent = Intent(context, KeepAliveService::class.java).setAction(ACTION_REFRESH_CONFIG)
                context.startService(intent)
            }
        }
    }
}
