#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../../.."
: "${LAUNCHER_S3_BUCKET:?업로드할 S3 버킷을 설정하세요}"
: "${CI_COMMIT_SHA:?GitLab 체크아웃 커밋이 필요합니다}"
command -v aws >/dev/null || { echo 'AWS CLI가 필요합니다.' >&2; exit 1; }
export AWS_PAGER=""
python3 tools/start-launcher/ci/release.py publish \
  --directory release/launcher \
  --bundle deployment/backend/build/launcher-bundle/gscode-start.zip \
  --bucket "$LAUNCHER_S3_BUCKET" \
  --prefix "${LAUNCHER_S3_PREFIX:-launchers/production}" \
  --commit "$CI_COMMIT_SHA"
