# shellcheck shell=bash
# 정적 게이트웨이(Nginx)가 정적 버킷을 읽을 주소(static-gateway-env의 S3_ORIGIN)를 정합니다(ADR 0054, S15P31A406-561). eks/bootstrap.sh가 불러 씁니다.
# 운영 Nginx는 같은 pod의 서명 프록시 사이드카(s3-signer, 127.0.0.1:8090)를 부르고, 사이드카가 정적 게이트웨이 역할로 서명해 버킷을 읽습니다.
#
# 사용법: static_gateway_s3_origin <지금 정적 게이트웨이 Deployment의 컨테이너 이름들(공백 구분)> <버킷 주소>
#   사이드카가 아직 반영되지 않은 정적 게이트웨이(컨테이너가 있는데 s3-signer가 없음)면 예전처럼 버킷을 HTTPS로 직접 읽는 주소를 줍니다.
#   master에 사이드카가 반영되기 전에 이 스크립트를 다시 실행해도 정적 앱이 멈추지 않게 하기 위해서입니다. 이때는 버킷 정책을 좁히면 안 됩니다.
#   그 밖(사이드카가 있음, 아직 Deployment가 없는 새 클러스터)은 사이드카 주소를 줍니다.
STATIC_GATEWAY_SIGNER_ORIGIN=http://127.0.0.1:8090

static_gateway_s3_origin() {
  local containers=$1 bucket_domain=$2
  if [ -n "$containers" ] && [[ " $containers " != *" s3-signer "* ]]; then
    printf 'https://%s\n' "$bucket_domain"
  else
    printf '%s\n' "$STATIC_GATEWAY_SIGNER_ORIGIN"
  fi
}
