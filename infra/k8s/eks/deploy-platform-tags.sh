#!/bin/sh
# 플랫폼 저장소 master 파이프라인(deploy-platform job)이 새로 올린 이미지 태그를 배포 정의 저장소 platform/values.yaml에 커밋합니다.
# Argo CD(gscode-platform-apps)가 그 커밋을 운영에 반영합니다(S15P31A406-223, ADR 0023).
#
# 사용법: sh deploy-platform-tags.sh <태그 폴더> <배포 정의 저장소 주소(쓰기 토큰 포함)>
#   <태그 폴더>/<키> 파일마다 내용(태그)을 images.<키>.tag에 넣습니다. 키는 auth, deploymentBackend, deploymentFrontend,
#   opsBackend, opsFrontend입니다.
# 같은 커밋에서 platform/size-guard.yaml도 platform/values.yaml의 deploymentBackend 태그에 맞춥니다(S15P31A406-387).
#   루트 Application(gscode-bootstrap)이 이 파일을 값으로 읽어 앱 마이그레이션 Job의 크기 확인 이미지로 씁니다(ADR 0035 4·13절).
#   이미지 주소에 레지스트리가 들어가므로 ECR_REGISTRY(<계정>.dkr.ecr.<리전>.amazonaws.com)가 있어야 씁니다.
# 다른 커밋과 겹쳐 push가 거절되면 최신 master를 다시 받아 같은 변경을 다시 적용합니다(rebase하지 않음).
set -eu

TAGS_DIR=$(cd "$1" && pwd)
REPO_URL=$2
FILE=platform/values.yaml
GUARD_FILE=platform/size-guard.yaml
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

KEYS=$(ls "$TAGS_DIR")
SUMMARY=$(for k in $KEYS; do printf '%s=%s ' "$k" "$(cat "$TAGS_DIR/$k")"; done)

git clone --quiet --depth 1 --branch master "$REPO_URL" "$WORK/repo"
cd "$WORK/repo"
git config user.name "GSCode Platform CI"
git config user.email "gscode-platform-ci@noreply.lab.ssafy.com"

apply_tags() {
  for k in $KEYS; do
    tag=$(cat "$TAGS_DIR/$k")
    grep -q "^  $k:\$" "$FILE" || { echo "$FILE에 images.$k가 없습니다." >&2; exit 1; }
    # images.<키> 블록의 tag 줄만 바꿉니다.
    sed -i "/^  $k:\$/,/^    tag:/ s/^    tag: .*/    tag: \"$tag\"/" "$FILE"
  done
  write_size_guard
}

# 크기 확인 이미지는 배포 플랫폼 이미지와 같은 태그입니다. 이번에 배포 플랫폼을 올리지 않았어도 파일이 없거나 어긋나면 맞춥니다.
write_size_guard() {
  if [ -z "${ECR_REGISTRY:-}" ]; then
    echo "ECR_REGISTRY가 없어 $GUARD_FILE을 쓰지 않습니다." >&2
    return
  fi
  backend_tag=$(sed -n '/^  deploymentBackend:$/,/^    tag:/ s/^    tag: "\(.*\)"$/\1/p' "$FILE")
  [ -n "$backend_tag" ] || { echo "$FILE에서 images.deploymentBackend.tag를 읽지 못했습니다." >&2; exit 1; }
  cat > "$GUARD_FILE" <<EOF
# 앱 마이그레이션 Job의 크기 확인 이미지(플랫폼 저장소 ADR 0035 4·13절). 손으로 고치지 않습니다.
# 플랫폼 저장소 master 파이프라인(infra/k8s/eks/deploy-platform-tags.sh)이 platform/values.yaml의 deploymentBackend 태그로 씁니다.
# 루트 Application(gscode-bootstrap)이 argocd 차트의 값 파일로 읽고, 명령(command)은 플랫폼 저장소 bootstrap.sh가 넣습니다.
env:
  databaseServer:
    sizeGuard:
      image: "$ECR_REGISTRY/gscode/deployment-backend:$backend_tag"
EOF
}

for attempt in 1 2 3; do
  apply_tags
  git add "$FILE"
  [ ! -f "$GUARD_FILE" ] || git add "$GUARD_FILE"
  if git diff --cached --quiet; then
    echo "이미 같은 태그입니다: $SUMMARY"
    exit 0
  fi
  git commit --quiet -m "chore: 플랫폼 앱 이미지 ${CI_COMMIT_SHORT_SHA:-} 배포

$SUMMARY
플랫폼 저장소 커밋 ${CI_COMMIT_SHA:-}
파이프라인 ${CI_PIPELINE_URL:-}"
  if git push --quiet origin HEAD:master; then
    echo "배포 정의 저장소에 커밋했습니다: $SUMMARY"
    git log --oneline -1
    exit 0
  fi
  echo "push가 거절되어 최신 master로 다시 시도합니다($attempt/3)."
  git fetch --quiet --depth 1 origin master
  git reset --quiet --hard FETCH_HEAD
done
echo "배포 정의 저장소에 커밋하지 못했습니다." >&2
exit 1
