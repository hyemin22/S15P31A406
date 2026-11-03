#!/usr/bin/env bash
set -euo pipefail

# 빌드 도구가 준비된 Linux 환경에서 실행한다. 이 스크립트는 도구를 설치·변경하지 않는다.
for tool in pwsh makensis python3; do
  command -v "$tool" >/dev/null || { echo "필수 빌드 도구가 없습니다: $tool" >&2; exit 1; }
done
pwsh -NoProfile -File tools/start-launcher/ci/build-release.ps1
python3 tools/start-launcher/ci/release.py verify \
  --directory release/launcher \
  --bundle deployment/backend/build/launcher-bundle/gscode-start.zip \
  --production
