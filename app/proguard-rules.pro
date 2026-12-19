-dontobfuscate
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable
-keep class tv.tvstreamer.BuildConfig { *; }
-keep class tv.tvstreamer.** extends android.content.BroadcastReceiver { *; }
# EncryptedSharedPreferences (Tink + protobuf lite)
-keep class * extends com.google.crypto.tink.shaded.protobuf.GeneratedMessageLite { *; }
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.checkerframework.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn com.google.api.client.**
-dontwarn org.joda.time.**
-dontwarn com.google.crypto.tink.util.KeysDownloader

# Media3 media source factories & extractors (DefaultMediaSourceFactory loads factories via reflection)
-keep class androidx.media3.exoplayer.hls.HlsMediaSource$Factory { <init>(...); }
-keep class androidx.media3.exoplayer.dash.DashMediaSource$Factory { <init>(...); }
-keep class androidx.media3.exoplayer.rtsp.RtspMediaSource$Factory { <init>(...); }
-keep class androidx.media3.exoplayer.smoothstreaming.SsMediaSource$Factory { <init>(...); }
-keep class androidx.media3.extractor.** implements androidx.media3.extractor.Extractor { <init>(...); }
