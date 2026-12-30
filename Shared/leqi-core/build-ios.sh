#!/bin/bash
set -euo pipefail
export PATH="${CARGO_HOME:-$HOME/.cargo}/bin:/opt/homebrew/bin:/usr/local/bin:$PATH"
cd "$SRCROOT/Shared/leqi-core"
export CARGO_TARGET_DIR="$DERIVED_FILE_DIR/cargo"
slices=()
for arch in $ARCHS; do
  case "$PLATFORM_NAME:$arch" in
    iphoneos:arm64) target=aarch64-apple-ios ;;
    iphonesimulator:arm64) target=aarch64-apple-ios-sim ;;
    iphonesimulator:x86_64) target=x86_64-apple-ios ;;
    *) echo "error: Unsupported Rust destination $PLATFORM_NAME $arch"; exit 1 ;;
  esac
  cargo build --locked --offline --release --target "$target"
  slices+=("$CARGO_TARGET_DIR/$target/release/libleqi_core.a")
done
xcrun lipo -create "${slices[@]}" -output "$DERIVED_FILE_DIR/libleqi_core.a"
