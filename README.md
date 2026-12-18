# Sreeb News (سريب) v1.0

Haystack-like personalized news for Android TV. Plan + locked decisions:
`~/workspace/your_files/Sreeb-News-Plan.md`.

- Package `com.mizan.sreebnews`, versionCode 26 (v1.25), minSdk 26, target/compile 34.
- Pinned signer cert SHA-256 ee93daf9… (same since v1.0, updates in
  place). Keystore path/passwords come from env vars or a git-ignored
  `keystore.properties` — never committed (see `app/build.gradle.kts`).
- Clips: official YouTube channels only (27 verified 2026-12-17 by feed
  author match), public channel/UULF feeds, official embedded player.
- Live: iptv-org channels.json + streams.json join, news category,
  known networks first, HTTPS preferred, stream failover.
- Headlines: publisher RSS + Google News geo/topic/search RSS layered.
- Weather Open-Meteo, location ipapi.co auto-detect + confirm/edit.
- All personalization on-device (SharedPreferences). Optional YouTube sign-in; no keys/ads of ours.

Build (offline recipe):
```
export JAVA_HOME=~/workspace/.tools/jdk-17.0.11+9
export ANDROID_HOME=~/workspace/.android-sdk ANDROID_SDK_ROOT=$ANDROID_HOME
export GRADLE_USER_HOME=~/workspace/.gradle/sreeb-news
export _JAVA_OPTIONS="-Djava.net.preferIPv4Stack=true"
export SREEB_KEYSTORE=~/workspace/.keystores/sreebnews-debug.keystore
export SREEB_STORE_PASSWORD=... SREEB_KEY_ALIAS=sreebnews SREEB_KEY_PASSWORD=...
~/workspace/.tools/gradle-8.7/bin/gradle :app:testDebugUnitTest :app:assembleRelease --offline
```
JUnit is flat-file in `app/libs/` (offline cache lacks its metadata).
Unit tests live in `app/src/test/.../` (`LogicTest`, `AuditRegressionTest`,
`YouTubeEmbedTest`, `AuditFixesTest`); run them with `:app:testDebugUnitTest`.

## Building from a clean checkout

With JDK 17, SDK Platform 34, and Build Tools 34.0.0, set `ANDROID_HOME` and run
`bash gradlew :app:testDebugUnitTest :app:assembleRelease`. The shipped build is
the non-debuggable, R8-minified release build (v1.25+, audit S1) — do not ship
`assembleDebug`, which is debuggable and would expose app data (including the
optional YouTube session) to `adb run-as`. A clean checkout resolves libVLC
3.7.6 and AndroidX WebKit from Maven/Google Maven. Set `SREEB_KEYSTORE` (+
password/alias env vars) to the original signer for in-place upgrades; without
it the release APK is unsigned and cannot update the original installation. For emulator builds use
`-PsreebAbis=x86_64` (or `x86` for a 32-bit TV image).

## Home player check

Use one clip known to allow embedding. Verify Home plays past 0:00, the CC and
speed controls still work, and going fullscreen then pressing Back preserves the
position to the nearest second. Background during startup and verify it doesn't
run through clips. A clip-specific embed error can advance; a player setup,
autoplay, or startup failure stays on the current clip with an OK-to-retry note.
For a playback failure, `adb logcat -d -s SreebPlayer SreebPerf` reports the player
bootstrap stage, YouTube code, and app timing checkpoints.
