# SplitBox — Project Guide

Lightweight Android (Kotlin + Jetpack Compose, AGP 9.2.1) split-APK / app-bundle installer.

## Commands (wrap heavy runs with `bg-build`, max 4 jobs)
- Unit tests: `JAVA_HOME=/home/eren/.gemini/antigravity/scratch/.toolchain/jdk-21 bg-build ./gradlew testDebugUnitTest`
- Android Lint: `JAVA_HOME=/home/eren/.gemini/antigravity/scratch/.toolchain/jdk-21 bg-build ./gradlew lintDebug`
- Diagnostics (adb): `./scripts/read-logs.sh` (`files/diagnostics.log`)
- Debug APK: `JAVA_HOME=/home/eren/.gemini/antigravity/scratch/.toolchain/jdk-21 bg-build ./gradlew assembleDebug`

## Architecture
- `app/src/main/java/com/splitbox/installer/core/`: `BundleInspector.kt`, `BundleInstallerEngine.kt`, `SplitSelector.kt`, `FastZipReader.kt`.
- `app/src/main/java/com/splitbox/installer/ui/`: `SplitBoxApp.kt`, `MainViewModel.kt`, `components/InstallSheet.kt`.

## Working Rules
- Keep ZIP parsing (`FastZipReader.kt`) and split selection (`SplitSelector.kt`) fast and allocation-lean.
- Never commit `local.properties`, `build/`, or keystores.
