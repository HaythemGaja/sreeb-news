# Sreeb News (سريب) v1.0

Haystack-like personalized news for Android TV. Plan + locked decisions:
`~/workspace/your_files/Sreeb-News-Plan.md`.

- Package `com.mizan.sreebnews`, versionCode 1, minSdk 26, target/compile 34.
- Pinned signer: `~/workspace/.keystores/sreebnews-debug.keystore`
  (cert SHA-256 ee93daf9…), absolute path in `app/build.gradle.kts`.
- Clips: official YouTube channels only (27 verified 2026-12-17 by feed
  author match), public channel/UULF feeds, official embedded player.
- Live: iptv-org channels.json + streams.json join, news category,
  known networks first, HTTPS preferred, stream failover.
- Headlines: publisher RSS + Google News geo/topic/search RSS layered.
- Weather Open-Meteo, location ipapi.co auto-detect + confirm/edit.
- All personalization on-device (SharedPreferences). No account/keys/ads.

Build (offline recipe):
```
export JAVA_HOME=~/workspace/.tools/jdk-17.0.11+9
export ANDROID_HOME=~/workspace/.android-sdk ANDROID_SDK_ROOT=$ANDROID_HOME
export GRADLE_USER_HOME=~/workspace/.gradle/sreeb-news
export _JAVA_OPTIONS="-Djava.net.preferIPv4Stack=true"
~/workspace/.tools/gradle-8.7/bin/gradle :app:testDebugUnitTest :app:assembleDebug --offline
```
JUnit is flat-file in `app/libs/` (offline cache lacks its metadata).
16 unit tests in `app/src/test/.../LogicTest.kt`.
