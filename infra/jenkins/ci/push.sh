#!/usr/bin/env bash
# Push Image 단계: 산출물을 ECR 저장소 apps/<앱 Job>에 배포 ID 태그로 올리고, digest로 고정한 참조를 $CI_STATE/image-name에 남깁니다. 산출물 규격은 S15P31A406-147(배포 정의 저장소·Argo CD)에서 정했습니다.
# - 컨테이너 앱: 실행 jar와 표준 Dockerfile(app.Dockerfile)로 ARM64 이미지를 만들어 올립니다. 사용자 저장소의 Dockerfile은 쓰지 않습니다.
# - 정적 앱: frontend/dist를 ORAS로 OCI 아티팩트로 올리고, S3 <앱 Job>/sha256-<digest>/에도 올립니다. 이미 있는 경로는 다시 올리지 않습니다.
# 이 단계에서는 사용자 코드를 실행하지 않습니다. Build·Test 단계의 컨테이너는 모두 끝났고, 볼륨의 빌드 결과는 파일로만 읽습니다.
#
# 환경 변수: IMAGE_TAG(배포 ID), IMAGE_REGISTRY(ECR 레지스트리 호스트), STATIC_BUCKET(정적 앱 버킷),
#           AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY(ECR Push·S3 업로드용)
# IMAGE_REGISTRY가 비어 있으면(로컬 확인) 산출물을 만들기만 하고 올리지 않습니다.
#
# 로컬 통합 테스트는 ECR·S3 대신 Harbor·SeaweedFS에 올립니다(docs/wiki/03-conventions/local-e2e.md 3-1절). 운영에서는 비워 둡니다.
# - IMAGE_REGISTRY_USERNAME, IMAGE_REGISTRY_PASSWORD: ECR이 아닌 레지스트리의 계정(Harbor 로봇 계정)
# - IMAGE_REGISTRY_INSECURE=true: HTTP 레지스트리. Docker 엔진은 HTTP 레지스트리에 Push하지 않으므로 BuildKit 컨테이너 빌더가 올립니다.
# - IMAGE_PLATFORM: 이미지 아키텍처. 기본은 운영 EKS 노드(t4g)의 linux/arm64입니다.
# - STATIC_S3_ENDPOINT: S3 호환 저장소 주소(SeaweedFS). 비우면 AWS S3입니다.
source "$(dirname "$0")/lib.sh"

: "${IMAGE_TAG:?IMAGE_TAG가 필요합니다}"

kind=$(app_kind)
repository="apps/${CI_APP_JOB}"
registry=${IMAGE_REGISTRY:-gscode-local}
platform=${IMAGE_PLATFORM:-linux/arm64}
insecure=${IMAGE_REGISTRY_INSECURE:-false}
# 정적 앱 아티팩트의 종류입니다. 배포할 때 이 값으로 정적 앱 산출물인지 구분합니다.
STATIC_ARTIFACT_TYPE=application/vnd.gscode.static-website.v1
# HTTP 레지스트리에 올릴 때 쓰는 BuildKit 컨테이너 빌더입니다. 처음 한 번 만들고 다음 빌드부터 다시 씁니다.
INSECURE_BUILDER=gscode-insecure-registry

# 레지스트리 로그인 정보는 이 단계에서만 쓰는 임시 폴더에 둡니다.
DOCKER_CONFIG=$(mktemp -d)
export DOCKER_CONFIG
trap 'rm -rf "$DOCKER_CONFIG"' EXIT

aws_cli() {
  local endpoint=()
  [ -n "${STATIC_S3_ENDPOINT:-}" ] && endpoint=(--endpoint-url "$STATIC_S3_ENDPOINT")
  docker run --rm --label "$BUILD_LABEL" \
    -e AWS_ACCESS_KEY_ID -e AWS_SECRET_ACCESS_KEY -e AWS_REGION="$region" \
    -v "$BUILD_VOLUME:/w:ro" \
    "$IMAGE_AWS" "${endpoint[@]}" "$@"
}

is_ecr() {
  [[ $IMAGE_REGISTRY == *.dkr.ecr.*.amazonaws.com ]]
}

region=us-east-1
if registry_enabled; then
  if is_ecr; then
    : "${AWS_ACCESS_KEY_ID:?Jenkins에 ECR Push용 AWS 키가 설정되지 않았습니다}"
    : "${AWS_SECRET_ACCESS_KEY:?Jenkins에 ECR Push용 AWS 키가 설정되지 않았습니다}"
    # 레지스트리 호스트(<계정>.dkr.ecr.<리전>.amazonaws.com)에서 리전을 읽습니다.
    region=${IMAGE_REGISTRY#*.dkr.ecr.}
    region=${region%%.*}
    pull_image "$IMAGE_AWS"
    username=AWS
    password=$(aws_cli ecr get-login-password) || fail "ECR 로그인에 실패했습니다. Jenkins의 ECR Push용 AWS 키를 확인하세요."
  else
    : "${IMAGE_REGISTRY_USERNAME:?ECR이 아닌 레지스트리의 계정(IMAGE_REGISTRY_USERNAME)이 설정되지 않았습니다}"
    : "${IMAGE_REGISTRY_PASSWORD:?ECR이 아닌 레지스트리의 비밀번호(IMAGE_REGISTRY_PASSWORD)가 설정되지 않았습니다}"
    username=$IMAGE_REGISTRY_USERNAME
    password=$IMAGE_REGISTRY_PASSWORD
  fi
  # docker login은 Docker 엔진을 거치므로 HTTP 레지스트리에서 실패합니다. BuildKit이 읽는 설정 파일에 바로 씁니다.
  printf '{"auths":{"%s":{"auth":"%s"}}}' "$IMAGE_REGISTRY" "$(printf '%s:%s' "$username" "$password" | base64 | tr -d '\n')" \
    >"$DOCKER_CONFIG/config.json"
else
  log "이미지 저장소(IMAGE_REGISTRY)가 설정되지 않아 산출물을 만들기만 하고 올리지 않습니다."
fi

# HTTP 레지스트리에 Push할 BuildKit 컨테이너 빌더를 준비하고 그 이름을 돌려줍니다.
insecure_builder() {
  if ! docker buildx inspect "$INSECURE_BUILDER" >/dev/null 2>&1; then
    local config
    config=$(mktemp)
    printf '[registry."%s"]\n  http = true\n  insecure = true\n' "$IMAGE_REGISTRY" >"$config"
    docker buildx create --name "$INSECURE_BUILDER" --driver docker-container --buildkitd-config "$config" >/dev/null
    rm -f "$config"
  fi
  echo "$INSECURE_BUILDER"
}

push_container_image() {
  local ref="$registry/$repository:$IMAGE_TAG"
  log "실행 jar를 골라 이미지 컨텍스트를 만듭니다."
  # Spring Boot가 함께 만드는 -plain.jar를 빼고 실행 jar 하나만 받습니다.
  run_helper '
    jar=
    for f in /w/backend/build/libs/*.jar; do
      case "$f" in *-plain.jar) continue ;; esac
      [ -f "$f" ] && [ ! -L "$f" ] || continue
      if [ -n "$jar" ]; then
        echo "[gscode] backend/build/libs에 실행 jar가 여러 개입니다. build.gradle.kts의 jar 설정을 템플릿대로 되돌리세요." >&2
        exit 1
      fi
      jar=$f
    done
    if [ -z "$jar" ]; then
      echo "[gscode] 백엔드 빌드 결과(backend/build/libs의 실행 jar)가 없습니다." >&2
      exit 1
    fi
    rm -rf /w/.gscode-image
    mkdir /w/.gscode-image
    cp "$jar" /w/.gscode-image/app.jar
    cat >/w/.gscode-image/Dockerfile' <"$CI_DIR/app.Dockerfile"

  local args=(buildx build --platform "$platform" --provenance=false --sbom=false -q
    --metadata-file "$CI_STATE/image-metadata.json" -t "$ref")
  if registry_enabled; then
    [ "$insecure" = true ] && args+=(--builder "$(insecure_builder)")
    args+=(--push)
    log "이미지를 만들어 레지스트리에 올립니다. (apps/${CI_APP_JOB}:${IMAGE_TAG}, $platform)"
  else
    log "이미지를 만듭니다. (apps/${CI_APP_JOB}:${IMAGE_TAG})"
  fi
  # 컨텍스트는 볼륨에서 tar로 받아 넘깁니다. Jenkins 쪽 파일 시스템에 풀지 않습니다.
  docker run --rm --label "$BUILD_LABEL" --network none -v "$BUILD_VOLUME:/w:ro" "$IMAGE_HELPER" \
    tar -C /w/.gscode-image -cf - . | docker "${args[@]}" - >/dev/null
  digest=$(sed -n 's/.*"containerimage.digest": *"\(sha256:[0-9a-f]*\)".*/\1/p' "$CI_STATE/image-metadata.json" | head -n 1)
  [ -n "$digest" ] || fail "만든 이미지의 digest를 찾지 못했습니다."
  # 서버 디스크를 아끼려고 올린 이미지는 지웁니다. 로컬 확인에서는 남겨 둡니다.
  if registry_enabled; then docker image rm "$ref" >/dev/null 2>&1 || true; fi
}

push_static_artifact() {
  pull_image "$IMAGE_ORAS"
  local oras_args=(push --artifact-type "$STATIC_ARTIFACT_TYPE" --format 'go-template={{.digest}}')
  if registry_enabled; then
    [ "$insecure" = true ] && oras_args+=(--plain-http)
    log "정적 파일(frontend/dist)을 OCI 아티팩트로 레지스트리에 올립니다. (apps/${CI_APP_JOB}:${IMAGE_TAG})"
    digest=$(printf '%s' "$password" | docker run --rm -i --label "$BUILD_LABEL" -v "$BUILD_VOLUME:/w:ro" -w /w/frontend \
      "$IMAGE_ORAS" "${oras_args[@]}" -u "$username" --password-stdin "$IMAGE_REGISTRY/$repository:$IMAGE_TAG" dist)
  else
    log "정적 파일(frontend/dist)을 OCI 아티팩트로 만듭니다. (빌드 볼륨의 OCI 레이아웃)"
    digest=$(docker run --rm --label "$BUILD_LABEL" --network none -v "$BUILD_VOLUME:/w" -w /w/frontend \
      "$IMAGE_ORAS" "${oras_args[@]}" --oci-layout "/w/.gscode-oci:$IMAGE_TAG" dist </dev/null)
  fi
  [[ $digest =~ ^sha256:[0-9a-f]{64}$ ]] || fail "올린 아티팩트의 digest를 읽지 못했습니다."

  registry_enabled || return 0
  : "${STATIC_BUCKET:?Jenkins에 정적 앱 S3 버킷(STATIC_BUCKET)이 설정되지 않았습니다}"
  local prefix="${CI_APP_JOB}/sha256-${digest#sha256:}"
  # 경로가 digest마다 따로라서 덮어쓰지 않습니다. index.html을 마지막에 올리므로, index.html이 있으면 다 올린 경로입니다.
  if aws_cli s3api head-object --bucket "$STATIC_BUCKET" --key "$prefix/index.html" >/dev/null 2>&1; then
    log "S3에 이미 같은 정적 파일이 있어 다시 올리지 않습니다. (${prefix}/)"
    return 0
  fi
  log "정적 파일을 S3에 올립니다. (${prefix}/)"
  aws_cli s3 cp /w/frontend/dist "s3://$STATIC_BUCKET/$prefix/" \
    --recursive --no-follow-symlinks --exclude index.html --only-show-errors
  aws_cli s3 cp /w/frontend/dist/index.html "s3://$STATIC_BUCKET/$prefix/index.html" --only-show-errors
}

if [ "$kind" = container ]; then
  push_container_image
else
  push_static_artifact
fi

image_name="$registry/$repository@$digest"
echo "$image_name" >"$CI_STATE/image-name"
log "산출물: $image_name"
