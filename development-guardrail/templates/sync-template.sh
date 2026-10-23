#!/bin/sh
# 표준 템플릿 폴더 하나를 템플릿 저장소의 기본 브랜치에 스냅샷 커밋으로 올립니다.
# 플랫폼은 프로젝트를 만들 때 템플릿 저장소를 Fork하므로, 템플릿 저장소의 루트가 템플릿 폴더의 내용과 같아야 합니다.
#
# 사용: sync-template.sh <템플릿 폴더 이름(frontend|fullstack)> <템플릿 저장소 Clone 주소>
#   SOURCE_REV: 올릴 플랫폼 저장소 커밋 (기본 HEAD)
#
# GitLab CI의 sync-templates job이 master 병합 때 실행합니다(.gitlab-ci.yml).
# 템플릿 저장소에 직접 커밋한 내용은 다음 동기화 때 덮어씁니다. 바뀐 내용이 없으면 커밋하지 않습니다.
set -eu

[ $# -eq 2 ] || { echo "사용: $0 <템플릿 폴더 이름> <템플릿 저장소 Clone 주소>" >&2; exit 2; }
name=$1
remote=$2
src="development-guardrail/templates/$name"
sha=$(git rev-parse --verify "${SOURCE_REV:-HEAD}^{commit}")

git cat-file -e "$sha:$src" 2>/dev/null || { echo "$src 폴더가 $sha 커밋에 없습니다." >&2; exit 1; }

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

# 빈 저장소(커밋 없음)도 받을 수 있습니다. 이때 브랜치 이름은 git 기본값을 따릅니다.
# git은 오류 메시지의 주소에서 토큰을 지우고, GitLab도 마스킹한 변수 값을 로그에서 가립니다.
git clone --quiet --depth 1 "$remote" "$work/repo"
repo="$work/repo"
branch=$(git -C "$repo" symbolic-ref --short HEAD)

# 원본에서 지운 파일도 사라지도록 추적 중인 파일을 모두 지우고 원본 폴더 내용으로 다시 채웁니다.
git -C "$repo" rm -r -q --ignore-unmatch -- .
git archive "$sha:$src" | tar -x -C "$repo"
git -C "$repo" add -A

if git -C "$repo" diff --cached --quiet; then
  echo "$name: 바뀐 내용이 없어 커밋하지 않습니다."
  exit 0
fi

short=$(git rev-parse --short "$sha")
git -C "$repo" -c user.name="GSCode Template Sync" -c user.email="noreply@gscode.invalid" \
  commit --quiet -m "chore: 표준 템플릿 동기화 (S15P31A406@$short)" -m "원본: $src ($sha)"
git -C "$repo" push --quiet origin "HEAD:$branch"
echo "$name: $branch 브랜치에 $short 커밋의 템플릿을 올렸습니다."
