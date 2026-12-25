package com.netpulse.pro

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

object BenchmarkEngine {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    @Volatile var isScanningDns = false
    @Volatile var isScanningServers = false
    @Volatile var lastDnsResults: List<DnsResult> = emptyList()
    @Volatile var lastServerResults: List<ServerResult> = emptyList()

    fun scanDns(
        context: Context,
        onProgress: (percent: Int) -> Unit,
        onComplete: (List<DnsResult>) -> Unit
    ) {
        if (isScanningDns) return
        isScanningDns = true
        val appCtx = context.applicationContext
        executor.execute {
            val meta = NetworkUtils.inspectNetwork(appCtx)
            AppState.routerGatewayIp = meta.gatewayIp
            AppState.detectedRouterDns = meta.primaryDnsIp
            val list = Catalog.baseDnsList(meta.primaryDnsIp)
            val results = mutableListOf<DnsResult>()
            val total = list.size.coerceAtLeast(1)

            list.forEachIndexed { idx, preset ->
                val samples = mutableListOf<Long>()
                var okCount = 0
                val attempts = 3
                repeat(attempts) {
                    val probe = NetworkUtils.probeUdpDns(preset.primary, "google.com", 1300)
                    if (probe.ok && probe.rttMs >= 0L) {
                        okCount++
                        samples.add(probe.rttMs)
                    }
                }
                val bestMedian = if (samples.isEmpty()) -1L else {
                    samples.sort()
                    samples[samples.size / 2]
                }
                results.add(DnsResult(preset, bestMedian, okCount, attempts))
                val pct = ((idx + 1) * 100) / total
                mainHandler.post { onProgress(pct) }
            }

            results.sortWith(compareBy<DnsResult> { !it.isReachable }.thenBy { if (it.isReachable) it.latencyMs else Long.MAX_VALUE })
            lastDnsResults = results
            isScanningDns = false
            mainHandler.post { onComplete(results) }
        }
    }

    fun scanServers(
        onProgress: (percent: Int) -> Unit,
        onComplete: (List<ServerResult>) -> Unit
    ) {
        if (isScanningServers) return
        isScanningServers = true
        executor.execute {
            val list = Catalog.SERVERS
            val results = mutableListOf<ServerResult>()
            val total = list.size.coerceAtLeast(1)

            list.forEachIndexed { idx, srv ->
                val samples = mutableListOf<Long>()
                repeat(3) {
                    val probe = NetworkUtils.probeTcp(srv.host, srv.port, 1600)
                    if (probe.ok && probe.rttMs >= 0L) samples.add(probe.rttMs)
                }
                val ok = samples.isNotEmpty()
                val sorted = samples.sorted()
                val median = if (ok) sorted[sorted.size / 2] else -1L
                val jitter = NetworkUtils.computeJitter(samples)
                results.add(ServerResult(srv, median, jitter, ok))
                val pct = ((idx + 1) * 100) / total
                mainHandler.post { onProgress(pct) }
            }

            results.sortWith(compareBy<ServerResult> { !it.success }.thenBy { if (it.success) it.latencyMs else Long.MAX_VALUE })
            lastServerResults = results
            isScanningServers = false
            mainHandler.post { onComplete(results) }
        }
    }
}
