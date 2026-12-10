#!/usr/bin/env bash
set -euo pipefail

project_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$project_dir"
./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease --no-daemon "$@"
mkdir -p prebuilt
install -m 644 app/build/outputs/apk/release/app-release-unsigned.apk prebuilt/MaterialFiles.apk
sha256sum prebuilt/MaterialFiles.apk
