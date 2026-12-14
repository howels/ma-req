#!/usr/bin/env bash
# Start the Room EQ AVD with SDK and AVD homes inside this repository.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export ANDROID_HOME="$ROOT/.android-sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export ANDROID_SDK_HOME="$ROOT/.android"
export ANDROID_AVD_HOME="$ROOT/.android/avd"
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$PATH"
exec emulator -avd roomeq_api35 \
  -gpu swiftshader_indirect \
  -no-snapshot \
  -no-boot-anim \
  -accel on \
  -netdelay none \
  -netspeed full \
  -dns-server 8.8.8.8 \
  "$@"
