# Meadow Flap 2.5D — Native Android Studio Project (Kotlin)

Complete native Android Studio Gradle project (`com.meadowflap.game`) built with Kotlin, `SurfaceView`, `AudioTrack`, and all bundled 2.5D meadow backgrounds, solid-cap 2.5D pillars, and the 2.5D bird sprite.

## Included Native Features
- **3 Arcade Modes (`Classic`, `Breezy`, `Meadow Dash`)** with per-mode persistent `SharedPreferences` high scores, bobbing 2.5D pillars in Dash, and collectible golden dewdrops.
- **Seamless 2.5D Biomes & Solid Pillars**: Horizontal ping-pong tiling across 6 non-repeating biome backgrounds (`4.6s` smoothstep crossfade + horizon mist) and 4 non-repeating closed-cap 2.5D pillar sets.
- **Automatic Day → Noon → Night & Random Weather**: Extended cycles (`26s` per time phase, `24–36s` random Sunny/Rain/Snowfall weather), nighttime fireflies and a PNG sun.
- **Animated Bird & Haptics**: A resolution-independent bird with glasses, wing-beat flutter, tumbling feathers, ground shadow, crash flash/shake, tactile feedback and a playful cat encounter.
- **Native Pause, Mute & Back Navigation**: Top-right Pause and Mute controls, `OnBackPressedDispatcher` pause/menu flow, and notch/cutout fullscreen immersion.

## Open & Build in Android Studio
1. Extract `meadow-flap-android-kotlin.zip` (or copy the `android-kotlin` folder).
2. In **Android Studio** (Ladybug or newer), choose **File → Open…** and select the `android-kotlin` folder.
3. Wait for Gradle Sync (configured with AGP `8.7.2`, Kotlin `2.0.21`, Gradle `8.9`, `compileSdk = 35`, `minSdk = 24`).
4. Click **Run ▶** to install on an Android device/emulator, or choose **Build → Build Bundle(s) / APK(s) → Build APK(s)** to generate `app/build/outputs/apk/debug/app-debug.apk`.


## Continuous Integration
Every push to `main` (and every pull request) runs `.github/workflows/android.yml` on GitHub Actions: JDK 17 + Gradle `8.9`, then `assembleDebug`. The built `app-debug.apk` is uploaded as the `meadowflap-debug-apk` artifact of the workflow run, so no local Android SDK is needed to get an installable build.

To build locally with the checked-in wrapper, use `./gradlew assembleDebug` (`chmod +x gradlew` once after a fresh clone, or `bash gradlew assembleDebug`).


Sun artwork: Twemoji, Copyright 2020 Twitter, Inc. and other contributors, licensed under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Source: https://github.com/twitter/twemoji
