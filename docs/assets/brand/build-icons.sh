#!/usr/bin/env bash
# 원본(gs-symbol.png, gs-symbol.ico)으로 파비콘을 만들어 플랫폼·템플릿·샘플·정적 게이트웨이에 복사합니다. 사용법은 README.md에 있습니다.
#   bash docs/assets/brand/build-icons.sh
# 변환은 일회용 Alpine 컨테이너(ImageMagick)에서 하므로 프로젝트 의존성이 없습니다. Docker만 있으면 됩니다.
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
  # 앱 주소의 /favicon.ico 등을 플랫폼이 대신 응답합니다(정적 게이트웨이 8082, README 참고).
  infra/k8s/platform/static-gateway/icons
)
# 헤더 로고(GscLogo.vue)가 번들에 넣는 그림입니다. favicon.svg 안의 PNG와 같습니다.
LOGO_TARGETS=(
  deployment/frontend/src/assets
  ops/frontend/src/assets
)
win_path() { if command -v cygpath >/dev/null; then cygpath -w "$1"; else printf '%s' "$1"; fi; }

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
cp "$BRAND/gs-symbol.png" "$BRAND/gs-symbol.ico" "$WORK/"
MSYS_NO_PATHCONV=1 docker run --rm -v "$(win_path "$WORK"):/work" -w /work alpine:3.22 sh -euc '
  apk add --no-cache -q imagemagick >/dev/null
  # 벡터 원본이 없으므로 받은 비트맵을 그대로 씁니다. 모양을 다시 그리지 않습니다.
  cp gs-symbol.ico favicon.ico
  # 오류 화면·머리말이 favicon.svg를 data: 주소로 넣으므로 PNG를 높이 128px로 줄입니다.
  magick gs-symbol.png -resize x128 -strip -define png:compression-level=9 logo.png
  # SVG 파비콘은 PNG를 넣은 래퍼입니다. 원본(330×342)을 342×342 안 가운데에 둡니다(가로 여백 6).
  printf "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 342 342\"><image x=\"6\" width=\"330\" height=\"342\" href=\"data:image/png;base64,%s\"/></svg>\n" \
    "$(base64 -w 0 logo.png)" > favicon.svg
  # iOS는 홈 화면 아이콘의 투명 영역을 검게 칠하므로 흰 배경에 여백(20px)을 두고 가운데 맞춥니다.
  magick -size 180x180 xc:white \( gs-symbol.png -resize 140x140 \) -gravity center -composite \
    -strip -define png:compression-level=9 apple-touch-icon.png
'
for target in "${TARGETS[@]}"; do
  mkdir -p "$ROOT/$target"
  cp "$WORK/favicon.svg" "$WORK/favicon.ico" "$WORK/apple-touch-icon.png" "$ROOT/$target/"
  echo "복사: $target"
done
for target in "${LOGO_TARGETS[@]}"; do
  cp "$WORK/logo.png" "$ROOT/$target/gs-symbol.png"
  echo "복사: $target/gs-symbol.png"
done
echo "오류 화면에도 넣으려면: cd deployment/frontend && npm run build:error-pages"
