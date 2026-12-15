# OpenTS for Android

Native Kotlin and Material 3 client for TeamSpeak 3. The Rust client core is imported from the revision recorded in `vendor/APPLE_REVISION` and exposed through generated UniFFI Kotlin bindings.

[Sound pack format and TS3 import / 音效包制作与 TS3 导入](SOUND_PACKS.md)

## Build and check

Use JDK 17, Android SDK Platform 36, NDK 29.0.14206865, CMake, Rust and cargo-ndk 4.1.2. Set `ANDROID_HOME` to the SDK and `ANDROID_NDK_HOME` to the matching NDK.

```sh
rustup target add aarch64-linux-android x86_64-linux-android
cargo install --locked --version 4.1.2 cargo-ndk
./scripts/build-core.sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

The native build uses Cargo’s release profile for arm64 and x86_64 in all APKs. Only host-side binding generation uses debug artifacts. Pass `arm64-v8a` or `x86_64` to build the core for only one ABI in a clean checkout. The app targets Android API 26 and newer.

## Updates

The app checks for updates on cold start and offers manual check, download and installation in Updates. Android asks for system confirmation before installing. Distribution candidates use the Android repository's GitHub Releases for the HTTPS feed and APKs. Each candidate defaults to its build channel and preserves any channel the user has already selected. Published APKs share the distribution certificate and a single increasing sequence of Android version codes across stable, prerelease and snapshot.

Debug CI builds have no update endpoint. To build against a test feed, set `-Popents.updateFeed` to its HTTPS URL. Set `-Popents.updateChannel`, `-Popents.versionCode` and `-Popents.versionName` to override the defaults. See [Android 更新发布](docs/更新发布.md) for the production contract and release procedure, and [功能对照与验收](docs/验收.md) for device evidence.

## Signed CI builds

In GitHub Actions, open **Android CI** and choose **Run workflow** on `main`. Select **Build and verify an APK with the OpenTS distribution certificate**. Select `none` for a signing test or enter a channel, version code and version name to stage an update candidate. A separate runner signs the APK and checks the pinned distribution certificate SHA-256 fingerprint. The workflow retains the resulting Actions artifact for seven days. The signing workflow uses repository Secrets named `RELEASE_ANDROID_KEYSTORE_BASE64`, `RELEASE_ANDROID_KEYSTORE_PASSWORD`, `RELEASE_ANDROID_KEY_ALIAS` and `RELEASE_ANDROID_KEY_PASSWORD`.
