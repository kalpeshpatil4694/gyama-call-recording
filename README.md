# Voice Note Studio

WhatsApp call recording

## Overview
- **Platform:** ANDROID
- **Category:** APP
- **Lifecycle Stage:** REVIEW
- **Repository:** `kalpeshpatil4694/gyama-call-recording`
- **Latest Build Version:** `v4`

## Key Features
- Build call recording (ANDROID) per approved plan
- Add chat-style navigation for accessing recorded audio clips
- Change: STEP 4 AUDIT REVISION & UPGRADE for call recording:
Resolve / implement ALL selected audit f
- application cha nav gyama audio theva

## Tech Stack & Toolchain
- **Stack:** Kotlin, Jetpack Compose, Material 3
- **Android Toolchain:** Gradle 8.14.9 · AGP 8.13.2 · JDK 17 · Kotlin 2.1.21 · SDK 35
- **JDK:** 17 | **AGP:** 8.13.2 | **Gradle:** 8.14.9
- **SDK Targets:** `minSdk 26`, `targetSdk 35`, `compileSdk 35`

## Key Project Files
- `build.gradle.kts` — Root Gradle plugins (AGP 8.13.2, Kotlin 2.1.21)
- `app/build.gradle.kts` — Android module config (SDK 35, JDK 17, Compose 2026.12.00)
- `app/src/main/java/com/gyama/generated/callrecording/model/AppModel.kt` — Immutable state models and domain entities
- `app/src/main/java/com/gyama/generated/callrecording/engine/AppEngine.kt` — Core domain rules, state transitions, and validation
- `app/src/main/java/com/gyama/generated/callrecording/ui/AppScreen.kt` — Interactive Jetpack Compose screens and controls
- `app/src/main/java/com/gyama/generated/callrecording/MainActivity.kt` — Thin Android ComponentActivity entry wiring theme and screens

## Build & Test
- Run unit tests: `./gradlew :app:testDebugUnitTest`
- Run Android lint: `./gradlew :app:lintDebug`
- Build debug APK: `./gradlew :app:assembleDebug`
- Build release APK: `./gradlew :app:assembleRelease`