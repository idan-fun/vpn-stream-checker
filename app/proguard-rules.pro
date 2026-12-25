# Keep WireGuard JNI classes and callbacks used by libwg-go.so
-keep class com.wireguard.** { *; }
-dontwarn com.wireguard.**

# Keep app data models
-keep class com.streamchecker.vpn.model.** { *; }

# Keep OkHttp / Kotlin coroutines internals
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
