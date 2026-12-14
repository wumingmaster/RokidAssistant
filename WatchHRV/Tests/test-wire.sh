#!/bin/bash
# Run with swiftc, java and javac on PATH. Pass the Android checkout when separate.
set -eu
cd "$(dirname "$0")"
android="$(cd "$1" && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
sed '/^import CoreBluetooth/,$d' ../DirectHRV.swift > "$tmp/HRVKey.swift"
xcrun swiftc "$tmp/HRVKey.swift" main.swift -o "$tmp/swift-key"
javac -d "$tmp" "$android/Android/app/src/main/java/party/xiaoyu/leqi/HrvSession.java" Check.java
cd "$tmp"
java party.xiaoyu.leqi.Check
