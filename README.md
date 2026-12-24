# Outliner for Android

https://github.com/user-attachments/assets/3e716047-6098-4b28-8dcb-cd830517d569

[Open the MP4](./promo/promo.mp4)

A small, offline Android outliner. Build an outline from nested bullets, fold a branch to focus, and pick up where you left off. Rust owns the outline, editing rules, and local storage; a thin Java activity displays native Android controls.

- Use **+ Item** for a top-level bullet. Select a bullet and use **+ Child** to nest one beneath it.
- Tap a selected parent again to fold or unfold its children.
- Use **Actions** (or long-press a bullet) to edit, indent, outdent, or delete it. Deleting a parent asks for confirmation before removing the branch.
- Changes save automatically to the app's private storage. No network permission, account, cloud backup, or sync. Uninstalling or clearing app storage removes the outline. This is a separate app from legacy Outlinec and does not read or migrate its data.

<img src="outliner-android.png" width="340" alt="The Android app showing a sample outline with nested tasks">

## Build and install

Use Linux or macOS, JDK 17, stable Rust, the Android SDK Platform 35, Build Tools 35.0.0 and NDK 27.2.12479018. Install `zip` and add the Android platform tools to `PATH`. With Android SDK command-line tools installed:

```sh
sdkmanager 'platforms;android-35' 'build-tools;35.0.0' 'ndk;27.2.12479018' 'platform-tools'
export ANDROID_SDK_ROOT=/path/to/android/sdk
rustup target add aarch64-linux-android x86_64-linux-android
cargo test --locked
bash build-apk.sh
adb install -r build/android/outliner-rust-debug.apk
```

The script creates a debug-signed APK for arm64-v8a and x86_64, for Android 7.0 (API 24) or newer. `ANDROID_NDK_HOME` and `ANDROID_BUILD_TOOLS` can point to specific installed tool directories. Use the same local debug keystore when rebuilding to install updates over this app without clearing its data. This is not a Play Store release.

## Source layout

- `outliner.rs`: Rust outline engine, JSON storage, and JNI entry point.
- `MainActivity.java`: Native Android UI and serialized calls to Rust.
- `tests.rs`: Rust tests for nesting, branch visibility, UTF-8 edits, and atomic-save failure handling.

MIT licensed.
