#!/bin/bash
# Use tools from the android-roomeq-dev image.
# ANDROID_HOME and GRADLE_USER_HOME live in the image and, in the persistent
# container, in its writable layer. Only /workspace is bind-mounted.
set -euo pipefail

if [[ -d /workspace ]] && [[ -n "${ANDROID_HOME:-}" ]]; then
  printf 'sdk.dir=%s\n' "${ANDROID_HOME}" > /workspace/local.properties
fi

if [[ -f /workspace/gradlew ]]; then
  chmod +x /workspace/gradlew || true
fi

exec "$@"
