# HANDOFF — SplitBox

## Done
- Hardened `FastZipReader.kt` (ZIP64 EOCD/extra-field bounds, Central Directory `Int.MAX_VALUE` & overflow checks, Local File Header & payload slice bounds) and `BundleMetadataParser.kt` (path-traversal rejection on XAPK OBB expansion paths via `SplitSelector.isSafeEntryPath`).
- Extracted pure archive-inspection core in `BundleInspector.kt` and expanded `SplitSelector.kt` edge handling.
- Expanded JVM unit test suite from 3 → 5 test classes (**39 tests passing**: `FastZipReaderTest` 13, `SplitSelectorTest` 10, `BundleInspectorTest` 6, `BundleMetadataParserTest` 6, `HelpersAndModelsTest` 4).

## Current state
- `JAVA_HOME=/home/eren/.gemini/antigravity/scratch/.toolchain/jdk-21 bg-build ./gradlew testDebugUnitTest`: **39/39 passed** (0 failures, 0 errors).
- Compact, modular codebase (all source files < 700 lines) with clean Git baseline on `main`.

## Next
- Clean baseline ready for feature work or release builds (`assembleDebug` / `assembleRelease`).
