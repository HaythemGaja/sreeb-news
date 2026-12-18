# Sreeb News (سريب) for Android TV

Version 1.26 • versionCode 27 • com.mizan.sreebnews

Sreeb plays an on-device personalized newscast from official YouTube embeds and offers free public live news channels. The catalog at this revision has 89 clip sources across 13 country editions. No Sreeb account or API key is required. See [PRIVACY.md](PRIVACY.md).

## Using the TV remote

Home has a top navigation row, categories, a left rail for Headlines or Up Next, playback controls and up to four live shortcuts. The mint outline indicates focus. The Playing marker identifies the current video. A matching video is required for every headline. When a category lacks matches, the rail identifies an All fallback, or displays an empty message if there are no matches anywhere.

- Select the stage or fullscreen button to hide the Home interface. The same embedded player stays mounted. Back restores Home. Press OK in fullscreen to pause or resume. Left and Right seek ten seconds per press or repeat. Channel Up and Down select the next or previous clip.
- Home controls include previous, play or pause, next, captions, speed, refresh and fullscreen. The player can only offer the captions and rates that YouTube supplies.
- After completion, normal queues exclude the video, including after reopening the app. Watched replays available clips. Clearing history explicitly resets the exclusion. IDs already discarded by older releases cannot be reconstructed.
- Clip-specific errors advance past unavailable videos until no distinct eligible candidate remains. A player, connection or WebView setup error offers retry. Update Android System WebView if the origin-restricted messaging feature is unavailable.
- Under Live, Right on a channel previews it. Right or OK on the preview opens fullscreen. Up and Down change channels with the overlay hidden. Last switches to the preceding channel. Playback tries libVLC before Media3 and alternate streams.
- The location control opens the place editor, or offers Bloomington for an unconfirmed Indianapolis or Bloomington estimate. Settings also offers the full setup and location editor.

## Reproduce the release

Use JDK 17, Android SDK Platform 36, Build Tools 34.0.0 and Gradle 8.7. The project uses AGP 8.5.2, Kotlin 1.9.24, Compose compiler 1.5.14, target SDK 34 and minimum SDK 26. Google Maven and Maven Central are required on an empty cache. The libVLC 3.7.6 Maven dependency excludes its incompatible transitive Kotlin 2.2 standard library. The project supplies the Kotlin runtime.

```sh
bash gradlew :app:testDebugUnitTest :app:assembleRelease
```

The default ABIs include armeabi-v7a and arm64-v8a. Keep armeabi-v7a for Onn and Mi Box. For an isolated x86 emulator use -PsreebAbis=armeabi-v7a,x86. Never use debug builds for a personal Google session. The release is non-debuggable with R8 and resource shrinking.

The release is unsigned unless the original signing configuration is supplied locally. The existing environment variables are SREEB_KEYSTORE, SREEB_STORE_PASSWORD, SREEB_KEY_ALIAS and SREEB_KEY_PASSWORD. Alternatively use an ignored keystore.properties with storeFile, storePassword, keyAlias and keyPassword. Keep key material outside this repository. Verify the complete signing certificate against an authentic installed release before updating a device. Do not uninstall an existing copy to resolve a signing mismatch.

## Acceptance checks

Test setup and skip, confirmed location after relaunch, audio, single playback, failed clips, the last unwatched clip, focus movement, search, history, live channel changes and fullscreen transitions on each TV. Check signed-out playback and optional Google sign-in separately. Record the device WebView version. Filter logcat for SreebNav, SreebPlayer, SreebLive and SreebPerf. The exact video counts log reports matched videos by category before fallback. The headlines filter line distinguishes shown, matched and fallback.

The app relies on public publisher RSS, Google News, official YouTube feeds, iptv-org, Open-Meteo and optional ipapi.co estimates. Availability, geography, ads, sign-in and embedding restrictions depend on providers. RSS matches and category labels are inferred from titles and sources, so errors and thin categories are possible. Sreeb has no licensed cable or Haystack catalog and does not extract YouTube streams.
