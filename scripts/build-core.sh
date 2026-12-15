#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export PATH="$(dirname "$(rustup which rustc)"):$PATH"
export CARGO_TARGET_DIR="$PWD/build/rust"
export LIBOPUS_NO_PKG=1 LIBOPUS_STATIC=1 CMAKE_POLICY_VERSION_MINIMUM=3.5
manifest=vendor/core/Cargo.toml
output="$PWD/app/build/generated/core"
cargo build --locked --manifest-path "$manifest" --features bindgen --bin bindgen
cargo build --locked --manifest-path "$manifest" --lib
case "$(uname -s)" in Darwin) ext=dylib;; Linux) ext=so;; esac
mkdir -p "$output/kotlin"
(cd vendor/core && "$CARGO_TARGET_DIR/debug/bindgen" generate --no-format --library "$CARGO_TARGET_DIR/debug/libopents_core.$ext" --language kotlin --out-dir "$output/kotlin")
abis=("$@")
if [ "${#abis[@]}" -eq 0 ]; then abis=(arm64-v8a x86_64); fi
for abi in "${abis[@]}"; do
  (
    export OPENTS_ANDROID_ABI="$abi"
    export CMAKE_TOOLCHAIN_FILE="$PWD/scripts/android-toolchain.cmake"
    cd vendor/core
    cargo ndk -P 26 -t "$abi" -o "$output/jniLibs" build --locked --release --lib
  )
done
