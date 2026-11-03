#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../../.."
for tool in java pwsh makensis python3; do
  command -v "$tool" >/dev/null || { echo "필수 빌드 도구가 없습니다: $tool" >&2; exit 1; }
done
python3 -m unittest discover -s tools/start-launcher/ci/tests
bash gradlew --no-daemon :deployment:launcherBundle :deployment:verifyLauncherBundle
bash tools/start-launcher/ci/package.sh
