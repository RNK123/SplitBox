# HANDOFF — SplitBox

## Done
- Initialized Git repository with clean `.gitignore` (excludes `build/`, `.gradle/`, `.kotlin/`, `local.properties`, APKs, keystores).
- Added project guide in `GEMINI.md` with JDK 21 Gradle commands and core/UI map.

## Current state
- Clean Git baseline on `main` (Android Kotlin + Jetpack Compose split-APK / app-bundle installer; AGP 9.2.1).
- Compact, modular codebase (`FastZipReader.kt`, `SplitSelector.kt`, `BundleInspector.kt`, `BundleInstallerEngine.kt`).

## Next
- Expand unit tests for `FastZipReader` / `SplitSelector` edge cases when making core changes.
