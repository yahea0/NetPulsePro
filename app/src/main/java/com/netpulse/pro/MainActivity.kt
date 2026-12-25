package com.netpulse.pro

import android.Manifest
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity(), AppState.Listener {

    private lateinit var prefs: PrefsStore
    private val uiHandler = Handler(Looper.getMainLooper())
    private var pendingDnsActivation: DnsPreset? = null
    private var pulseAnimSet: AnimatorSet? = null
    private var isPulseAnimating = false
    private var currentTab = 0
    private var lastDnsStateKey = ""
    private var lastServerLockKey = ""

    // Header & Tabs
    private lateinit var tvHeaderSub: TextView
    private lateinit var tvStatusBadge: TextView
    private lateinit var tabHome: ScrollView
    private lateinit var tabDns: ScrollView
    private lateinit var tabServers: ScrollView
    private lateinit var tabData: ScrollView

    // Home Tab
    private lateinit var btnPower: FrameLayout
    private lateinit var powerPulseRing: View
    private lateinit var ivPowerIcon: ImageView
    private lateinit var tvPowerLabel: TextView
    private lateinit var tvHeroPing: TextView
    private lateinit var tvHeroTarget: TextView
    private lateinit var tvRouterPingLine: TextView
    private lateinit var sparkline: SparklineView
    private lateinit var tvStatMin: TextView
    private lateinit var tvStatAvg: TextView
    private lateinit var tvStatJitter: TextView
    private lateinit var tvStatLoss: TextView

    private lateinit var cardQuickDns: LinearLayout
    private lateinit var tvQuickDnsName: TextView
    private lateinit var tvQuickDnsIp: TextView
    private lateinit var cardQuickData: LinearLayout
    private lateinit var tvQuickData: TextView
    private lateinit var tvQuickPackets: TextView

    private lateinit var tvIntervalValue: TextView
    private lateinit var seekInterval: SeekBar
    private lateinit var btnPreset500: TextView
    private lateinit var btnPreset1000: TextView
    private lateinit var btnPreset2000: TextView
    private lateinit var btnPreset3000: TextView
    private lateinit var btnPreset5000: TextView
    private lateinit var etCustomMs: EditText
    private lateinit var btnApplyMs: TextView
    private lateinit var tvEstHourly: TextView

    private lateinit var btnProtoDns: TextView
    private lateinit var btnProtoTcp: TextView
    private lateinit var btnProtoHttp: TextView
    private lateinit var btnProtoDual: TextView
    private lateinit var tvProtoDesc: TextView

    // DNS Tab
    private lateinit var tvDnsVpnState: TextView
    private lateinit var tvDnsActiveDetails: TextView
    private lateinit var tvDnsCacheStats: TextView
    private lateinit var btnAutoBestDns: TextView
    private lateinit var btnStopDns: TextView
    private lateinit var btnScanDns: TextView
    private lateinit var progressDns: ProgressBar
    private lateinit var listDnsContainer: LinearLayout

    // Servers Tab
    private lateinit var tvBestServerSummary: TextView
    private lateinit var btnScanServers: TextView
    private lateinit var btnLockBestServer: TextView
    private lateinit var progressServers: ProgressBar
    private lateinit var listServersContainer: LinearLayout

    // Data & System Tab
    private lateinit var dataRing: DataRingView
    private lateinit var tvDataTotal: TextView
    private lateinit var tvDataUptime: TextView
    private lateinit var tvDataSession: TextView
    private lateinit var tvDataToday: TextView
    private lateinit var tvDataRate: TextView
    private lateinit var tvDataTx: TextView
    private lateinit var tvDataRx: TextView
    private lateinit var tvDataPacketsDetail: TextView
    private lateinit var btnClearDataDialog: TextView

    private lateinit var tvBatteryStatus: TextView
    private lateinit var btnBatteryAllow: TextView
    private lateinit var tvNotifStatus: TextView
    private lateinit var btnNotifAllow: TextView
    private lateinit var btnToggleBoot: TextView
    private lateinit var btnToggleAutoRestart: TextView
    private lateinit var btnOpenAppInfo: TextView
    private lateinit var tvLogCount: TextView
    private lateinit var listLogsContainer: LinearLayout

    // Bottom Navigation
    private lateinit var navHome: LinearLayout
    private lateinit var navDns: LinearLayout
    private lateinit var navServers: LinearLayout
    private lateinit var navData: LinearLayout
    private lateinit var ivNavHome: ImageView
    private lateinit var ivNavDns: ImageView
    private lateinit var ivNavServers: ImageView
    private lateinit var ivNavData: ImageView
    private lateinit var tvNavHome: TextView
    private lateinit var tvNavDns: TextView
    private lateinit var tvNavServers: TextView
    private lateinit var tvNavData: TextView

    private val tickerRunnable = object : Runnable {
        override fun run() {
            renderLiveMetrics()
            uiHandler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = PrefsStore(this)

        setupEdgeToEdge()
        bindViews()
        applyAmbientBlur()
        wireClicks()

        val meta = NetworkUtils.inspectNetwork(this)
        AppState.networkConnected = meta.connected
        AppState.networkTransport = meta.transportLabel
        AppState.routerGatewayIp = meta.gatewayIp
        AppState.detectedRouterDns = meta.primaryDnsIp

        syncControlsFromPrefs()
        renderDnsList(BenchmarkEngine.lastDnsResults)
        renderServerList(BenchmarkEngine.lastServerResults)
        renderLogs()
        renderLiveMetrics()
        renderBackgroundChecklist()
        askNotificationPermissionIfFirstTime()
    }

    override fun onResume() {
        super.onResume()
        AppState.addListener(this)
        val meta = NetworkUtils.inspectNetwork(this)
        AppState.networkConnected = meta.connected
        AppState.networkTransport = meta.transportLabel
        AppState.routerGatewayIp = meta.gatewayIp
        AppState.detectedRouterDns = meta.primaryDnsIp

        renderLiveMetrics()
        renderDnsHeaderOnly()
        renderBackgroundChecklist()
        renderLogs()
        uiHandler.removeCallbacks(tickerRunnable)
        uiHandler.postDelayed(tickerRunnable, 1000L)
    }

    override fun onPause() {
        AppState.removeListener(this)
        uiHandler.removeCallbacks(tickerRunnable)
        stopPulseAnimation()
        super.onPause()
    }

    override fun onDestroy() {
        stopPulseAnimation()
        uiHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onStateUpdated() {
        renderLiveMetrics()
        val dnsKey = "${AppState.dnsVpnRunning}|${AppState.dnsActivePrimary}"
        if (currentTab == 1) {
            renderDnsHeaderOnly()
            if (dnsKey != lastDnsStateKey) {
                renderDnsList(BenchmarkEngine.lastDnsResults)
            }
        }
        val serverKey = "${prefs.targetHost}|${prefs.targetPort}"
        if (currentTab == 2 && serverKey != lastServerLockKey) {
            renderServerList(BenchmarkEngine.lastServerResults)
        }
        if (currentTab == 3) {
            renderLogs()
        }
    }

    private fun setupEdgeToEdge() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.setSystemBarsAppearance(
                0,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
            val contentCol = findViewById<View>(R.id.contentColumn)
            val bottomNav = findViewById<View>(R.id.bottomNav)
            val baseMarginBottom = dp(16)
            findViewById<View>(R.id.rootContainer).setOnApplyWindowInsetsListener { _, insets ->
                val sys = insets.getInsets(WindowInsets.Type.systemBars())
                contentCol.setPadding(0, sys.top, 0, 0)
                val lp = bottomNav.layoutParams as FrameLayout.LayoutParams
                lp.bottomMargin = baseMarginBottom + sys.bottom
                bottomNav.layoutParams = lp
                insets
            }
        }
    }

    private fun applyAmbientBlur() {
        if (Build.VERSION.SDK_INT >= 31) {
            val blur = RenderEffect.createBlurEffect(90f, 90f, Shader.TileMode.CLAMP)
            findViewById<View>(R.id.orbTop).setRenderEffect(blur)
            findViewById<View>(R.id.orbMid).setRenderEffect(blur)
            findViewById<View>(R.id.orbBottom).setRenderEffect(blur)
        }
    }

    private fun bindViews() {
        tvHeaderSub = findViewById(R.id.tvHeaderSub)
        tvStatusBadge = findViewById(R.id.tvStatusBadge)
        tabHome = findViewById(R.id.tabHome)
        tabDns = findViewById(R.id.tabDns)
        tabServers = findViewById(R.id.tabServers)
        tabData = findViewById(R.id.tabData)

        btnPower = findViewById(R.id.btnPower)
        powerPulseRing = findViewById(R.id.powerPulseRing)
        ivPowerIcon = findViewById(R.id.ivPowerIcon)
        tvPowerLabel = findViewById(R.id.tvPowerLabel)
        tvHeroPing = findViewById(R.id.tvHeroPing)
        tvHeroTarget = findViewById(R.id.tvHeroTarget)
        tvRouterPingLine = findViewById(R.id.tvRouterPingLine)
        sparkline = findViewById(R.id.sparkline)
        tvStatMin = findViewById(R.id.tvStatMin)
        tvStatAvg = findViewById(R.id.tvStatAvg)
        tvStatJitter = findViewById(R.id.tvStatJitter)
        tvStatLoss = findViewById(R.id.tvStatLoss)

        cardQuickDns = findViewById(R.id.cardQuickDns)
        tvQuickDnsName = findViewById(R.id.tvQuickDnsName)
        tvQuickDnsIp = findViewById(R.id.tvQuickDnsIp)
        cardQuickData = findViewById(R.id.cardQuickData)
        tvQuickData = findViewById(R.id.tvQuickData)
        tvQuickPackets = findViewById(R.id.tvQuickPackets)

        tvIntervalValue = findViewById(R.id.tvIntervalValue)
        seekInterval = findViewById(R.id.seekInterval)
        btnPreset500 = findViewById(R.id.btnPreset500)
        btnPreset1000 = findViewById(R.id.btnPreset1000)
        btnPreset2000 = findViewById(R.id.btnPreset2000)
        btnPreset3000 = findViewById(R.id.btnPreset3000)
        btnPreset5000 = findViewById(R.id.btnPreset5000)
        etCustomMs = findViewById(R.id.etCustomMs)
        btnApplyMs = findViewById(R.id.btnApplyMs)
        tvEstHourly = findViewById(R.id.tvEstHourly)

        btnProtoDns = findViewById(R.id.btnProtoDns)
        btnProtoTcp = findViewById(R.id.btnProtoTcp)
        btnProtoHttp = findViewById(R.id.btnProtoHttp)
        btnProtoDual = findViewById(R.id.btnProtoDual)
        tvProtoDesc = findViewById(R.id.tvProtoDesc)

        tvDnsVpnState = findViewById(R.id.tvDnsVpnState)
        tvDnsActiveDetails = findViewById(R.id.tvDnsActiveDetails)
        tvDnsCacheStats = findViewById(R.id.tvDnsCacheStats)
        btnAutoBestDns = findViewById(R.id.btnAutoBestDns)
        btnStopDns = findViewById(R.id.btnStopDns)
        btnScanDns = findViewById(R.id.btnScanDns)
        progressDns = findViewById(R.id.progressDns)
        listDnsContainer = findViewById(R.id.listDnsContainer)

        tvBestServerSummary = findViewById(R.id.tvBestServerSummary)
        btnScanServers = findViewById(R.id.btnScanServers)
        btnLockBestServer = findViewById(R.id.btnLockBestServer)
        progressServers = findViewById(R.id.progressServers)
        listServersContainer = findViewById(R.id.listServersContainer)

        dataRing = findViewById(R.id.dataRing)
        tvDataTotal = findViewById(R.id.tvDataTotal)
        tvDataUptime = findViewById(R.id.tvDataUptime)
        tvDataSession = findViewById(R.id.tvDataSession)
        tvDataToday = findViewById(R.id.tvDataToday)
        tvDataRate = findViewById(R.id.tvDataRate)
        tvDataTx = findViewById(R.id.tvDataTx)
        tvDataRx = findViewById(R.id.tvDataRx)
        tvDataPacketsDetail = findViewById(R.id.tvDataPacketsDetail)
        btnClearDataDialog = findViewById(R.id.btnClearDataDialog)

        tvBatteryStatus = findViewById(R.id.tvBatteryStatus)
        btnBatteryAllow = findViewById(R.id.btnBatteryAllow)
        tvNotifStatus = findViewById(R.id.tvNotifStatus)
        btnNotifAllow = findViewById(R.id.btnNotifAllow)
        btnToggleBoot = findViewById(R.id.btnToggleBoot)
        btnToggleAutoRestart = findViewById(R.id.btnToggleAutoRestart)
        btnOpenAppInfo = findViewById(R.id.btnOpenAppInfo)
        tvLogCount = findViewById(R.id.tvLogCount)
        listLogsContainer = findViewById(R.id.listLogsContainer)

        navHome = findViewById(R.id.navHome)
        navDns = findViewById(R.id.navDns)
        navServers = findViewById(R.id.navServers)
        navData = findViewById(R.id.navData)
        ivNavHome = findViewById(R.id.ivNavHome)
        ivNavDns = findViewById(R.id.ivNavDns)
        ivNavServers = findViewById(R.id.ivNavServers)
        ivNavData = findViewById(R.id.ivNavData)
        tvNavHome = findViewById(R.id.tvNavHome)
        tvNavDns = findViewById(R.id.tvNavDns)
        tvNavServers = findViewById(R.id.tvNavServers)
        tvNavData = findViewById(R.id.tvNavData)
    }

    private fun wireClicks() {
        navHome.setOnClickListener { switchTab(0) }
        navDns.setOnClickListener { switchTab(1) }
        navServers.setOnClickListener { switchTab(2) }
        navData.setOnClickListener { switchTab(3) }

        cardQuickDns.setOnClickListener { switchTab(1) }
        cardQuickData.setOnClickListener { switchTab(3) }

        btnPower.setOnClickListener {
            if (AppState.keepAliveRunning) {
                KeepAliveService.stop(this)
            } else {
                KeepAliveService.start(this)
            }
        }

        seekInterval.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val ms = progress.coerceAtLeast(250).toLong()
                    updateIntervalUi(ms, persist = false)
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}

            override fun onStopTrackingTouch(sb: SeekBar?) {
                val ms = (sb?.progress ?: 1000).coerceAtLeast(250).toLong()
                updateIntervalUi(ms, persist = true)
            }
        })

        btnPreset500.setOnClickListener { updateIntervalUi(500L, true) }
        btnPreset1000.setOnClickListener { updateIntervalUi(1000L, true) }
        btnPreset2000.setOnClickListener { updateIntervalUi(2000L, true) }
        btnPreset3000.setOnClickListener { updateIntervalUi(3000L, true) }
        btnPreset5000.setOnClickListener { updateIntervalUi(5000L, true) }

        btnApplyMs.setOnClickListener {
            val raw = etCustomMs.text.toString().trim().toLongOrNull()
            if (raw == null || raw < 250L || raw > 60000L) {
                toast("أدخل رقماً بين 250 و 60000 ملي ثانية")
                return@setOnClickListener
            }
            updateIntervalUi(raw, true)
            etCustomMs.clearFocus()
            toast("تم ضبط الفاصل إلى $raw ms")
        }

        btnProtoDns.setOnClickListener { selectProtocol(KeepAliveProtocol.UDP_DNS) }
        btnProtoTcp.setOnClickListener { selectProtocol(KeepAliveProtocol.TCP_443) }
        btnProtoHttp.setOnClickListener { selectProtocol(KeepAliveProtocol.HTTP_204) }
        btnProtoDual.setOnClickListener { selectProtocol(KeepAliveProtocol.DUAL) }

        btnScanDns.setOnClickListener { runDnsBenchmark(autoActivateBest = false) }
        btnAutoBestDns.setOnClickListener { runDnsBenchmark(autoActivateBest = true) }
        btnStopDns.setOnClickListener {
            DnsVpnService.stop(this)
            toast("تم إيقاف DNS المحلي")
        }

        btnScanServers.setOnClickListener { runServerBenchmark() }
        btnLockBestServer.setOnClickListener {
            val best = BenchmarkEngine.lastServerResults.firstOrNull { it.success }
            if (best == null) {
                toast("جاري فحص الخوادم أولاً...")
                runServerBenchmark()
            } else {
                lockServer(best.server)
            }
        }

        btnClearDataDialog.setOnClickListener { showClearDialog() }
        btnBatteryAllow.setOnClickListener { requestBatteryExemption() }
        btnNotifAllow.setOnClickListener { requestNotificationPermission() }
        btnOpenAppInfo.setOnClickListener { openAppSettings() }

        btnToggleBoot.setOnClickListener {
            prefs.bootAutoStart = !prefs.bootAutoStart
            renderBackgroundChecklist()
        }
        btnToggleAutoRestart.setOnClickListener {
            prefs.autoRestartOnSwipe = !prefs.autoRestartOnSwipe
            renderBackgroundChecklist()
        }
    }

    private fun switchTab(idx: Int) {
        currentTab = idx
        tabHome.visibility = if (idx == 0) View.VISIBLE else View.GONE
        tabDns.visibility = if (idx == 1) View.VISIBLE else View.GONE
        tabServers.visibility = if (idx == 2) View.VISIBLE else View.GONE
        tabData.visibility = if (idx == 3) View.VISIBLE else View.GONE

        styleNavItem(navHome, ivNavHome, tvNavHome, idx == 0)
        styleNavItem(navDns, ivNavDns, tvNavDns, idx == 1)
        styleNavItem(navServers, ivNavServers, tvNavServers, idx == 2)
        styleNavItem(navData, ivNavData, tvNavData, idx == 3)

        if (idx == 1) {
            renderDnsHeaderOnly()
            renderDnsList(BenchmarkEngine.lastDnsResults)
        }
        if (idx == 2) {
            renderServerList(BenchmarkEngine.lastServerResults)
        }
        if (idx == 3) {
            renderBackgroundChecklist()
            renderLogs()
            renderLiveMetrics()
        }
    }

    private fun styleNavItem(box: LinearLayout, icon: ImageView, label: TextView, active: Boolean) {
        if (active) {
            box.setBackgroundResource(R.drawable.bg_glass_pill_white)
            icon.imageTintList = ColorStateList.valueOf(Color.BLACK)
            label.setTextColor(getColor(R.color.pure_black))
            label.setTypeface(null, Typeface.BOLD)
        } else {
            box.background = null
            icon.imageTintList = ColorStateList.valueOf(getColor(R.color.silver))
            label.setTextColor(getColor(R.color.silver))
            label.setTypeface(null, Typeface.NORMAL)
        }
    }

    private fun syncControlsFromPrefs() {
        updateIntervalUi(prefs.intervalMs, persist = false)
        styleProtocolButtons(prefs.protocol)
        renderHeroTargetText()
    }

    private fun updateIntervalUi(ms: Long, persist: Boolean) {
        val clamped = ms.coerceIn(250L, 60000L)
        if (persist) {
            prefs.intervalMs = clamped
            KeepAliveService.refreshConfig(this)
        }
        val secStr = String.format(Locale.US, "%.1f", clamped / 1000.0)
        tvIntervalValue.text = "$secStr ثانية ($clamped ms)"
        seekInterval.progress = clamped.toInt().coerceIn(250, 10000)

        stylePill(btnPreset500, clamped == 500L)
        stylePill(btnPreset1000, clamped == 1000L)
        stylePill(btnPreset2000, clamped == 2000L)
        stylePill(btnPreset3000, clamped == 3000L)
        stylePill(btnPreset5000, clamped == 5000L)

        val estBytes = NetworkUtils.estimateBytesPerHour(prefs.protocol, clamped)
        tvEstHourly.text = "الصرف التقديري: ~${NetworkUtils.formatBytes(estBytes)} في الساعة"
    }

    private fun selectProtocol(proto: KeepAliveProtocol) {
        prefs.protocol = proto
        styleProtocolButtons(proto)
        val estBytes = NetworkUtils.estimateBytesPerHour(proto, prefs.intervalMs)
        tvEstHourly.text = "الصرف التقديري: ~${NetworkUtils.formatBytes(estBytes)} في الساعة"
        renderHeroTargetText()
        KeepAliveService.refreshConfig(this)
        if (AppState.keepAliveRunning) {
            prefs.appendLog("تغيير البروتوكول", proto.label)
        }
    }

    private fun styleProtocolButtons(active: KeepAliveProtocol) {
        stylePill(btnProtoDns, active == KeepAliveProtocol.UDP_DNS)
        stylePill(btnProtoTcp, active == KeepAliveProtocol.TCP_443)
        stylePill(btnProtoHttp, active == KeepAliveProtocol.HTTP_204)
        stylePill(btnProtoDual, active == KeepAliveProtocol.DUAL)
        tvProtoDesc.text = active.desc
    }

    private fun stylePill(tv: TextView, active: Boolean) {
        if (active) {
            tv.setBackgroundResource(R.drawable.bg_glass_pill_white)
            tv.setTextColor(getColor(R.color.pure_black))
            tv.setTypeface(null, Typeface.BOLD)
        } else {
            tv.setBackgroundResource(R.drawable.bg_glass_pill)
            tv.setTextColor(getColor(R.color.silver))
            tv.setTypeface(null, Typeface.NORMAL)
        }
    }

    private fun renderHeroTargetText() {
        val dnsIp = if (AppState.dnsVpnRunning && AppState.dnsActivePrimary.isNotBlank()) {
            AppState.dnsActivePrimary
        } else {
            prefs.dnsPrimary
        }
        tvHeroTarget.text = when (prefs.protocol) {
            KeepAliveProtocol.UDP_DNS -> "الهدف: DNS ($dnsIp)"
            KeepAliveProtocol.TCP_443 -> "الهدف: ${prefs.targetName} (${prefs.targetHost})"
            KeepAliveProtocol.HTTP_204 -> "الهدف: connectivitycheck.gstatic.com"
            KeepAliveProtocol.DUAL -> "الهدف: راوتر DWR-921 + DNS ($dnsIp)"
        }
    }

    private fun renderLiveMetrics() {
        val running = AppState.keepAliveRunning
        val netText = if (AppState.networkConnected) AppState.networkTransport else "مقطوع"
        tvHeaderSub.text = "DWR-921 • رامي ليفي 3G • $netText"

        if (running) {
            tvStatusBadge.text = "● نشط"
            tvStatusBadge.setBackgroundResource(R.drawable.bg_glass_pill_white)
            tvStatusBadge.setTextColor(getColor(R.color.pure_black))

            btnPower.setBackgroundResource(R.drawable.bg_btn_power_on)
            ivPowerIcon.imageTintList = ColorStateList.valueOf(Color.BLACK)
            tvPowerLabel.text = "إيقاف"
            tvPowerLabel.setTextColor(getColor(R.color.pure_black))
            startPulseAnimation()
        } else {
            tvStatusBadge.text = "● متوقف"
            tvStatusBadge.setBackgroundResource(R.drawable.bg_glass_pill)
            tvStatusBadge.setTextColor(getColor(R.color.silver))

            btnPower.setBackgroundResource(R.drawable.bg_btn_power_off)
            ivPowerIcon.imageTintList = ColorStateList.valueOf(Color.WHITE)
            tvPowerLabel.text = "تشغيل"
            tvPowerLabel.setTextColor(getColor(R.color.pure_white))
            stopPulseAnimation()
        }

        tvHeroPing.text = if (AppState.lastPingMs >= 0L) "${AppState.lastPingMs}" else "--"
        renderHeroTargetText()

        val gwIp = AppState.routerGatewayIp
        val gwRtt = AppState.routerPingMs
        tvRouterPingLine.text = when {
            gwIp.isNullOrBlank() -> "بوابة الراوتر: لم تُكتشف بعد"
            gwRtt >= 0L -> "بوابة الراوتر ($gwIp): $gwRtt ms"
            else -> "بوابة الراوتر ($gwIp): جاهز للفحص"
        }

        sparkline.setData(AppState.pingHistory)

        tvStatMin.text = if (AppState.minPingMs in 0..99999) "${AppState.minPingMs} ms" else "--"
        tvStatAvg.text = if (AppState.avgPingMs >= 0L) "${AppState.avgPingMs} ms" else "--"
        tvStatJitter.text = "${AppState.jitterMs} ms"

        val sent = AppState.sessionSent
        val lossPct = if (sent > 0L) ((AppState.sessionFailed * 100L) / sent).toInt() else 0
        tvStatLoss.text = "$lossPct%"

        // Quick cards
        if (AppState.dnsVpnRunning) {
            tvQuickDnsName.text = AppState.dnsActiveName
            tvQuickDnsIp.text = "${AppState.dnsActivePrimary} • نشط"
        } else {
            tvQuickDnsName.text = "غير مفعل"
            tvQuickDnsIp.text = "اضغط للفحص والتفعيل"
        }

        val sessionBytes = AppState.sessionTxBytes + AppState.sessionRxBytes
        val uptimeMs = if (running && AppState.keepAliveStartedAtMs > 0L) {
            (System.currentTimeMillis() - AppState.keepAliveStartedAtMs).coerceAtLeast(0L)
        } else 0L
        tvQuickData.text = NetworkUtils.formatBytes(sessionBytes)
        tvQuickPackets.text = "$sent نبضة • ${NetworkUtils.formatDuration(uptimeMs)}"

        // Data tab numbers
        val totalTx = prefs.getTotalTx()
        val totalRx = prefs.getTotalRx()
        val totalAll = totalTx + totalRx
        dataRing.setRatio(totalTx, totalRx)
        tvDataTotal.text = NetworkUtils.formatBytes(totalAll)
        tvDataUptime.text = if (running) NetworkUtils.formatDuration(uptimeMs) else "00:00"
        tvDataSession.text = NetworkUtils.formatBytes(sessionBytes)
        tvDataToday.text = NetworkUtils.formatBytes(prefs.getTodayBytes())

        val rateBytesPerHour = if (uptimeMs >= 5000L && sessionBytes > 0L) {
            (sessionBytes.toDouble() / (uptimeMs.toDouble() / 3_600_000.0)).toLong()
        } else {
            NetworkUtils.estimateBytesPerHour(prefs.protocol, prefs.intervalMs)
        }
        tvDataRate.text = "${NetworkUtils.formatBytes(rateBytesPerHour)}/h"
        tvDataTx.text = "إرسال ↑ ${NetworkUtils.formatBytes(totalTx)}"
        tvDataRx.text = "استقبال ↓ ${NetworkUtils.formatBytes(totalRx)}"
        tvDataPacketsDetail.text =
            "الحزم: ${prefs.getTotalSent()} مرسلة • ${prefs.getTotalOk()} ناجحة • ${prefs.getTotalFailed()} مفقودة"
    }

    private fun startPulseAnimation() {
        if (isPulseAnimating) return
        isPulseAnimating = true
        val scaleX = ObjectAnimator.ofFloat(powerPulseRing, View.SCALE_X, 0.92f, 1.24f).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
        }
        val scaleY = ObjectAnimator.ofFloat(powerPulseRing, View.SCALE_Y, 0.92f, 1.24f).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
        }
        val alpha = ObjectAnimator.ofFloat(powerPulseRing, View.ALPHA, 0.72f, 0.0f).apply {
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
        }
        pulseAnimSet = AnimatorSet().apply {
            playTogether(scaleX, scaleY, alpha)
            duration = 1600L
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    private fun stopPulseAnimation() {
        isPulseAnimating = false
        pulseAnimSet?.cancel()
        pulseAnimSet = null
        powerPulseRing.alpha = 0f
        powerPulseRing.scaleX = 1f
        powerPulseRing.scaleY = 1f
    }

    // ==================== DNS TAB ====================

    private fun renderDnsHeaderOnly() {
        if (AppState.dnsVpnRunning) {
            tvDnsVpnState.text = "نشط"
            tvDnsVpnState.setBackgroundResource(R.drawable.bg_glass_pill_white)
            tvDnsVpnState.setTextColor(getColor(R.color.pure_black))
            tvDnsActiveDetails.text =
                "المفعل الآن: ${AppState.dnsActiveName} (${AppState.dnsActivePrimary} / ${AppState.dnsActiveSecondary}) • توجيه DNS فقط دون تمرير باقي الإنترنت."
            btnStopDns.visibility = View.VISIBLE
        } else {
            tvDnsVpnState.text = "متوقف"
            tvDnsVpnState.setBackgroundResource(R.drawable.bg_glass_pill)
            tvDnsVpnState.setTextColor(getColor(R.color.silver))
            tvDnsActiveDetails.text =
                "توجيه DNS فقط عبر نفق محلي خفيف (10.99.99.1) مع كاش بالذاكرة دون التأثير على سرعة الألعاب أو التصفح."
            btnStopDns.visibility = View.GONE
        }
        tvDnsCacheStats.text =
            "طلبات محلولة: ${AppState.dnsQueriesTotal} • من الكاش (0ms): ${AppState.dnsCacheHits}"
    }

    private fun runDnsBenchmark(autoActivateBest: Boolean) {
        if (BenchmarkEngine.isScanningDns) {
            toast("الفحص جارٍ بالفعل...")
            return
        }
        progressDns.visibility = View.VISIBLE
        progressDns.progress = 0
        btnAutoBestDns.isEnabled = false
        btnScanDns.isEnabled = false
        btnAutoBestDns.text = "جاري الفحص..."

        BenchmarkEngine.scanDns(
            context = this,
            onProgress = { pct -> progressDns.progress = pct },
            onComplete = { results ->
                progressDns.visibility = View.GONE
                btnAutoBestDns.isEnabled = true
                btnScanDns.isEnabled = true
                btnAutoBestDns.text = "فحص وتفعيل الأسرع فوراً"
                renderDnsList(results)

                val best = results.firstOrNull { it.isReachable }
                if (best != null) {
                    if (autoActivateBest) {
                        toast("الأسرع: ${best.preset.name} (${best.latencyMs} ms) — جاري التفعيل!")
                        activateDns(best.preset)
                    } else {
                        toast("الأسرع حالياً: ${best.preset.name} (${best.latencyMs} ms)")
                    }
                } else {
                    toast("تعذر الوصول لأي خادم DNS، تأكد من اتصال الإنترنت")
                }
            }
        )
    }

    private fun activateDns(preset: DnsPreset) {
        val prep = VpnService.prepare(this)
        if (prep != null) {
            pendingDnsActivation = preset
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(prep, REQ_VPN)
            } catch (_: Exception) {
                toast("تعذر طلب إذن VPN على هذا الجهاز")
            }
        } else {
            DnsVpnService.startOrSwitch(this, preset)
            toast("تم تفعيل ${preset.name} (${preset.primary})")
        }
    }

    private fun renderDnsList(results: List<DnsResult>) {
        lastDnsStateKey = "${AppState.dnsVpnRunning}|${AppState.dnsActivePrimary}"
        listDnsContainer.removeAllViews()
        renderDnsHeaderOnly()

        val displayList: List<DnsResult> = if (results.isNotEmpty()) {
            results
        } else {
            Catalog.baseDnsList(AppState.detectedRouterDns).map { DnsResult(it, -2L, 0, 0) }
        }

        val fastestReachable = displayList.firstOrNull { it.isReachable }?.preset?.id

        displayList.forEach { res ->
            val preset = res.preset
            val isActive = AppState.dnsVpnRunning && AppState.dnsActivePrimary == preset.primary
            val isFastest = preset.id == fastestReachable

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(
                    if (isActive) R.drawable.bg_glass_card_active else R.drawable.bg_glass_card
                )
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(10)
                }
            }

            // Top row: Name + badges + latency
            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val nameCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val titleLine = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val tvName = TextView(this).apply {
                text = preset.name
                setTextColor(getColor(R.color.pure_white))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTypeface(null, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            titleLine.addView(tvName)

            if (isFastest) {
                val badge = TextView(this).apply {
                    text = "الأسرع"
                    setTextColor(getColor(R.color.pure_black))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    setTypeface(null, Typeface.BOLD)
                    setBackgroundResource(R.drawable.bg_glass_pill_white)
                    setPadding(dp(8), dp(2), dp(8), dp(2))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginStart = dp(6)
                    }
                }
                titleLine.addView(badge)
            }

            val tvIp = TextView(this).apply {
                text = "${preset.primary}  •  ${preset.secondary}  •  ${preset.tag}"
                setTextColor(getColor(R.color.muted))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                textDirection = View.TEXT_DIRECTION_LTR
                fontFeatureSettings = "tnum"
                setPadding(0, dp(2), 0, 0)
            }

            nameCol.addView(titleLine)
            nameCol.addView(tvIp)

            val tvLat = TextView(this).apply {
                text = when {
                    res.latencyMs >= 0L -> "${res.latencyMs} ms"
                    res.latencyMs == -2L -> "غير مفحوص"
                    else -> "تعذر"
                }
                setTextColor(
                    when {
                        res.latencyMs in 0..80 -> getColor(R.color.pure_white)
                        res.latencyMs > 80 -> getColor(R.color.silver)
                        else -> getColor(R.color.dim)
                    }
                )
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (res.latencyMs >= 0L) 15f else 11f)
                setTypeface(null, Typeface.BOLD)
                textDirection = View.TEXT_DIRECTION_LTR
                fontFeatureSettings = "tnum"
            }

            topRow.addView(nameCol)
            topRow.addView(tvLat)
            card.addView(topRow)

            // Action row: Activate button + Copy DoT button
            val actRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(10)
                }
            }

            val btnActivate = TextView(this).apply {
                text = if (isActive) "نشط الآن ✓" else "تفعيل"
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(null, Typeface.BOLD)
                setBackgroundResource(
                    if (isActive) R.drawable.bg_glass_pill_white else R.drawable.bg_glass_pill
                )
                setTextColor(
                    if (isActive) getColor(R.color.pure_black) else getColor(R.color.pure_white)
                )
                layoutParams = LinearLayout.LayoutParams(0, dp(34), 1f)
                setOnClickListener { activateDns(preset) }
            }
            actRow.addView(btnActivate)

            if (preset.dotHost.isNotBlank()) {
                val btnCopy = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setBackgroundResource(R.drawable.bg_glass_pill)
                    setPadding(dp(12), 0, dp(12), 0)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        dp(34)
                    ).apply {
                        marginStart = dp(8)
                    }
                    setOnClickListener { copyToClipboard("DoT", preset.dotHost) }
                }
                val ic = ImageView(this).apply {
                    setImageResource(R.drawable.ic_copy)
                    imageTintList = ColorStateList.valueOf(getColor(R.color.silver))
                    layoutParams = LinearLayout.LayoutParams(dp(14), dp(14))
                }
                val tx = TextView(this).apply {
                    text = "نسخ DoT"
                    setTextColor(getColor(R.color.silver))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginStart = dp(5)
                    }
                }
                btnCopy.addView(ic)
                btnCopy.addView(tx)
                actRow.addView(btnCopy)
            }

            card.addView(actRow)
            listDnsContainer.addView(card)
        }
    }

    // ==================== SERVERS TAB ====================

    private fun runServerBenchmark() {
        if (BenchmarkEngine.isScanningServers) {
            toast("فحص الخوادم جارٍ بالفعل...")
            return
        }
        progressServers.visibility = View.VISIBLE
        progressServers.progress = 0
        btnScanServers.isEnabled = false
        btnLockBestServer.isEnabled = false
        btnScanServers.text = "جاري الفحص..."

        BenchmarkEngine.scanServers(
            onProgress = { pct -> progressServers.progress = pct },
            onComplete = { results ->
                progressServers.visibility = View.GONE
                btnScanServers.isEnabled = true
                btnLockBestServer.isEnabled = true
                btnScanServers.text = "فحص جميع الخوادم"
                renderServerList(results)

                val best = results.firstOrNull { it.success }
                if (best != null) {
                    tvBestServerSummary.text =
                        "الأقرب حالياً: ${best.server.name} (${best.latencyMs} ms • تذبذب ${best.jitterMs} ms)"
                    toast("الأفضل: ${best.server.name} (${best.latencyMs} ms)")
                } else {
                    tvBestServerSummary.text = "تعذر الوصول للخوادم، تحقق من اتصال 3G أو الراوتر."
                }
            }
        )
    }

    private fun lockServer(srv: ServerPreset) {
        prefs.targetHost = srv.host
        prefs.targetName = srv.name
        prefs.targetPort = srv.port
        prefs.appendLog("تغيير الخادم الهدف", "${srv.name} (${srv.host}:${srv.port})")
        renderHeroTargetText()
        KeepAliveService.refreshConfig(this)
        renderServerList(BenchmarkEngine.lastServerResults)
        toast("تم قفل ${srv.name} • يظهر أثره الكامل على بروتوكول TCP 443")
    }

    private fun renderServerList(results: List<ServerResult>) {
        lastServerLockKey = "${prefs.targetHost}|${prefs.targetPort}"
        listServersContainer.removeAllViews()

        val displayList: List<ServerResult> = if (results.isNotEmpty()) {
            results
        } else {
            Catalog.SERVERS.map { ServerResult(it, -2L, 0L, false) }
        }

        val maxLat = displayList.filter { it.success }.maxOfOrNull { it.latencyMs }?.coerceAtLeast(100L) ?: 250L
        val bestId = displayList.firstOrNull { it.success }?.server?.id

        displayList.forEach { res ->
            val srv = res.server
            val isLocked = prefs.targetHost == srv.host && prefs.targetPort == srv.port
            val isBest = srv.id == bestId

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(
                    if (isLocked) R.drawable.bg_glass_card_active else R.drawable.bg_glass_card
                )
                setPadding(dp(14), dp(12), dp(14), dp(12))
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(10)
                }
                setOnClickListener { lockServer(srv) }
            }

            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val leftCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val nameRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val tvName = TextView(this).apply {
                text = srv.name
                setTextColor(getColor(R.color.pure_white))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTypeface(null, Typeface.BOLD)
            }
            nameRow.addView(tvName)

            if (isLocked) {
                val badge = TextView(this).apply {
                    text = "مقفول"
                    setTextColor(getColor(R.color.pure_black))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    setTypeface(null, Typeface.BOLD)
                    setBackgroundResource(R.drawable.bg_glass_pill_white)
                    setPadding(dp(8), dp(2), dp(8), dp(2))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginStart = dp(6)
                    }
                }
                nameRow.addView(badge)
            } else if (isBest) {
                val badge = TextView(this).apply {
                    text = "الأقرب"
                    setTextColor(getColor(R.color.pure_white))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    setBackgroundResource(R.drawable.bg_glass_pill)
                    setPadding(dp(8), dp(2), dp(8), dp(2))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        marginStart = dp(6)
                    }
                }
                nameRow.addView(badge)
            }

            val tvSub = TextView(this).apply {
                text = if (res.success) {
                    "${srv.region} • تذبذب ${res.jitterMs} ms"
                } else {
                    "${srv.region} • ${srv.host}"
                }
                setTextColor(getColor(R.color.muted))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
            }

            leftCol.addView(nameRow)
            leftCol.addView(tvSub)

            val tvPing = TextView(this).apply {
                text = when {
                    res.success -> "${res.latencyMs} ms"
                    res.latencyMs == -2L -> "--"
                    else -> "تعذر"
                }
                setTextColor(
                    when {
                        res.success && res.latencyMs <= 90 -> getColor(R.color.pure_white)
                        res.success -> getColor(R.color.silver)
                        else -> getColor(R.color.dim)
                    }
                )
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (res.success) 15f else 12f)
                setTypeface(null, Typeface.BOLD)
                textDirection = View.TEXT_DIRECTION_LTR
                fontFeatureSettings = "tnum"
            }

            topRow.addView(leftCol)
            topRow.addView(tvPing)
            card.addView(topRow)

            // Latency visual bar
            if (res.success) {
                val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100
                    progress = (((maxLat - res.latencyMs).coerceAtLeast(8L) * 100L) / maxLat)
                        .toInt().coerceIn(10, 100)
                    progressDrawable = getDrawable(R.drawable.progress_glass)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        dp(4)
                    ).apply {
                        topMargin = dp(8)
                    }
                }
                card.addView(bar)
            }

            listServersContainer.addView(card)
        }
    }

    // ==================== DATA & SYSTEM TAB ====================

    private fun showClearDialog() {
        val options = arrayOf(
            "مسح سجل الأحداث فقط",
            "تصفير عداد البيانات والسجل بالكامل"
        )
        AlertDialog.Builder(this, R.style.Theme_NetPulse_Dialog)
            .setTitle("تنظيف السجل والبيانات")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        prefs.clearLogs()
                        renderLogs()
                        toast("تم مسح سجل الأحداث")
                    }
                    1 -> {
                        prefs.resetAllCounters()
                        AppState.resetSessionStats()
                        AppState.dnsQueriesTotal = 0L
                        AppState.dnsCacheHits = 0L
                        prefs.clearLogs()
                        renderLogs()
                        renderLiveMetrics()
                        toast("تم تصفير العداد ومسح السجل بالكامل")
                    }
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun renderLogs() {
        val logs = prefs.getLogs()
        tvLogCount.text = "${logs.size} حدث"
        listLogsContainer.removeAllViews()

        if (logs.isEmpty()) {
            val empty = TextView(this).apply {
                text = "لا توجد أحداث مسجلة حالياً."
                setTextColor(getColor(R.color.muted))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, dp(12))
            }
            listLogsContainer.addView(empty)
            return
        }

        logs.take(40).forEachIndexed { idx, entry ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }

            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val tvTitle = TextView(this).apply {
                text = entry.title
                setTextColor(getColor(R.color.pure_white))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val tvTime = TextView(this).apply {
                text = NetworkUtils.formatTime(entry.timestampMs)
                setTextColor(getColor(R.color.dim))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                textDirection = View.TEXT_DIRECTION_LTR
                fontFeatureSettings = "tnum"
            }

            top.addView(tvTitle)
            top.addView(tvTime)

            val tvDetail = TextView(this).apply {
                text = entry.detail
                setTextColor(getColor(R.color.silver))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(0, dp(2), 0, 0)
            }

            row.addView(top)
            row.addView(tvDetail)
            listLogsContainer.addView(row)

            if (idx < logs.take(40).lastIndex) {
                val div = View(this).apply {
                    setBackgroundColor(getColor(R.color.divider))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        1
                    )
                }
                listLogsContainer.addView(div)
            }
        }
    }

    private fun renderBackgroundChecklist() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoring = pm.isIgnoringBatteryOptimizations(packageName)
        tvBatteryStatus.text = if (ignoring) {
            "استثناء البطارية: مفعل ✓"
        } else {
            "استثناء البطارية: غير مفعل"
        }
        btnBatteryAllow.text = if (ignoring) "مفعل" else "تفعيل"
        stylePill(btnBatteryAllow, !ignoring)

        val notifGranted = if (Build.VERSION.SDK_INT >= 33) {
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        tvNotifStatus.text = if (notifGranted) {
            "إذن الإشعارات: مفعل ✓"
        } else {
            "إذن الإشعارات: غير مفعل"
        }
        btnNotifAllow.text = if (notifGranted) "مفعل" else "سماح"
        stylePill(btnNotifAllow, !notifGranted)

        btnToggleBoot.text = if (prefs.bootAutoStart) "مفعل" else "معطل"
        stylePill(btnToggleBoot, prefs.bootAutoStart)

        btnToggleAutoRestart.text = if (prefs.autoRestartOnSwipe) "مفعل" else "معطل"
        stylePill(btnToggleAutoRestart, prefs.autoRestartOnSwipe)
    }

    private fun askNotificationPermissionIfFirstTime() {
        if (Build.VERSION.SDK_INT >= 33) {
            val sp = getPreferences(Context.MODE_PRIVATE)
            if (!sp.getBoolean("asked_notif", false)) {
                sp.edit().putBoolean("asked_notif", true).apply()
                if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
                }
            }
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
            } else {
                toast("إذن الإشعارات مفعل بالفعل")
            }
        } else {
            toast("مفعل تلقائياً على هذا الإصدار")
        }
    }

    private fun requestBatteryExemption() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (pm.isIgnoringBatteryOptimizations(packageName)) {
                toast("مستثنى من توفير البطارية بالفعل")
                return
            }
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                openAppSettings()
            }
        }
    }

    private fun openAppSettings() {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            toast("تعذر فتح إعدادات التطبيق")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VPN) {
            val target = pendingDnsActivation
            pendingDnsActivation = null
            if (resultCode == RESULT_OK && target != null) {
                DnsVpnService.startOrSwitch(this, target)
                toast("تم تفعيل ${target.name} (${target.primary})")
            } else if (resultCode != RESULT_OK) {
                toast("تم إلغاء صلاحية تفعيل DNS")
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIF) {
            renderBackgroundChecklist()
        }
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        toast("تم نسخ: $text")
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    companion object {
        private const val REQ_VPN = 4001
        private const val REQ_NOTIF = 4002
    }
}
