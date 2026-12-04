# RPG Auto-Roller (Android / Kotlin, minSdk 26)

A lightweight floating auto-roller overlay built in Kotlin for landscape RPG character creation screens.

## Features
- **Floating Collapsible Control Panel** (`SYSTEM_ALERT_WINDOW`): Dark-themed compact overlay that docks cleanly without obstructing the left-hand stat column.
- **Gesture Auto-Tapper** (`AccessibilityService`): Dispatches taps on the `RANDOMIZE` button via `dispatchGesture`.
- **On-Device Screen OCR** (`MediaProjection` + [Google ML Kit Text Recognition 16.0.1](https://mvnrepository.com/artifact/com.google.mlkit/text-recognition/16.0.1)): Bundled Latin script model reads stats offline with zero network calls.
- **Pixel-Font Image Preprocessing** (`ImagePreprocessor.kt`): Crops each stat box, upscales 2× using nearest-neighbor scaling, computes an Otsu grayscale luminance threshold, and inverts white-on-dark-gray pixel digits to crisp black-on-white padded images.
- **Auto-Detect + Manual Fallback**: Scans the full landscape screen to locate `RANDOMIZE` and all 6 stat boxes (`STR`, `AGI`, `SPI`, `MND`, `RES`, `SPD`), plus a **Manual Adjust** toggle with 1 draggable crosshair target and 6 draggable, resizable scan boxes saved to `SharedPreferences`.
- **Configurable Rolling Loop**: Adjustable 100ms–2000ms tap delay slider, Min/Max inputs per stat plus optional Total Points minimum (blank = ignored), live status indicator, and vibration + audio tone alert on match.

## Setup in Android Studio
1. Open the `RpgAutoRoller` folder in Android Studio (Arctic Fox / Ladybug or newer with JDK 17).
2. Let Gradle sync (`compileSdk = 35`, `minSdk = 26`).
3. Build and install on an Android 8.0+ (API 26+) device.
4. In the app:
   - Grant **Display Over Other Apps**.
   - Enable **RPG Auto-Roller Tapper** in Accessibility Settings.
   - Tap **Launch Floating Overlay** and approve the screen capture prompt.
5. Switch to your landscape RPG character creation screen, tap **Auto-Detect** (and fine-tune with **Manual: ON** if needed), set your Min/Max targets, and tap **START**.

## Building on Android (Code on the Go / Gradle 9.6.1)
- Configured for **Gradle 9.6.1**, **Android Gradle Plugin 9.3.1** (built-in Kotlin), and **Kotlin 2.3.21**.
- In **Code on the Go**, turn **Offline Mode** OFF in **Preferences → Build & Run → Gradle** for the first sync so Gradle can download Google ML Kit (`com.google.mlkit:text-recognition:16.0.1`).
