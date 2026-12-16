# OpsDeck — R8 / ProGuard Release Keep Rules

# 1. Bundled Xray-core Go/gomobile JNI bindings (app/libs/libv2ray.aar)
-keep class libv2ray.** { *; }
-keep class go.** { *; }
-dontwarn libv2ray.**
-dontwarn go.**

# 2. JSch SSH / SFTP & EdDSA crypto providers (loaded dynamically by class name)
-keep class com.jcraft.jsch.** { *; }
-keep class net.i2p.crypto.eddsa.** { *; }
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn com.jcraft.jsch.**
-dontwarn org.ietf.jgss.**
-dontwarn javax.security.auth.**

# 3. Gson reflection serialization for Fleet, VPN, and Telemetry models
-keepattributes Signature, *Annotation*, EnclosingMethod, InnerClasses
-keep class com.opsdeck.app.model.** { *; }
-keep class com.opsdeck.app.vpn.** { *; }
-keep class com.google.gson.** { *; }

# 4. WorkManager & AndroidX Service entrypoints
-keep class com.opsdeck.app.work.** { *; }
-keep class com.opsdeck.app.vpn.OpsDeckVpnService { *; }
-keep class com.opsdeck.app.vpn.VpnQuickSettingsTileService { *; }
-keep class com.opsdeck.app.vpn.VpnBootReceiver { *; }
-keep class com.opsdeck.app.vpn.VpnStatusWidgetProvider { *; }
-keep class com.opsdeck.app.vpn.VpnWidgetToggleReceiver { *; }
-keep class com.opsdeck.app.vpn.VpnToggleActivity { *; }
-keep class * extends androidx.work.Worker { *; }
-keep class * extends androidx.work.CoroutineWorker { *; }

# 5. Kotlin coroutines & Compose runtime metadata
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-dontwarn kotlinx.coroutines.**

# 6. OkHttp / Okio optional JVM platform classes
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.jsse.**

# 7. Tink Crypto & AndroidX Security (EncryptedSharedPreferences)
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**
-keep class androidx.security.crypto.** { *; }
-dontwarn androidx.security.crypto.**

# 8. opsdeck-config interchange format: Gson DTOs + reflection-based unknown-field preservation (ConfigResidue)
-keep class com.opsdeck.app.config.** { *; }

# 9. WorkManager's Room database is instantiated reflectively (WorkDatabase_Impl); R8 full mode strips it otherwise,
#    crashing androidx.startup.InitializationProvider on launch of every release build.
-keep class * extends androidx.room.RoomDatabase { <init>(); }
-keep class androidx.work.impl.WorkDatabase_Impl { *; }
-dontwarn androidx.room.paging.**

# 10. Gson TypeToken subclasses (e.g. `object : TypeToken<Map<String, String>>() {}` in domain/ and ui/) need their
#     generic signature; R8 full mode strips it from classes outside the keep rules above -> ExceptionInInitializerError.
-keep,allowobfuscation,allowshrinking class com.google.gson.reflect.TypeToken
-keep,allowobfuscation,allowshrinking class * extends com.google.gson.reflect.TypeToken
-keep class com.opsdeck.app.domain.** { *; }

# 11. Compose viewModel() reflectively invokes AndroidViewModel(Application) / ViewModel() constructors;
#     R8 full mode can strip secondary constructors when a DI primary constructor exists.
-keepclassmembers class * extends androidx.lifecycle.AndroidViewModel {
    public <init>(android.app.Application);
}
-keepclassmembers class * extends androidx.lifecycle.ViewModel {
    public <init>();
}

# 12. Retain @SerializedName fields across all packages even if future DTOs live outside model/config/vpn.
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# 13. MainActivity & explicit @Keep annotations
-keep class com.opsdeck.app.MainActivity { *; }
-keep @androidx.annotation.Keep class * { *; }
-keepclassmembers class * {
    @androidx.annotation.Keep *;
}
