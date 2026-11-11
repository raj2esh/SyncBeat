# Android build
Local edit in /home/raj/SyncBeat, build on himtenduh (~/RJ/SyncBeat) with the DocuSmart toolchain (JDK 21, SDK 35-37, Gradle 9.8.2). AGP 9.5.0 + Kotlin 2.4.21 + KMP `com.android.kotlin.multiplatform.library`, Media3 1.11.1, ktor-network 3.6.1.
```
./sync.sh
./gw.sh :shared:jvmTest :androidApp:lintDebug :androidApp:assembleDebug :androidApp:bundleRelease :androidApp:assembleRelease :desktopPeer:installDist
```
`gw.sh` uses the toolchain `gradle` (the wrapper cannot download Gradle on that server). Outputs: androidApp/build/outputs/{apk,bundle}; copies in build-output/. Real-device helpers: tools/realtest.sh (laptop host + phone guest), tools/acoustic.sh, tools/killhost.sh. Debug builds accept `am start ... --es debug_import <folder>` to import audio for testing; dev prefs (observeOnly, testChannel, testGain) are read from SharedPreferences "dev".
