#!/usr/bin/env bash
# 아이콘 원본(gscode-icon.svg)으로 파비콘을 만들어 플랫폼·템플릿·샘플에 복사합니다. 사용법은 README.md에 있습니다.
#   bash docs/assets/brand/build-icons.sh
# 변환은 일회용 Alpine 컨테이너(rsvg-convert, ImageMagick)에서 하므로 프로젝트 의존성이 없습니다. Docker만 있으면 됩니다.
set -euo pipefail

BRAND=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$BRAND/../../.." && pwd)
TARGETS=(
  deployment/frontend/public
  ops/frontend/public
  tools/local-login/public
  development-guardrail/templates/frontend/frontend/public
  development-guardrail/templates/fullstack/frontend/public
  infra/k8s/local/samples/static-site
)
win_path() { if command -v cygpath >/dev/null; then cygpath -w "$1"; else printf '%s' "$1"; fi; }

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
cp "$BRAND/gscode-icon.svg" "$WORK/favicon.svg"
MSYS_NO_PATHCONV=1 docker run --rm -v "$(win_path "$WORK"):/work" -w /work alpine:3.22 sh -euc '
  apk add --no-cache -q rsvg-convert imagemagick >/dev/null
  for size in 16 32 48; do rsvg-convert -w "$size" -h "$size" favicon.svg -o "icon-$size.png"; done
  magick icon-16.png icon-32.png icon-48.png favicon.ico
  # iOS는 홈 화면 아이콘의 모서리를 직접 둥글게 자르므로 배경을 꽉 채운 정사각형으로 만듭니다.
  sed "s/ rx=\"[0-9.]*\"//" favicon.svg > square.svg
  rsvg-convert -w 180 -h 180 square.svg -o apple-touch-icon.png
  rm icon-*.png square.svg
'
for target in "${TARGETS[@]}"; do
  mkdir -p "$ROOT/$target"
  cp "$WORK/favicon.svg" "$WORK/favicon.ico" "$WORK/apple-touch-icon.png" "$ROOT/$target/"
  echo "복사: $target"
done
echo "오류 화면에도 넣으려면: cd deployment/frontend && npm run build:error-pages"
