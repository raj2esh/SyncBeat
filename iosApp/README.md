# SyncBeat iOS (source only: NOT built or run)
This folder contains SwiftUI / AVFoundation / Network.framework source written to mirror the Android app and consume the shared Kotlin
Multiplatform module (`shared`, targets iosArm64/iosSimulatorArm64/iosX64). **It was written on a Linux machine: it has never been compiled,
linked or run.** Kotlin/Native iOS targets also cannot be built on Linux (Gradle disables them). Everything below needs verification on a Mac with Xcode.
## To build (on macOS)
1. `./gradlew :shared:assembleSyncBeatSharedXCFramework` (add an XCFramework `binaries.framework` block for the ios targets first; see docs/IOS_BUILD.md).
2. Create an Xcode iOS App target "SyncBeat", add these files, embed the generated `SyncBeatShared.xcframework`.
3. Info.plist: `NSLocalNetworkUsageDescription`, `NSBonjourServices` = [`_syncbeat._tcp`], `UIBackgroundModes` = [`audio`].
