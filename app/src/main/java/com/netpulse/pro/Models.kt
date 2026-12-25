package com.netpulse.pro

enum class KeepAliveProtocol(val code: String, val label: String, val desc: String) {
    UDP_DNS(
        "udp_dns",
        "UDP DNS",
        "UDP DNS هو الأخف لاستهلاك الشريحة ويمنع نوم إشارة 3G في رامي ليفي (موصى به)."
    ),
    TCP_443(
        "tcp_443",
        "TCP 443",
        "اتصال TCP حقيقي إلى أقرب خادم لقياس البنج الفعلي للألعاب والتصفح."
    ),
    HTTP_204(
        "http_204",
        "HTTP 204",
        "طلب HTTP/1.1 خفيف جداً يتحقق من استجابة الإنترنت الحقيقية وإبقاء جلسة الراوتر حية."
    ),
    DUAL(
        "dual",
        "راوتر + نت",
        "يفحص بوابة راوتر DWR-921 والإنترنت معاً لمعرفة هل التقطيع من الواي فاي أم من برج 3G."
    );

    companion object {
        fun fromCode(code: String?): KeepAliveProtocol {
            return values().firstOrNull { it.code == code } ?: UDP_DNS
        }
    }
}

data class DnsPreset(
    val id: String,
    val name: String,
    val tag: String,
    val primary: String,
    val secondary: String,
    val dotHost: String,
    val isRouterLocal: Boolean = false
)

data class DnsResult(
    val preset: DnsPreset,
    val latencyMs: Long,
    val successCount: Int,
    val totalCount: Int
) {
    val isReachable: Boolean get() = latencyMs >= 0L
}

data class ServerPreset(
    val id: String,
    val name: String,
    val region: String,
    val host: String,
    val port: Int = 443
)

data class ServerResult(
    val server: ServerPreset,
    val latencyMs: Long,
    val jitterMs: Long,
    val success: Boolean
)

data class LogEntry(
    val timestampMs: Long,
    val title: String,
    val detail: String
)

object Catalog {
    fun baseDnsList(routerDnsIp: String?): List<DnsPreset> {
        val list = mutableListOf<DnsPreset>()
        if (!routerDnsIp.isNullOrBlank()) {
            list.add(
                DnsPreset(
                    id = "router_dhcp",
                    name = "راوتر DWR-921 / ISP",
                    tag = "محلي تلقائي",
                    primary = routerDnsIp,
                    secondary = "1.1.1.1",
                    dotHost = "",
                    isRouterLocal = true
                )
            )
        }
        list.addAll(
            listOf(
                DnsPreset(
                    id = "cf",
                    name = "Cloudflare",
                    tag = "سرعة فائقة",
                    primary = "1.1.1.1",
                    secondary = "1.0.0.1",
                    dotHost = "one.one.one.one"
                ),
                DnsPreset(
                    id = "cf_sec",
                    name = "Cloudflare Security",
                    tag = "حماية خبيثة",
                    primary = "1.1.1.2",
                    secondary = "1.0.0.2",
                    dotHost = "security.cloudflare-dns.com"
                ),
                DnsPreset(
                    id = "google",
                    name = "Google Public DNS",
                    tag = "ثبات عالمي",
                    primary = "8.8.8.8",
                    secondary = "8.8.4.4",
                    dotHost = "dns.google"
                ),
                DnsPreset(
                    id = "quad9_fast",
                    name = "Quad9 Fast",
                    tag = "بدون تصفية",
                    primary = "9.9.9.10",
                    secondary = "149.112.112.10",
                    dotHost = "dns10.quad9.net"
                ),
                DnsPreset(
                    id = "quad9",
                    name = "Quad9 Secure",
                    tag = "حماية عالية",
                    primary = "9.9.9.9",
                    secondary = "149.112.112.112",
                    dotHost = "dns.quad9.net"
                ),
                DnsPreset(
                    id = "adguard",
                    name = "AdGuard DNS",
                    tag = "مانع إعلانات",
                    primary = "94.140.14.14",
                    secondary = "94.140.15.15",
                    dotHost = "dns.adguard-dns.com"
                ),
                DnsPreset(
                    id = "opendns",
                    name = "OpenDNS",
                    tag = "Cisco",
                    primary = "208.67.222.222",
                    secondary = "208.67.220.220",
                    dotHost = "dns.opendns.com"
                ),
                DnsPreset(
                    id = "controld",
                    name = "Control D",
                    tag = "غير مفلتر",
                    primary = "76.76.2.0",
                    secondary = "76.76.10.0",
                    dotHost = "p0.freedns.controld.com"
                ),
                DnsPreset(
                    id = "nextdns",
                    name = "NextDNS Public",
                    tag = "استجابة سريعة",
                    primary = "45.90.28.0",
                    secondary = "45.90.30.0",
                    dotHost = "dns.nextdns.io"
                ),
                DnsPreset(
                    id = "cleanbrowsing",
                    name = "CleanBrowsing",
                    tag = "حماية أمنية",
                    primary = "185.228.168.9",
                    secondary = "185.228.169.9",
                    dotHost = "security-filter-dns.cleanbrowsing.org"
                )
            )
        )
        return list
    }

    val SERVERS = listOf(
        ServerPreset("cf_edge", "Cloudflare Edge", "أقرب عقدة Anycast", "1.1.1.1", 443),
        ServerPreset("gg_edge", "Google Edge", "أقرب عقدة Google", "connectivitycheck.gstatic.com", 443),
        ServerPreset("aws_il", "تل أبيب • AWS IL", "il-central-1 محلي", "dynamodb.il-central-1.amazonaws.com", 443),
        ServerPreset("aws_mil", "ميلان • إيطاليا", "eu-south-1 المتوسط", "dynamodb.eu-south-1.amazonaws.com", 443),
        ServerPreset("aws_fra", "فرانكفورت • ألمانيا", "eu-central-1 ألعاب", "dynamodb.eu-central-1.amazonaws.com", 443),
        ServerPreset("aws_zrh", "زيورخ • سويسرا", "eu-central-2 أوروبا", "dynamodb.eu-central-2.amazonaws.com", 443),
        ServerPreset("het_nbg", "نورمبرغ • ألمانيا", "Hetzner EU", "nbg1-speed.hetzner.com", 443),
        ServerPreset("aws_par", "باريس • فرنسا", "eu-west-3 أوروبا", "dynamodb.eu-west-3.amazonaws.com", 443),
        ServerPreset("aws_lon", "لندن • بريطانيا", "eu-west-2 أوروبا", "dynamodb.eu-west-2.amazonaws.com", 443),
        ServerPreset("aws_dub", "أيرلندا • أوروبا", "eu-west-1 غرب أوروبا", "dynamodb.eu-west-1.amazonaws.com", 443),
        ServerPreset("aws_sto", "ستوكهولم • السويد", "eu-north-1 الشمال", "dynamodb.eu-north-1.amazonaws.com", 443),
        ServerPreset("het_hel", "هلسنكي • فنلندا", "Hetzner North", "hel1-speed.hetzner.com", 443)
    )
}
