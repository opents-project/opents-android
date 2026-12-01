# OpenTS for Android

Native Kotlin and Material 3 client for TeamSpeak 3. The Rust client core is imported from the revision recorded in `vendor/APPLE_REVISION` and exposed through generated UniFFI Kotlin bindings.

## Build and check

Use JDK 17, Android SDK Platform 36, NDK 29.0.14206865, CMake, Rust and cargo-ndk 4.1.2. Set `ANDROID_HOME` to the SDK and `ANDROID_NDK_HOME` to the matching NDK.

```sh
rustup target add aarch64-linux-android x86_64-linux-android
cargo install --locked --version 4.1.2 cargo-ndk
./scripts/build-core.sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

The native build targets arm64 and x86_64. Pass `arm64-v8a` or `x86_64` to build the core for only one ABI in a clean checkout. The app targets Android API 26 and newer.

## Updates

Set `-Popents.updateFeed=https://updates.example/open-ts.json` in builds that should check for updates. The app checks when opened and offers manual check, download and installation in Updates. Android displays the system install confirmation. Each channel has an independent entry and all published APKs use increasing Android version codes and the same signing certificate.

```json
{
  "stable": {
    "versionCode": 10,
    "versionName": "1.0.0",
    "apk": "https://updates.example/OpenTS.apk",
    "sha256": "<64 hex characters>"
  }
}
```

Set `-Popents.versionCode` and `-Popents.versionName` for a versioned build. Additional keys are `prerelease` and `snapshot`. The debug CI workflow builds APK artifacts with no update endpoint. See [功能对照与验收](docs/验收.md) for current coverage.
