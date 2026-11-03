#!/usr/bin/env bash
# 이미 공개 승인된(APPROVED) 요청의 ECR 산출물에 release-{공개 요청 ID} 태그를 소급해 붙입니다(S15P31A406-445, 1회성).
# ECR 수명 주기 정책은 release- 태그가 붙은 이미지를 지우지 않으므로, 기능 전에 승인한 버전도 롤백(DEP-12·13)할 수 있게 남습니다.
# - 배포 플랫폼이 승인 때 붙이는 것과 같은 코드(kr.co.gscode.deployment.releasetag.ReleaseImageTagBackfillKt)를
#   지금 운영 중인 배포 플랫폼 이미지로 gscode Namespace의 임시 Job에서 실행합니다.
# - 서비스 계정 gscode-platform의 Pod Identity로 ECR을, 배포 플랫폼과 같은 DB 접속값(DB_URL, DB_USERNAME, Secret db-app)으로 승인 요청을 읽습니다.
# - --yes가 없으면 미리보기입니다. ECR·DB를 읽기만 하고 붙일 태그를 보여 줍니다. --yes를 주면 태그를 붙입니다.
#   이미 붙어 있으면 건너뛰므로 여러 번 실행해도 됩니다. 어느 경우든 임시 Job은 끝나면 지웁니다.
# 운영 클러스터에 Job을 만들므로 사람이 확인한 뒤 실행합니다.
#
# 사용법: bash infra/k8s/eks/release-image-tags.sh --context <EKS 컨텍스트> [--yes]
set -euo pipefail
export MSYS_NO_PATHCONV=1

CONTEXT=
APPLY=false
while [ $# -gt 0 ]; do
  case "$1" in
    --context) CONTEXT=$2; shift 2 ;;
    --yes) APPLY=true; shift ;;
    *) echo "알 수 없는 옵션: $1" >&2; exit 2 ;;
  esac
done
[ -n "$CONTEXT" ] || { echo "--context <운영 EKS 컨텍스트>가 필요합니다." >&2; exit 2; }

NS=gscode
K="kubectl --context $CONTEXT -n $NS"
JOB=release-image-tags-$(date +%Y%m%d%H%M%S)
container='{.spec.template.spec.containers[?(@.name=="app")]'
IMAGE=$($K get deploy deployment-backend -o jsonpath="$container.image}")
DB_URL=$($K get deploy deployment-backend -o jsonpath="$container.env[?(@.name==\"DB_URL\")].value}")
DB_USERNAME=$($K get deploy deployment-backend -o jsonpath="$container.env[?(@.name==\"DB_USERNAME\")].value}")
[ -n "$IMAGE" ] && [ -n "$DB_URL" ] && [ -n "$DB_USERNAME" ] || { echo "배포 플랫폼 Deployment에서 이미지·DB 설정을 읽지 못했습니다." >&2; exit 1; }
ARGS='[]'
[ "$APPLY" != true ] || ARGS='["--yes"]'

cat <<EOF
컨텍스트   $CONTEXT
이미지     $IMAGE
Job       $NS/$JOB (끝나면 지움)
모드       $([ "$APPLY" = true ] && echo "적용(태그를 붙임)" || echo "미리보기(읽기만)")
EOF

trap '$K delete job "$JOB" --ignore-not-found --wait=false >/dev/null 2>&1 || true' EXIT
cat <<EOF | $K apply -f - >/dev/null
apiVersion: batch/v1
kind: Job
metadata:
  name: $JOB
  namespace: $NS
spec:
  backoffLimit: 0
  ttlSecondsAfterFinished: 3600
  template:
    spec:
      restartPolicy: Never
      serviceAccountName: gscode-platform
      nodeSelector: {gscode.kr/zone: platform}
      securityContext: {runAsNonRoot: true, runAsUser: 10001, runAsGroup: 10001}
      containers:
        - name: backfill
          image: $IMAGE
          command: ["java", "-cp", "/app/app.jar", "-Dloader.main=kr.co.gscode.deployment.releasetag.ReleaseImageTagBackfillKt", "org.springframework.boot.loader.launch.PropertiesLauncher"]
          args: $ARGS
          env:
            - {name: JAVA_TOOL_OPTIONS, value: "-XX:MaxRAMPercentage=75"}
            - {name: DB_URL, value: "$DB_URL"}
            - {name: DB_USERNAME, value: "$DB_USERNAME"}
            - name: DB_PASSWORD
              valueFrom: {secretKeyRef: {name: db-app, key: password}}
          resources:
            requests: {cpu: 100m, memory: 256Mi}
            limits: {memory: 512Mi}
          securityContext: {allowPrivilegeEscalation: false}
EOF
# 성공·실패 중 먼저 오는 쪽을 10분까지 기다립니다.
for _ in $(seq 1 120); do
  case "$($K get job "$JOB" -o jsonpath='{.status.succeeded}/{.status.failed}')" in 1/* | */1) break ;; esac
  sleep 5
done
$K logs "job/$JOB" | grep -v '^Picked up JAVA_TOOL_OPTIONS' || true
[ "$($K get job "$JOB" -o jsonpath='{.status.succeeded}')" = 1 ] || { echo "실패한 요청이 있거나 Job이 끝나지 않았습니다. 위 로그를 확인합니다." >&2; exit 1; }
