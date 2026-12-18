# Sreeb News R8 keep rules (v1.25 release).
# libVLC JNI + media3 reflection/service loading must survive minify.
-keep class org.videolan.** { *; }
-keep class androidx.media3.** { *; }
-dontwarn org.videolan.**
-dontwarn androidx.media3.**
# App entry points / Compose runtime are kept by AGP defaults; the JS
# bridge is a WebMessage listener (no @JavascriptInterface reflection
# on the primary path), but keep the legacy fallback method name.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
