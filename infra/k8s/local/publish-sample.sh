#!/usr/bin/env bash
# 로컬 통합(E2E) 테스트에서 Jenkins 파이프라인(S15P31A406-52)의 산출물을 흉내 냅니다.
# - static   : samples/static-site를 OCI 아티팩트로 Harbor에 올리고, 같은 내용을 SeaweedFS의 digest 경로에 올립니다.
# - container: 샘플 이미지(mendhak/http-https-echo)를 Harbor에 올립니다. 플랫폼 표준처럼 8080에서 듣고 /actuator/health에 200으로 답하며,
#              받은 요청(헤더, pod 이름)을 JSON으로 돌려줘 라우팅과 헤더 정리를 확인할 수 있습니다.
# 그다음 선택에 따라 배포 플랫폼에 웹훅(HOOK-01)을 보내거나, 플랫폼 대신 배포 정의 저장소에 커밋합니다.
# 도구(crane, oras, aws-cli)는 컨테이너로 실행하므로 따로 설치하지 않습니다.
#
# 사용법: bash infra/k8s/local/publish-sample.sh <static|container> [옵션]
#   --app <도메인>-<프로젝트 ID>  앱 이름. 기본은 static: sample-static-901, container: sample-api-902
#   --deployment-id <배포 ID>     기본은 <프로젝트 ID>-<무작위 32자>
#   --webhook                     배포 플랫폼(http://localhost:8080)에 HOOK-01을 보냅니다. DB에 그 프로젝트 ID의 앱이 있어야 반영됩니다.
#   --commit                      플랫폼 대신 배포 정의 저장소(.env의 DEPLOY_REPO_BRANCH)에 release를 넣고 개발 주소를 바꿉니다.
#   --promote                     --commit과 함께: 공개 주소도 이 release로 바꿉니다(승격).
#   bash infra/k8s/local/publish-sample.sh remove --app <앱>   배포 정의 저장소에서 앱을 지웁니다.
set -euo pipefail

KIND=${1:-}
shift || true
APP=
DEPLOYMENT_ID=
WEBHOOK=false
COMMIT=false
PROMOTE=false
while [ $# -gt 0 ]; do
  case "$1" in
    --app) APP=$2; shift 2 ;;
    --deployment-id) DEPLOYMENT_ID=$2; shift 2 ;;
    --webhook) WEBHOOK=true; shift ;;
    --commit) COMMIT=true; shift ;;
    --promote) PROMOTE=true; shift ;;
    *) echo "알 수 없는 옵션: $1" >&2; exit 2 ;;
  esac
done
case "$KIND" in
  static) APP=${APP:-sample-static-901}; TYPE=STATIC_WEBSITE ;;
  container) APP=${APP:-sample-api-902}; TYPE=FE_BE ;;
  remove) [ -n "$APP" ] || { echo "--app이 필요합니다." >&2; exit 2; }; COMMIT=true ;;
  *) sed -n '2,15p' "$0"; exit 2 ;;
esac
if ! [[ "$APP" =~ ^([a-z0-9][a-z0-9-]*)-([0-9]+)$ ]]; then
  echo "앱 이름은 <도메인>-<프로젝트 ID> 형식이어야 합니다: $APP" >&2; exit 2
fi
DOMAIN=${BASH_REMATCH[1]}
PROJECT_ID=${BASH_REMATCH[2]}
NAMESPACE=app-$PROJECT_ID
DEPLOYMENT_ID=${DEPLOYMENT_ID:-$PROJECT_ID-$(openssl rand -hex 16)}

ROOT=$(git rev-parse --show-toplevel)
ENV_FILE="$ROOT/.env"
env_value() { grep -E "^$1=" "$ENV_FILE" | tail -1 | cut -d= -f2- || true; }
REGISTRY_HOST=host.docker.internal:18084
S3_BUCKET=$(env_value S3_STATIC_BUCKET); S3_BUCKET=${S3_BUCKET:-gscode-static}
SAMPLE_DIR="$ROOT/infra/k8s/local/samples/static-site"
win_path() { if command -v cygpath >/dev/null; then cygpath -w "$1"; else printf '%s' "$1"; fi; }

# --- 1. 산출물 ---------------------------------------------------------------
IMAGE_NAME=
STATIC_ROOT=
if [ "$KIND" != remove ]; then
  ROBOT_NAME=$(env_value HARBOR_ROBOT_NAME)
  ROBOT_SECRET=$(env_value HARBOR_ROBOT_SECRET)
  [ -n "$ROBOT_SECRET" ] || { echo ".env에 HARBOR_ROBOT_*가 없습니다. bash infra/k8s/local/bootstrap.sh 를 먼저 실행합니다." >&2; exit 1; }
  REF="$REGISTRY_HOST/apps/$APP:$DEPLOYMENT_ID"

  if [ "$KIND" = container ]; then
    ARCH=$(kubectl --context docker-desktop get nodes -o jsonpath='{.items[0].status.nodeInfo.architecture}')
    DIGEST=$(MSYS_NO_PATHCONV=1 docker run --rm --entrypoint sh gcr.io/go-containerregistry/crane:debug -c "
      crane auth login $REGISTRY_HOST -u '$ROBOT_NAME' -p '$ROBOT_SECRET' --insecure >/dev/null 2>&1 &&
      crane copy --insecure --platform linux/$ARCH docker.io/mendhak/http-https-echo:39 $REF >/dev/null 2>&1 &&
      crane digest --insecure $REF")
  else
    DIGEST=$(printf '%s' "$ROBOT_SECRET" | MSYS_NO_PATHCONV=1 docker run --rm -i -v "$(win_path "$SAMPLE_DIR"):/work/dist:ro" -w /work \
      ghcr.io/oras-project/oras:v1.3.5 push --plain-http -u "$ROBOT_NAME" --password-stdin \
      --artifact-type application/vnd.gscode.static-website.v1 "$REF" dist --format go-template='{{.digest}}')
  fi
  [[ "$DIGEST" =~ ^sha256:[0-9a-f]{64}$ ]] || { echo "Harbor에 올리지 못했습니다: $DIGEST" >&2; exit 1; }
  IMAGE_NAME="$REGISTRY_HOST/apps/$APP@$DIGEST"
  echo "산출물: $IMAGE_NAME"

  if [ "$KIND" = static ]; then
    STATIC_ROOT="/$APP/sha256-${DIGEST#sha256:}"
    AWS="docker run --rm --network gscode-local_default -e AWS_ACCESS_KEY_ID=$(env_value S3_ACCESS_KEY) -e AWS_SECRET_ACCESS_KEY=$(env_value S3_SECRET_KEY) -e AWS_DEFAULT_REGION=us-east-1"
    # digest 경로는 덮어쓰지 않습니다. 이미 있으면 올리지 않습니다.
    if MSYS_NO_PATHCONV=1 $AWS amazon/aws-cli:2.31.0 --endpoint-url http://seaweedfs:8333 s3api head-object \
      --bucket "$S3_BUCKET" --key "${STATIC_ROOT#/}/index.html" >/dev/null 2>&1; then
      echo "S3: s3://$S3_BUCKET$STATIC_ROOT/ 이 이미 있어 올리지 않습니다."
    else
      MSYS_NO_PATHCONV=1 $AWS -v "$(win_path "$SAMPLE_DIR"):/dist:ro" amazon/aws-cli:2.31.0 --endpoint-url http://seaweedfs:8333 \
        s3 cp --recursive --only-show-errors /dist "s3://$S3_BUCKET${STATIC_ROOT}/"
      echo "S3: s3://$S3_BUCKET$STATIC_ROOT/"
    fi
  fi
fi

# --- 2. 웹훅(HOOK-01) ---------------------------------------------------------
if [ "$WEBHOOK" = true ]; then
  CODE=$(curl -s -o /dev/null -w '%{http_code}' -H 'Content-Type: application/json' \
    -H "X-GSCode-Webhook-Token: $(env_value PLATFORM_WEBHOOK_TOKEN)" \
    --data "{\"requestId\":\"$DEPLOYMENT_ID\",\"projectId\":$PROJECT_ID,\"result\":\"SUCCESS\",\"buildNumber\":1,\"durationMs\":1000,\"imageName\":\"$IMAGE_NAME\"}" \
    http://localhost:8080/api/v1/webhooks/jenkins)
  echo "웹훅(HOOK-01): HTTP $CODE (204면 받음)"
fi

# --- 3. 배포 정의 저장소 커밋(플랫폼 대신) -----------------------------------------
if [ "$COMMIT" = true ]; then
  REPO_URL=$(env_value DEPLOY_REPO_URL); BRANCH=$(env_value DEPLOY_REPO_BRANCH); TOKEN=$(env_value GITLAB_TOKEN)
  [ -n "$REPO_URL" ] && [ -n "$BRANCH" ] && [ -n "$TOKEN" ] || { echo ".env에 DEPLOY_REPO_URL, DEPLOY_REPO_BRANCH, GITLAB_TOKEN이 필요합니다." >&2; exit 1; }
  # 토큰을 저장소 설정에 남기지 않도록 명령마다 헤더로 넘깁니다.
  AUTH="http.extraHeader=Authorization: Basic $(printf 'oauth2:%s' "$TOKEN" | base64 | tr -d '\n')"
  WORK=$(mktemp -d)
  trap 'rm -rf "$WORK"' EXIT
  git -c "$AUTH" -c core.autocrlf=false clone -q --depth 1 --branch "$BRANCH" "$REPO_URL" "$WORK/repo"
  git -C "$WORK/repo" config core.autocrlf false
  DIR="$WORK/repo/apps/$APP"

  if [ "$KIND" = remove ]; then
    rm -rf "$DIR"
    MESSAGE="chore: $APP 앱 삭제 (로컬 E2E)"
  else
    mkdir -p "$DIR/releases/$DEPLOYMENT_ID"
    # 배포 플랫폼(DeployManifestService)이 쓰는 형식과 같습니다. 포트·헬스체크는 차트 기본값(8080, /actuator/health)입니다.
    printf 'name: %s\ndomain: %s\ntype: %s\nnamespace: %s\n' "$APP" "$DOMAIN" "$TYPE" "$NAMESPACE" > "$DIR/app.yaml"
    {
      printf 'release: %s\nnamespace: %s\n' "$DEPLOYMENT_ID" "$NAMESPACE"
      if [ "$KIND" = container ]; then printf 'image: %s\n' "$IMAGE_NAME"; else printf 'artifact: %s\n' "$IMAGE_NAME"; fi
    } > "$DIR/releases/$DEPLOYMENT_ID/values.yaml"

    # routing.yaml의 지금 값(dev, prod의 release와 staticRoot)
    field() { awk -v s="$1:" -v k="  $2:" '$0==s{f=1;next} /^[a-z]/{f=0} f && index($0,k)==1{sub(k" *","");print}' "$DIR/routing.yaml" 2>/dev/null || true; }
    OLD_DEV=$(field dev release); OLD_PROD=$(field prod release)
    PROD_RELEASE=$OLD_PROD; PROD_ROOT=$(field prod staticRoot)
    if [ "$PROMOTE" = true ]; then PROD_RELEASE=$DEPLOYMENT_ID; PROD_ROOT=$STATIC_ROOT; fi
    {
      printf 'dev:\n  release: %s\n' "$DEPLOYMENT_ID"
      [ -n "$STATIC_ROOT" ] && printf '  staticRoot: %s\n' "$STATIC_ROOT"
      if [ -n "$PROD_RELEASE" ]; then
        printf 'prod:\n  release: %s\n' "$PROD_RELEASE"
        [ -n "$PROD_ROOT" ] && printf '  staticRoot: %s\n' "$PROD_ROOT"
      fi
    } > "$DIR/routing.yaml"
    # dev·prod 어디서도 가리키지 않는 release는 지웁니다(앱마다 최대 2개).
    for OLD in "$OLD_DEV" "$OLD_PROD"; do
      if [ -n "$OLD" ] && [ "$OLD" != "$DEPLOYMENT_ID" ] && [ "$OLD" != "$PROD_RELEASE" ]; then rm -rf "$DIR/releases/$OLD"; fi
    done
    MESSAGE="deploy: $APP 개발 배포 $DEPLOYMENT_ID (로컬 E2E)"
    [ "$PROMOTE" = true ] && MESSAGE="deploy: $APP 승격 $DEPLOYMENT_ID (로컬 E2E)"
  fi

  git -C "$WORK/repo" add -A
  if git -C "$WORK/repo" diff --cached --quiet; then
    echo "배포 정의 저장소: 바뀐 내용이 없어 커밋하지 않습니다."
  else
    git -C "$WORK/repo" -c user.name="GSCode local e2e" -c user.email="local-e2e@gscode.invalid" commit -q -m "$MESSAGE"
    git -C "$WORK/repo" -c "$AUTH" push -q origin "$BRANCH" 2>&1 | { grep -v '^remote:' || true; }
    echo "배포 정의 저장소: $BRANCH 에 커밋했습니다($(git -C "$WORK/repo" rev-parse --short HEAD) $MESSAGE)."
  fi
fi

if [ "$KIND" != remove ]; then
  echo "배포 ID: $DEPLOYMENT_ID"
  echo "개발 주소: http://$DOMAIN.dev.gscode.localhost"
  [ "$PROMOTE" = true ] && echo "공개 주소: http://$DOMAIN.gscode.localhost"
fi
exit 0
