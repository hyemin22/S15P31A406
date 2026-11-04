#!/usr/bin/env bash
# Verify 단계: 앱 저장소의 GIT_REF를 Jenkins 작업 공간의 src/로 받고, 받은 커밋 SHA를 $CI_STATE/commit-sha에 남깁니다.
# 사용자 코드를 실행하지 않습니다. 심볼릭 링크는 일반 파일로 받아(core.symlinks=false) Jenkins 쪽 파일을 가리킬 수 없게 합니다.
#
# 환경 변수: REPO_URL, GIT_REF, GITLAB_BASE_URL, GITLAB_TOKEN(Clone용 읽기 토큰)
# 빌드 로그는 사용자에게 보여 주므로 저장소 주소와 GitLab 주소를 남기지 않습니다.
source "$(dirname "$0")/lib.sh"

# 환경 변수나 주소 검증에서 실패해도 이전 검사 결과를 현재 실패로 보고하지 않습니다.
mkdir -p "$CI_STATE"
: >"$CI_STATE/failures.jsonl"
: >"$CI_STATE/warnings.jsonl"

: "${REPO_URL:?REPO_URL이 필요합니다}"
: "${GIT_REF:?GIT_REF가 필요합니다}"
: "${GITLAB_BASE_URL:?Jenkins에 GITLAB_BASE_URL이 설정되지 않았습니다}"
: "${GITLAB_TOKEN:?Jenkins에 GitLab Clone 토큰이 설정되지 않았습니다}"

# Clone 토큰을 다른 곳에 보내지 않도록 GitLab 주소 아래의 저장소만 받습니다.
case "$REPO_URL" in
  "${GITLAB_BASE_URL%/}"/*.git) ;;
  *) fail "저장소 주소가 Jenkins에 설정된 GitLab 주소 아래에 있지 않습니다." ;;
esac
# git 옵션으로 읽히지 않도록 브랜치·태그·커밋 이름에 쓰는 문자만 받습니다.
if [[ ! $GIT_REF =~ ^[A-Za-z0-9._/][A-Za-z0-9._/-]*$ ]]; then
  fail "GIT_REF 형식이 올바르지 않습니다: $GIT_REF"
fi

export GIT_TERMINAL_PROMPT=0
rm -rf src "$CI_STATE"
mkdir -p "$CI_STATE"
git init -q src

# 토큰은 셸 변수로만 넘깁니다. 명령줄과 .git/config에 남지 않습니다.
git_src() {
  git -C src \
    -c core.symlinks=false \
    -c credential.helper= \
    -c credential.helper='!f() { test "$1" = get && echo username=gscode-ci && echo "password=$GITLAB_TOKEN"; }; f' \
    "$@"
}

# git 오류 메시지에서 저장소 주소를 지웁니다.
print_git_error() {
  local message
  message=$(cat "$1")
  message=${message//"$REPO_URL"/<저장소>}
  message=${message//"${GITLAB_BASE_URL%/}"/<GitLab>}
  echo "$message" >&2
}

log "소스를 받습니다: $GIT_REF"
errors="$CI_STATE/git-error.log"
# 브랜치, 태그, 전체 커밋 SHA는 그 커밋만 받습니다. 짧은 SHA는 브랜치와 태그를 모두 받은 뒤 찾습니다.
commit=
if git_src fetch -q --depth 1 --no-tags "$REPO_URL" "$GIT_REF" 2>"$errors"; then
  commit=$(git_src rev-parse FETCH_HEAD)
elif git_src fetch -q --no-tags "$REPO_URL" '+refs/heads/*:refs/remotes/origin/*' '+refs/tags/*:refs/tags/*' 2>>"$errors"; then
  commit=$(git_src rev-parse -q --verify "refs/remotes/origin/$GIT_REF^{commit}" \
    || git_src rev-parse -q --verify "$GIT_REF^{commit}") || commit=
fi
if [ -z "$commit" ]; then
  print_git_error "$errors"
  fail "저장소에서 $GIT_REF 를 받지 못했습니다. 브랜치 이름이나 커밋 SHA가 맞는지, Jenkins Clone 토큰에 저장소 읽기 권한이 있는지 확인하세요."
fi

git_src checkout -q --detach "$commit"
echo "$commit" >"$CI_STATE/commit-sha"
log "커밋 $commit 을 받았습니다."
