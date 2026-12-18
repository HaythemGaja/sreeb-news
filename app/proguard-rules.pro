# Sreeb News R8 keep rules (release).
# libVLC JNI + media3 reflection/service loading must survive minify.
-keep class org.videolan.** { *; }
-keep class androidx.media3.** { *; }
-dontwarn org.videolan.**
-dontwarn androidx.media3.**
