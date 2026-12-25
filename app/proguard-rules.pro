-repackageclasses 'p'
-allowaccessmodification
-optimizationpasses 5

-keep public class com.netpulse.pro.MainActivity
-keep public class com.netpulse.pro.KeepAliveService
-keep public class com.netpulse.pro.DnsVpnService
-keep public class com.netpulse.pro.BootReceiver

-keep public class com.netpulse.pro.SparklineView {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

-keep public class com.netpulse.pro.DataRingView {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

-dontwarn kotlin.**
