#!/bin/bash
# Check the final signed watchOS device product, not just the Xcode build settings.
set -euo pipefail
app="${1:?Provide the signed WatchHRV.app path}"
codesign --verify --strict "$app"
python3 - "$app" <<'PY'
import pathlib, plistlib, subprocess, sys
path = pathlib.Path(sys.argv[1])
info = plistlib.loads((path / "Info.plist").read_bytes())
if info.get("WKWatchOnly") is not True or "bluetooth-central" not in info.get("UIBackgroundModes", []):
    sys.exit("Missing standalone watch or Bluetooth background mode")
if not all(info.get(key) for key in ("NSBluetoothAlwaysUsageDescription", "NSHealthShareUsageDescription")):
    sys.exit("Missing Bluetooth or HealthKit permission description")
entitlements = plistlib.loads(subprocess.check_output(
    ["codesign", "-d", "--entitlements", ":-", str(path)], stderr=subprocess.DEVNULL))
for key in ("com.apple.developer.healthkit", "com.apple.developer.healthkit.background-delivery"):
    if entitlements.get(key) is not True:
        sys.exit("Missing signed entitlement: " + key)
print("PASS", info["CFBundleShortVersionString"], "standalone, BLE background, HealthKit delivery")
PY
