package com.netpulse.pro

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class DnsVpnService : VpnService() {

    private var tunInterface: ParcelFileDescriptor? = null
    private var readerThread: Thread? = null
    private var workerPool: ExecutorService? = null
    private val running = AtomicBoolean(false)
    private val writeLock = Any()

    @Volatile private var primaryDns = "1.1.1.1"
    @Volatile private var secondaryDns = "1.0.0.1"
    @Volatile private var dnsName = "Cloudflare"
    @Volatile private var dotHost = ""

    private lateinit var prefs: PrefsStore

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsStore(this)
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                prefs.dnsWantActive = false
                prefs.appendLog("إيقاف DNS", "تم إيقاف نفق DNS المحلي ($dnsName)")
                stopTunnel()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                val newName = intent?.getStringExtra(EXTRA_NAME) ?: prefs.dnsName
                val newPrimary = intent?.getStringExtra(EXTRA_PRIMARY) ?: prefs.dnsPrimary
                val newSecondary = intent?.getStringExtra(EXTRA_SECONDARY) ?: prefs.dnsSecondary
                val newDot = intent?.getStringExtra(EXTRA_DOT) ?: prefs.dnsDotHost

                val switched = (newPrimary != primaryDns || newSecondary != secondaryDns)
                dnsName = newName
                primaryDns = newPrimary
                secondaryDns = newSecondary
                dotHost = newDot

                prefs.dnsName = newName
                prefs.dnsPrimary = newPrimary
                prefs.dnsSecondary = newSecondary
                prefs.dnsDotHost = newDot
                prefs.dnsWantActive = true

                if (switched) DnsPacketEngine.clearCache()

                startFg()
                updateAppState(true)

                if (!running.get()) {
                    startTunnel()
                } else {
                    prefs.appendLog("تبديل DNS فوري", "$dnsName ($primaryDns)")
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

    private fun startTunnel() {
        try {
            val builder = Builder()
                .setSession("NetPulse DNS")
                .setMtu(1500)
                .addAddress("10.99.99.2", 32)
                .addDnsServer("10.99.99.1")
                .addRoute("10.99.99.1", 32)
                .allowFamily(OsConstants.AF_INET)
                .allowFamily(OsConstants.AF_INET6)
                .allowBypass()
                .setBlocking(true)

            try {
                builder.addDisallowedApplication(packageName)
            } catch (_: Exception) {}

            tunInterface = builder.establish()
            if (tunInterface == null) {
                prefs.dnsWantActive = false
                updateAppState(false)
                prefs.appendLog("تعذر تفعيل DNS", "لم يتم منح صلاحية VPN من النظام")
                stopSelf()
                return
            }

            running.set(true)
            workerPool = Executors.newFixedThreadPool(6)
            updateAppState(true)
            prefs.appendLog("تفعيل DNS", "$dnsName ($primaryDns / $secondaryDns)")

            val pfd = tunInterface ?: return
            readerThread = Thread({ runPacketLoop(pfd) }, "np-dns-tun").apply {
                isDaemon = true
                priority = Thread.MAX_PRIORITY - 1
                start()
            }
        } catch (e: Exception) {
            prefs.dnsWantActive = false
            updateAppState(false)
            prefs.appendLog("خطأ DNS", e.message ?: "خطأ غير متوقع")
            stopTunnel()
            stopSelf()
        }
    }

    private fun runPacketLoop(pfd: ParcelFileDescriptor) {
        val input = FileInputStream(pfd.fileDescriptor)
        val output = FileOutputStream(pfd.fileDescriptor)
        val packet = ByteArray(2048)

        while (running.get()) {
            val len = try {
                input.read(packet)
            } catch (_: Exception) {
                break
            }
            if (len <= 0) {
                if (!running.get()) break
                continue
            }
            if (len < 20) continue
            val versionIhl = packet[0].toInt() and 0xFF
            if ((versionIhl ushr 4) != 4) continue
            val ihl = (versionIhl and 0x0F) * 4
            if (ihl < 20 || len < ihl + 8) continue
            val totalLen = DnsPacketEngine.readU16(packet, 2).coerceAtMost(len)
            val proto = packet[9].toInt() and 0xFF

            if (proto == 6) {
                // Reject TCP (e.g. Android Private DNS probe on port 853) immediately via RST
                val rst = DnsPacketEngine.buildTcpRstResponse(packet, totalLen, ihl)
                if (rst != null) {
                    writeToTun(output, rst)
                }
                continue
            }

            if (proto != 17) continue
            if (totalLen < ihl + 8) continue
            val srcPort = DnsPacketEngine.readU16(packet, ihl)
            val dstPort = DnsPacketEngine.readU16(packet, ihl + 2)
            val udpLen = DnsPacketEngine.readU16(packet, ihl + 4)
            if (dstPort != 53 || udpLen < 20 || ihl + udpLen > totalLen) continue

            val dnsOff = ihl + 8
            val dnsLen = udpLen - 8
            val queryCopy = packet.copyOfRange(dnsOff, dnsOff + dnsLen)
            val origHeader = packet.copyOfRange(0, ihl)

            val pool = workerPool ?: continue
            if (!pool.isShutdown) {
                pool.execute {
                    handleDnsQuery(origHeader, ihl, srcPort, dstPort, queryCopy, output)
                }
            }
        }
    }

    private fun handleDnsQuery(
        origIpHeader: ByteArray,
        ihl: Int,
        srcPort: Int,
        dstPort: Int,
        query: ByteArray,
        output: FileOutputStream
    ) {
        AppState.dnsQueriesTotal++
        val key = DnsPacketEngine.extractQuestionKey(query, 0, query.size)
        if (key != null) {
            val cached = DnsPacketEngine.getCached(key)
            if (cached != null && cached.size >= 12) {
                // Copy incoming transaction ID
                cached[0] = query[0]
                cached[1] = query[1]
                AppState.dnsCacheHits++
                val pkt = DnsPacketEngine.buildUdpDnsResponse(origIpHeader, ihl, srcPort, dstPort, cached)
                writeToTun(output, pkt)
                return
            }
        }

        val servers = if (secondaryDns.isNotBlank() && secondaryDns != primaryDns) {
            listOf(primaryDns, secondaryDns)
        } else {
            listOf(primaryDns)
        }

        var response: ByteArray? = null
        var totalTx = 0L
        var totalRx = 0L

        for (srv in servers) {
            val res = forwardUpstream(srv, query)
            totalTx += 28L + query.size.toLong()
            if (res != null) {
                totalRx += 28L + res.size.toLong()
                response = res
                break
            }
        }

        if (totalTx > 0L || totalRx > 0L) {
            AppState.recordDnsTraffic(totalTx, totalRx)
            prefs.addTraffic(totalTx, totalRx, 0L, 0L, 0L)
        }

        if (response != null) {
            if (key != null) DnsPacketEngine.putCache(key, response)
            val pkt = DnsPacketEngine.buildUdpDnsResponse(origIpHeader, ihl, srcPort, dstPort, response)
            writeToTun(output, pkt)
        }
    }

    private fun forwardUpstream(serverIp: String, query: ByteArray): ByteArray? {
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket()
            protect(socket)
            socket.soTimeout = 1900
            val addr = InetAddress.getByName(serverIp)
            val sendPkt = DatagramPacket(query, query.size, addr, 53)
            socket.send(sendPkt)
            val buf = ByteArray(1500)
            val recvPkt = DatagramPacket(buf, buf.size)
            socket.receive(recvPkt)
            if (recvPkt.length >= 12) buf.copyOf(recvPkt.length) else null
        } catch (_: Exception) {
            null
        } finally {
            try { socket?.close() } catch (_: Exception) {}
        }
    }

    private fun writeToTun(output: FileOutputStream, packet: ByteArray) {
        synchronized(writeLock) {
            try {
                output.write(packet)
            } catch (_: Exception) {}
        }
    }

    private fun stopTunnel() {
        running.set(false)
        try { tunInterface?.close() } catch (_: Exception) {}
        tunInterface = null
        try { workerPool?.shutdownNow() } catch (_: Exception) {}
        workerPool = null
        try { readerThread?.interrupt() } catch (_: Exception) {}
        readerThread = null
        updateAppState(false)
    }

    private fun updateAppState(active: Boolean) {
        AppState.dnsVpnRunning = active
        AppState.dnsActiveName = if (active) dnsName else ""
        AppState.dnsActivePrimary = if (active) primaryDns else ""
        AppState.dnsActiveSecondary = if (active) secondaryDns else ""
        AppState.dnsActiveDot = if (active) dotHost else ""
        AppState.notifyChanged()
    }

    override fun onRevoke() {
        prefs.dnsWantActive = false
        stopTunnel()
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTunnel()
        super.onDestroy()
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_dns),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 10,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 11,
            Intent(this, DnsVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_pulse)
            .setContentTitle("DNS النشط: $dnsName")
            .setContentText("$primaryDns • كاش سريع محلي")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null, "إيقاف DNS", stopIntent).build())
            .build()
    }

    companion object {
        const val CHANNEL_ID = "netpulse_dns"
        const val NOTIF_ID = 1002
        const val ACTION_START = "com.netpulse.pro.DNS_START"
        const val ACTION_STOP = "com.netpulse.pro.DNS_STOP"
        const val EXTRA_NAME = "dns_name"
        const val EXTRA_PRIMARY = "dns_primary"
        const val EXTRA_SECONDARY = "dns_secondary"
        const val EXTRA_DOT = "dns_dot"

        fun startOrSwitch(context: Context, preset: DnsPreset) {
            val intent = Intent(context, DnsVpnService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_NAME, preset.name)
                putExtra(EXTRA_PRIMARY, preset.primary)
                putExtra(EXTRA_SECONDARY, preset.secondary)
                putExtra(EXTRA_DOT, preset.dotHost)
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, DnsVpnService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
