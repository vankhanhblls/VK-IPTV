# Toi uu va lam roi ma nguon (R8) cho ban release
-optimizationpasses 5
-allowaccessmodification
-overloadaggressively
-repackageclasses 'x'
-renamesourcefileattribute 'x'

# Xoa log debug
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
    public static int i(...);
}

# Giu nguyen Entry Points Android Manifest
-keep public class com.vankhanh.iptv.MainActivity { *; }
-keep public class com.vankhanh.iptv.tv.BootReceiver { *; }
-keep public class com.vankhanh.iptv.tv.TvHomeSyncReceiver { *; }

# Giu Media3 ExoPlayer & ViewBinding & TvProvider on dinh
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
-keep class androidx.tvprovider.** { *; }
-dontwarn androidx.tvprovider.**
-keep class * implements androidx.viewbinding.ViewBinding {
    public static ** inflate(...);
    public static ** bind(...);
}
-dontwarn kotlin.annotations.jvm.**
-dontwarn org.checkerframework.**
