# Kubernetes 매니페스트와 설치 스크립트

사용자 앱이 ECR·S3의 산출물로 EKS에서 뜨는 경로를 설치합니다([ADR 0014](../../docs/wiki/02-architecture/adr/0014-gitops-deploy-repo-argocd.md), [ADR 0015](../../docs/wiki/02-architecture/adr/0015-envoy-gateway-nginx-static-gateway.md)).
사용자 앱의 차트와 앱별 배포 정의는 이 저장소가 아니라 [`gscode-deploy-manifests`](https://lab.ssafy.com/gscode/gscode-deploy-manifests)에 있습니다.

```text
platform/   운영·로컬 공용: Gateway(Envoy Gateway), Nginx 정적 게이트웨이
local/      로컬 Docker Desktop Kubernetes: Harbor(ECR 대신), Argo CD, Envoy Gateway 설치와 확인·샘플 배포 스크립트
eks/        운영 EKS: AWS Load Balancer Controller, Envoy Gateway, Argo CD 설치, ALB Ingress, 운영 값
  log-collector/  로그 수집기(Fluent Bit DaemonSet → SSAFY EC2 Loki, ADR 0030): 차트 값, Namespace·ExternalSecret, 테스트
  metrics-collector/  지표 수집기(Prometheus Agent·kube-state-metrics → SSAFY EC2 Prometheus, ADR 0032): 차트 값, Namespace·RBAC·ExternalSecret(설정), 테스트
```

| | 로컬 (`local/bootstrap.sh`) | 운영 (`eks/bootstrap.sh`) |
| --- | --- | --- |
| 레지스트리 | Harbor `host.docker.internal:18084` | ECR `<계정>.dkr.ecr.<리전>.amazonaws.com` |
| 정적 앱 파일 | SeaweedFS(루트 compose) `gscode-static` | S3 `gscode-static-<계정>`, 정적 게이트웨이 역할만 VPC 엔드포인트로 읽음(서명 사이드카, ADR 0054) |
| 입구 | Envoy 프록시 LoadBalancer(호스트 80번, 443번은 mkcert 인증서로 TLS 종료) | ALB(ACM 인증서로 TLS 종료) → Envoy 프록시 |
| 주소 | `*.gscode.localhost` | `*.gscode.co.kr` |
| 배포 정의 브랜치 | `e2e/<사용자>` | `master` |
| 앱 환경 변수([ADR 0034](../../docs/wiki/02-architecture/adr/0034-app-env-parameter-store-external-secrets.md)) | 배포 플랫폼이 kubectl로 앱 Namespace에 Secret `app-env`를 씀 | Parameter Store `/gscode-apps/prod` → ExternalSecret(ClusterSecretStore `gscode-app-parameter-store`, 앱 Namespace만) |
| 앱 pod 위치 | 노드 하나 | 서비스 노드 그룹(`gscode.kr/zone=service`) |
| 플랫폼 리소스를 반영하는 곳 | Argo CD `gscode-platform`: `PLATFORM_REPO_BRANCH`(기본 `develop`)의 `infra/k8s/local` | Argo CD `gscode-platform`: `master`의 `infra/k8s/eks` |

## 누가 무엇을 반영하나

| 리소스 | 반영 | 바꾸는 방법 |
| --- | --- | --- |
| 컨트롤러(Envoy Gateway, Argo CD, Load Balancer Controller, 로컬 Harbor) | `bootstrap.sh`가 Helm으로 | 차트 버전·값을 고치고 `bootstrap.sh` 다시 실행 |
| 플랫폼 공용 리소스(Gateway, Nginx 정적 게이트웨이, 운영 ALB Ingress) | Argo CD Application `gscode-platform`이 플랫폼 저장소에서 | 이 폴더의 매니페스트를 MR로 고치면 병합될 때 반영. 손으로 바꾼 것은 몇 초 안에 되돌아감 |
| 사용자 앱(release, 주소) | Argo CD ApplicationSet이 배포 정의 저장소에서 | 배포 플랫폼이 커밋(사람이 고치지 않음) |
| 운영 로그 수집기(Fluent Bit) | Argo CD Application `gscode-log-collector`가 공식 차트(버전 고정)와 `master`의 `eks/log-collector`에서 | 차트 값·매니페스트를 MR로 고치면 병합될 때 반영. 차트 버전은 `eks/bootstrap.sh`에서 바꾸고 다시 실행. 테스트: `node --test infra/k8s/eks/log-collector/tests/*.test.mjs` |
| 운영 지표 수집기(Prometheus Agent, kube-state-metrics) | Argo CD Application `gscode-metrics-collector`가 공식 차트 `prometheus-community/prometheus`(버전 고정)와 `master`의 `eks/metrics-collector`에서 | 차트 값·RBAC·Prometheus 설정(`externalsecret.yaml`의 템플릿)을 MR로 고치면 병합될 때 반영. 차트 버전은 `eks/bootstrap.sh`의 `METRICS_CHART_VERSION`. 테스트: `node --test infra/k8s/eks/metrics-collector/tests/*.test.mjs`(Docker가 있으면 promtool 검사와 가짜 kubelet → Agent → Prometheus 전송까지) |

- 챌린지 5,000명 측정 구성(S15P31A406-603): `eks/challenge`는 Envoy 프록시를 3개로 늘리는 Kustomize Component이고 운영 오버레이 `resources`에는 넣지 않습니다. `eks/challenge-mode.sh --context <컨텍스트> on|off|status [--yes]`가 `gscode-platform`의 `kustomize.components`와 `gscode-platform-apps`의 valueFiles(`values-challenge.yaml`)를 함께 더하거나 뺍니다. `bootstrap.sh`를 다시 실행하면 평상시 값으로 돌아갑니다. 순서는 [챌린지 측정 구성 켜고 끄기](../../docs/wiki/03-conventions/challenge-capacity-runbook.md), 테스트: `node --test infra/k8s/eks/tests/challenge-mode.test.mjs`(kubectl, bash 필요).
- 환경마다 다른 값(운영의 S3 버킷 주소·리전, ACM 인증서 ARN)은 Git에 두지 않고, `eks/bootstrap.sh`가 만드는 `gscode-platform` Application의 kustomize 패치로 넣습니다. 매니페스트에는 빈 값의 자리만 있습니다(`eks/static-gateway-env.yaml`, `eks/ingress.yaml`).
- 운영 ALB 접속 허용 대역(S15P31A406-389): `eks/bootstrap.sh`가 Parameter Store `/gscode/prod/network/allowed-cidrs`(StringList, 쉼표 구분)를 읽어 같은 kustomize 패치로 Ingress의 `alb.ingress.kubernetes.io/inbound-cidrs`에 넣고, Load Balancer Controller가 ALB 보안 그룹을 그 대역만 받게 바꿉니다. 파라미터가 없거나 비어 있으면 `0.0.0.0/0`(전체 공개)입니다. 사내 IP 대역은 Git에 두지 않습니다. 대역마다 포트 80·443 규칙 2개가 들어 보안 그룹 규칙 한도(기본 60, 대역 30개)를 넘거나 형식이 틀리면 bootstrap이 ALB를 바꾸지 않고 멈춥니다. `kubectl annotate`로 고친 값은 Argo CD selfHeal이 되돌리므로 Parameter Store를 고친 뒤 bootstrap을 다시 실행합니다. 값 넣기·예외 서버는 [AWS 인프라 구축 매뉴얼 14절](../../docs/wiki/03-conventions/aws-infra-setup.md#alb앱포털-주소에-ip-허용-목록-적용), 값 조립 테스트: `bash infra/k8s/eks/tests/inbound-cidrs_test.sh`.
- 맞는 HTTPRoute가 없는 주소(배포 전 앱, 등록되지 않은 주소)는 `platform/gateway.yaml`의 `not-found` HTTPRoute(호스트 없음)가 받습니다. 브라우저의 주소창 이동은 로그인이 필요한 플랫폼 포털의 `/errors/404`(운영 `https://gscode.co.kr`, 로컬 오버레이 `https://localhost:5173`)로 302 이동하고(S15P31A406-253), 그 밖의 요청은 정적 게이트웨이 8081 포트의 404 안내 화면을 받습니다. 화면(`platform/static-gateway/not-found.html`)은 `deployment/frontend`의 `npm run build:error-pages`가 만들고, 플랫폼 홈 링크는 `static-gateway-env`의 `GSCODE_HOME_URL`(로컬 `https://localhost:5173/`, 운영 `https://gscode.co.kr/`)입니다. 컨테이너 검증: `node --test infra/k8s/platform/tests/not-found.test.mjs`(Docker, kubectl 필요).
- 앱 주소의 플랫폼 머리말([ADR 0024](../../docs/wiki/02-architecture/adr/0024-app-shell-iframe.md))은 정적 게이트웨이의 8082 포트가 줍니다. 앱 HTTPRoute(배포 정의 저장소 `charts/gscode-routing`)가 브라우저의 문서 이동과 `/_gscode/shell/`을 이 포트로 보내고, Nginx는 머리말 파일을 `static-gateway-env`의 `APP_SHELL_ORIGIN`(운영 배포 포털 Service, 로컬 `http://host.docker.internal:5176`)에서 프록시합니다. 배포 포털에 닿지 않으면 머리말 없이 앱만 띄우는 최소 화면을 줍니다. 컨테이너 검증: `node --test infra/k8s/platform/tests/app-shell.test.mjs`(Docker, kubectl, Helm 필요).
- 앱 주소의 공통 파비콘(S15P31A406-378): `/favicon.ico`, `/favicon.svg`, `/apple-touch-icon.png`(정확히 일치)는 앱 대신 정적 게이트웨이 8082 포트가 `static-gateway-icons` ConfigMap(`platform/static-gateway/icons`, 원본 [`docs/assets/brand`](../../docs/assets/brand/README.md))의 GS 심벌을 줍니다. 배포된 앱은 앱마다 `icons` HTTPRoute(배포 정의 저장소 `charts/gscode-routing`)가, 배포되지 않은 주소는 `not-found` HTTPRoute가 보냅니다. 모든 앱에 같은 공개 파일이라 외부 인증을 붙이지 않고 쿠키·인증 헤더는 넘기지 않습니다. 앱 `index.html`이 다른 경로의 아이콘을 쓰면 그 경로는 덮지 않습니다.
- 앱 접근 인증([ADR 0016](../../docs/wiki/02-architecture/adr/0016-app-host-authentication-envoy.md)): 앱 HTTPRoute의 외부 인증은 배포 정의 저장소 `charts/gscode-routing`이 루트 Application의 `env.auth`로 붙입니다. 운영은 `eks/bootstrap.sh`가 인증 서버 Service(`gscode/auth:8082`)를 넣고, 로컬은 `local/bootstrap.sh`가 `.env`의 `AUTH_APP_ACCESS_ENABLED=true`일 때 호스트의 인증 서버를 가리키는 Envoy Gateway Backend(`local/auth-backend.yaml`)를 넣습니다. 로컬은 이를 위해 Envoy Gateway의 Backend API를 켜고, Gateway에 HTTPS 443 리스너(인증서 Secret `gscode-local-tls`)를 더하고, mkcert 루트 CA ConfigMap(`gscode-local-ca`)을 넣습니다. 운영 인증 서버 주소의 `/internal`은 platform-apps의 auth HTTPRoute가 정적 게이트웨이 8081의 404 안내로 보냅니다.
- 앱 전용 DB([ADR 0035](../../docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md)): 앱 DB를 쓰는 release의 접속 주소는 배포 정의 저장소 차트가 루트 Application의 `env.databaseServer`로 그립니다. 운영은 `eks/bootstrap.sh`가 Terraform 출력 `rds_endpoint`와 리전으로 `{host: <RDS 주소>, port: 5432, iam: true, region: us-east-2}`를 넣고(RDS IAM 인증, Pod Identity), 로컬은 `local/bootstrap.sh`가 `{host: host.docker.internal, port: <POSTGRES_PORT, 기본 15432>, iam: false}`를 넣습니다(루트 compose PostgreSQL, 비밀번호 Secret `app-db-<env>`). 크기 확인 단계(`sizeGuard`)는 운영만 켭니다. 명령은 `eks/bootstrap.sh`가 넣고, 이미지는 루트 Application이 값 파일로 읽는 배포 정의 저장소 `platform/size-guard.yaml`(master 파이프라인의 `eks/deploy-platform-tags.sh`가 배포 플랫폼과 같은 태그로 씀)에 있습니다(S15P31A406-387). 로컬 DB 제공 계정은 `local/app-db-setup.sh`가 만듭니다([로컬 통합 테스트 「앱 전용 DB」](../../docs/wiki/03-conventions/local-e2e.md#앱-전용-db-s15p31a406-343)).
- Nginx 정적 게이트웨이의 설정은 모든 정적 앱이 함께 쓰는 고정 설정입니다(`platform/static-gateway/default.conf.template`). 앱별 S3 경로는 HTTPRoute가 헤더로 넘기므로, 앱을 배포할 때 Nginx를 고치지 않습니다. 이미지 태그(`nginx-unprivileged`)는 고정했으므로 보안 패치가 나오면 올립니다. F5가 Docker Hub(`nginxinc/nginx-unprivileged`)와 ECR Public(`public.ecr.aws/nginx/nginx-unprivileged`)에 같은 이미지를 올리며, NGINX2Root 대응(1.30.7) 때 Docker Hub가 늦어 ECR Public을 씁니다. 두 프론트의 실행 이미지도 같은 이미지를 씁니다. 운영의 서명 사이드카 이미지(`aws-sigv4-proxy`)도 버전·다이제스트를 고정했습니다. 올리면 `node --test infra/k8s/eks/tests/static-gateway-signer.test.mjs`(Docker, kubectl 필요)로 서명 요청이 통과하는지 확인합니다(ADR 0054).
- 정적 게이트웨이 용량(S15P31A406-595, [스트레스 테스트 계획 7.5](../../docs/wiki/02-architecture/stress-test-plan.md#75-공용-정적-게이트웨이)): 운영 측정에서 동시 1,500~2,000명부터 서명 사이드카가 먼저 막혀 아래처럼 바꿨습니다.
  - **`/assets/` 서버 캐시**: Nginx `proxy_cache`(영역 `static_assets`)가 pod마다 emptyDir(`asset-cache`, 1Gi 한도, Nginx `max_size=512m`)에 정적 앱의 `/assets/` 파일(200 응답만)을 7일 저장합니다. 키는 `X-GSCode-Static-Root`(`/<앱>/sha256-<digest>`)와 경로라 새 버전은 새 키이고, 같은 키의 내용은 바뀌지 않습니다. 처음 받는 파일은 `proxy_cache_lock`으로 pod마다 한 번만 S3로 가고, 사이드카·S3가 실패하면 저장한 파일을 줍니다. `index.html`·SPA 경로·`/assets/` 밖의 파일은 이름이 버전마다 같아 브라우저가 매번 확인(`no-cache`)합니다. 응답의 `X-Cache-Status`(HIT, MISS 등)로 적중 여부를 봅니다.
  - **`/assets/` 밖 파일 서버 캐시(S15P31A406-611)**: 재측정 ST-04에서 `/assets/` 밖 4MB 파일을 동시 400명이 받을 때 요청마다 사이드카가 S3에서 통째로 받아 p95 25초·오류 7%였습니다. 정적 루트는 산출물(`frontend/dist` 전체) digest이고 S3의 그 경로는 덮어쓰지 않으므로(`infra/jenkins/ci/push.sh`), 확장자 있는 파일도 `/assets/`와 같은 키·설정으로 서버에 캐시합니다. 브라우저 캐시는 그대로(`no-cache`, nginx가 캐시에서 304)입니다. HTML 문서(`.html`, `.htm`)·`index.html`·SPA 경로는 서버에 두지 않습니다. 두 location 모두 `Content-Length`가 50,000,000바이트(약 48MiB) 이상이거나 없으면 저장하지 않습니다(`map $upstream_http_content_length $cache_skip_large`). 파일 하나가 캐시를 밀어내거나 emptyDir 한도를 넘겨 pod가 쫓겨나지 않게 하는 상한입니다. 원인 근거는 [스트레스 테스트 계획 7.5](../../docs/wiki/02-architecture/stress-test-plan.md#75-공용-정적-게이트웨이)의 후속 항목에 있습니다.
  - **캐시와 인증**: 캐시는 누가 읽을 수 있는지를 바꾸지 않습니다. 캐시 응답을 받는 조건(형식이 맞는 정적 루트 헤더, 안전한 경로)이 S3를 읽는 조건과 같습니다. 그 헤더는 배포 정의 저장소 `charts/gscode-routing`의 앱 HTTPRoute가 덮어써 넣고(`RequestHeaderModifier` set, 머리말 규칙에서는 지움), 같은 HTTPRoute에 외부 인증 SecurityPolicy(`failOpen: false`)가 붙어 인증을 통과한 요청만 정적 게이트웨이에 닿습니다. 정적 게이트웨이 NetworkPolicy가 Envoy 프록시 밖의 요청을 막고, S3로는 쿠키·인증 헤더를 넘기지 않으며 응답 쿠키도 버려 저장한 응답은 사용자와 상관없는 파일입니다.
  - **pod 3개·노드 분산**: `replicas: 3`(로컬 1), `topologySpreadConstraints`(노드별, `ScheduleAnyway`: 플랫폼 노드가 1~2대여도 pod가 뜨고 Cluster Autoscaler가 이 때문에 노드를 늘리지 않음), PodDisruptionBudget `maxUnavailable: 1`(노드 교체·축소 때 하나씩).
  - **서명 사이드카**: CPU 상한 250m → 500m, 메모리 한도 256Mi → 512Mi, 요청 CPU 50m·메모리 64Mi, `GOMEMLIMIT=400MiB`. 사이드카는 S3 응답을 메모리에 다 받은 뒤 돌려주므로(aws-sigv4-proxy 1.13.1 `handler.go`) 진행 중 요청 수 × 파일 크기만큼 메모리를 씁니다. CPU에 막혀 요청이 쌓이면 작은 파일만으로도 한도를 넘었습니다(ST-03 3,000명, 256Mi OOMKilled).
  - **머리말 파일**: 정적 게이트웨이 8082가 배포 포털의 `Cache-Control`을 버리므로, `/_gscode/shell/assets/`(해시 이름)에 `public, max-age=31536000, immutable`, 그 밖의 `/_gscode/shell/`에 `no-cache`를 붙입니다.
  - **운영 반영**: `gscode-platform` Application이 master에서 반영하므로 따로 `kubectl apply`하지 않습니다. 환경 값(`static-gateway-env`)은 바뀌지 않아 `eks/bootstrap.sh`를 다시 실행할 필요도 없습니다. master 릴리스 뒤 아래를 확인합니다. 설정 ConfigMap 이름(해시)이 바뀌어 pod가 하나씩 다시 뜹니다.
    1. `kubectl -n argocd get application gscode-platform` → `Synced`, `Healthy`
    2. `kubectl -n gscode-gateway get deploy,pdb static-gateway` → `READY 3/3`, PDB `ALLOWED DISRUPTIONS 1`
    3. `kubectl -n gscode-gateway get pods -l app.kubernetes.io/name=static-gateway -o wide` → 노드가 여러 대면 노드가 나뉨
    4. 로그인한 브라우저(개발자 도구)나 쿠키를 넣은 `curl`로 정적 앱의 `/assets/` 파일을 두 번 받기 → 두 번째 응답 `X-Cache-Status: HIT`. S15P31A406-611 반영 뒤에는 `/assets/` 밖 파일(예: stress-static의 `/loadtest/large-4mb.bin`)도 두 번째부터 `HIT`이고 `Cache-Control: no-cache`, `index.html`에는 `X-Cache-Status`가 없음. pod가 3개라 같은 pod에 닿을 때까지 몇 번 받아야 할 수 있습니다.
    5. `kubectl -n gscode-gateway get pods -l app.kubernetes.io/name=static-gateway -o jsonpath='{range .items[*]}{.status.containerStatuses[*].restartCount}{"\n"}{end}'` → 재측정(S15P31A406-605) 뒤에도 0
  - **되돌리기**: 이 MR을 되돌려 master에 반영하면 캐시·pod 수·한도가 이전 값으로 돌아갑니다. 캐시만 끄려면 `/assets/` location의 `proxy_cache static_assets;`를 지웁니다. `/assets/` 밖 파일 캐시(S15P31A406-611)만 끄려면 확장자 location(`location ~ \.[A-Za-z0-9]+$`)의 `proxy_cache static_assets;`를 지웁니다.
  - 검증: `node --test infra/k8s/eks/tests/static-gateway-signer.test.mjs`(렌더링 값, Docker가 있으면 실제 사이드카를 거친 캐시 HIT·304·Range·사이드카 중단 때 캐시 응답, `/assets/` 밖 파일 HIT·정적 루트가 바뀌면 새로 받음·HTML 문서와 50,000,000바이트 파일은 저장 안 함), `node --test infra/k8s/platform/tests/app-shell.test.mjs`(머리말 파일 캐시 헤더).

로컬은 [로컬 통합 테스트 3-1절](../../docs/wiki/03-conventions/local-e2e.md#3-1-로컬-kubernetes-배포-실행-환경)을 따릅니다. 아래는 운영 순서입니다.

## 운영 설치 순서

공유 인프라를 바꾸는 단계(`terraform apply`, `bootstrap.sh --yes`)는 사람이 확인한 뒤 실행합니다.

1. **Terraform** ([infra/terraform](../terraform/README.md)): VPC, EKS, ECR, RDS, 정적 앱 버킷, Jenkins IAM 사용자, Route 53·ACM을 만듭니다. 처음에는 `gateway_alb_dns_name`을 비워 둡니다.
2. **kubeconfig**: `aws eks update-kubeconfig --name $(terraform output -raw cluster_name) --region us-east-2`
3. **운영용 Deploy Token**: 배포 정의 저장소에 `read_repository` 범위로 만듭니다(로컬용과 따로).
4. **EKS 설치**: 바꿀 내용을 먼저 보고, 확인한 뒤 `--yes`로 실행합니다.

   ```sh
   bash infra/k8s/eks/bootstrap.sh --context <운영 컨텍스트>
   DEPLOY_REPO_READ_USERNAME=<…> DEPLOY_REPO_READ_TOKEN=<…> PLATFORM_REPO_READ_USERNAME=<…> PLATFORM_REPO_READ_TOKEN=<…>      bash infra/k8s/eks/bootstrap.sh --context <운영 컨텍스트> --yes
   ```

   - AWS Load Balancer Controller(Terraform이 만든 Pod Identity 역할 사용), Envoy Gateway, Argo CD를 플랫폼 노드 그룹에 설치합니다.
   - Argo CD Application `gscode-platform`을 만들어 Gateway, Nginx 정적 게이트웨이, ALB Ingress를 플랫폼 저장소의 `master`에서 반영하게 합니다. 플랫폼 저장소의 운영용 Deploy Token(`PLATFORM_REPO_READ_USERNAME`, `PLATFORM_REPO_READ_TOKEN`)이 필요합니다.
   - 정적 게이트웨이는 같은 pod의 서명 프록시 사이드카(`eks/static-gateway-signer.patch.yaml`)를 거쳐 Terraform 출력의 버킷 주소(`static_bucket_domain`)를 HTTPS로 읽습니다. 사이드카는 서비스 계정 `gscode-gateway/static-gateway`에 연결된 Pod Identity 역할(`static_gateway_role_arn`)로 서명하고, 버킷은 이 역할만 읽게 합니다([ADR 0054](../../docs/wiki/02-architecture/adr/0054-static-gateway-signed-s3-read.md)). ALB는 모든 호스트를 Envoy 프록시(`gscode-gateway` Service)로 보내고, 헬스체크는 Envoy의 준비 확인 포트(`19003/ready`)로 합니다.
   - Argo CD가 배포 정의 저장소의 `master`를 보게 합니다. 앱 pod는 서비스 노드 그룹에 둡니다.
   - 로그 수집기(`gscode-log-collector`)와 지표 수집기(`gscode-metrics-collector`) Application을 만듭니다. 전송 비밀번호를 Parameter Store에 먼저 넣어야 동작합니다([운영 인프라 매뉴얼 10-7·10-8](../../docs/wiki/03-conventions/aws-infra-setup.md#10-7-로그-수집기fluent-bit-켜기)).
5. **DNS**: 출력된 ALB 주소를 `gateway_alb_dns_name`에 넣고 `terraform apply`하면 `*.gscode.co.kr`, `gscode.co.kr` 레코드가 생깁니다.
6. **Jenkins** ([infra/ansible](../ansible/README.md)): `IMAGE_REGISTRY`에 `terraform output -raw ecr_registry`, `STATIC_BUCKET`에 `terraform output -raw static_bucket`, ECR Push 키에 `gscode-jenkins` IAM 사용자의 액세스 키를 넣습니다. 로컬 전용 값(`IMAGE_REGISTRY_*`, `IMAGE_PLATFORM`, `STATIC_S3_ENDPOINT`)은 비워 둡니다.
7. **배포 플랫폼**: 플랫폼 백엔드에 `DEPLOY_REPO_URL`, `DEPLOY_REPO_BRANCH=master`, `ARGOCD_BASE_URL`(클러스터 안 `http://argocd-server.argocd`), `ARGOCD_TOKEN`을 넣습니다. 토큰은 Argo CD 관리자로 로그인해 `gscode-platform` 계정에 발급합니다(`argocd account generate-token --account gscode-platform`). 플랫폼 자체의 운영 배포는 별도 작업입니다.
8. **확인용 배포 반영 알림**(HOOK-04, S15P31A406-290): Argo CD Notifications(`argocd-values.yaml`의 `notifications`)가 사용자 앱 Application이 동기화·Healthy가 되거나 Degraded가 되면 배포 플랫폼(`deployment-backend.gscode:8080/api/v1/webhooks/argocd`)에 알립니다. 웹훅 토큰은 Parameter Store `/gscode/prod/deployment/argocd-webhook-token` 하나를 Argo CD(`eks/argocd-notifications-secret.yaml`, External Secrets)와 배포 플랫폼(platform-apps `secrets.deployment.argocdWebhookToken`)이 함께 읽습니다. 등록과 켜는 순서는 [운영 인프라 매뉴얼 10-5](../../docs/wiki/03-conventions/aws-infra-setup.md#10-5-모니터링알림-비밀값-켜기)에 있습니다.

## 확인

| 확인 | 기대 |
| --- | --- |
| `kubectl -n gscode-gateway get gateway gscode` | `PROGRAMMED` `True` |
| `kubectl -n envoy-gateway-system get ingress gscode-gateway` | `ADDRESS`에 ALB 주소 |
| `curl -s -o /dev/null -w '%{http_code}' https://nothing.gscode.co.kr/` | 404 (정적 게이트웨이의 404 안내 화면). 브라우저로 열면 `https://gscode.co.kr/errors/404`로 이동해 로그인하지 않았으면 로그인 화면 |
| `curl -s -o /dev/null -w '%{http_code}' https://auth.gscode.co.kr/internal/v1/app-access/check` | 404 (인증 서버로 가지 않음) |
| `curl -s -H 'Sec-Fetch-Dest: document' -H 'Sec-Fetch-Mode: navigate' https://<도메인>.gscode.co.kr/` | 로그인했으면 머리말 문서(`<title>GSCode`), 아니면 SSO 이동(302) |
| `kubectl -n argocd get application gscode-platform gscode-bootstrap` | 둘 다 `Synced`, `Healthy` |
| `kubectl -n kube-system get ds aws-node -o yaml \| grep enable-network-policy` | `--enable-network-policy=true` |
| `kubectl get policyendpoints -A` | `gscode-gateway/static-gateway`와 `argocd`의 정책마다 하나씩 |
| 다른 Namespace의 임시 pod에서 `curl -m 5 http://static-gateway.gscode-gateway/healthz` | 연결 시간 초과(Envoy 프록시가 아니면 막힘). 앱 주소의 정적 앱·404 안내는 그대로 열림 |

## 운영에서 아직 확인하지 못한 것

운영 AWS에는 아직 아무것도 없어 아래는 로컬과 문서로만 확인했습니다. 처음 설치할 때 확인합니다.

- ALB 헬스체크가 Envoy 프록시의 `19003` 포트로 들어오는지(Load Balancer Controller가 보안 그룹 규칙을 함께 여는지)
- 정적 게이트웨이가 VPC 엔드포인트를 거쳐 버킷을 읽는지(버킷 정책의 `aws:SourceVpce`, Principal은 정적 게이트웨이 역할)
- 정적 게이트웨이의 NetworkPolicy가 동작하려면 VPC CNI의 네트워크 정책 기능을 켜야 합니다(`enableNetworkPolicy`). 켜지 않으면 정책이 무시됩니다. Terraform(`infra/terraform/platform/eks.tf`)이 켭니다(S15P31A406-552). 정책별 영향은 아래 「NetworkPolicy」에 있습니다.
- 사용자 앱 Namespace 격리 NetworkPolicy `app-isolation`(S15P31A406-562)도 같습니다. 배포 정의 저장소의 라우팅 차트가 앱 Namespace마다 만들고, 앱 pod는 같은 Namespace·Envoy 프록시에서만 받고 DNS·같은 Namespace·앱 DB·Pod Identity 에이전트·인터넷 HTTPS로만 보냅니다. 앱 DB 대역은 `eks/bootstrap.sh`가 RDS DB 서브넷 그룹에서 읽어 루트 Application의 `env.networkPolicy.databaseCidrs`로 넣습니다(`eks/app-db-cidrs.sh`). 허용 목록과 근거는 배포 정의 저장소 README 「앱 Namespace 격리」에 있습니다.
- 승인한 이미지는 `release-{공개요청 ID}`, 중단 이미지는 `release-stopped-{digest}` 태그로 보호합니다. 일반 개발 이미지의 최신 30개 보관 규칙과 보호 태그 규칙을 구분합니다. 승인 태그는 ReleaseImageTagService가 재시도하며, 중단은 태그 보호 확인 후 DB를 회수합니다.

## NetworkPolicy

운영 EKS는 VPC CNI의 네트워크 정책 기능(`enableNetworkPolicy`, 기본 standard 모드)으로 정책을 적용합니다(S15P31A406-552). 정책이 하나도 선택하지 않는 pod는 그대로 열려 있고, kubelet 상태 확인(노드 IP)은 정책과 상관없이 허용됩니다. 정책은 들어오는 방향(Ingress)만 있고 나가는 방향은 막지 않습니다.

| 정책 | 받는 곳 | 허용 | 실제로 들어오는 트래픽 |
| --- | --- | --- | --- |
| `gscode-gateway/static-gateway` (`platform/static-gateway`) | 정적 게이트웨이 8080·8081·8082 | `envoy-gateway-system`의 Envoy 프록시 pod(`app.kubernetes.io/component: proxy`) | Envoy 프록시(정적 앱, 404 안내, 머리말·파비콘), kubelet 상태 확인(`/healthz`) |
| `argocd/argocd-server` (Argo CD 차트) | Argo CD 서버 | 모든 출처 | 배포 플랫폼(`http://argocd-server.argocd`), 관리자 `port-forward` |
| `argocd/argocd-repo-server` | repo-server 8081, metrics | 서버·컨트롤러·알림·ApplicationSet / metrics는 모든 pod | Argo CD 구성 요소, kubelet 상태 확인(metrics 포트) |
| `argocd/argocd-redis` | Argo CD Redis | 서버·repo-server·컨트롤러 | Argo CD 구성 요소 |
| `argocd/argocd-application-controller`, `argocd/argocd-notifications-controller` | metrics 포트만 | 모든 pod | 들어오는 요청 없음(지표 수집기는 kubelet·kube-state-metrics만 읽음) |

- 사용자 앱 Namespace(`app-<번호>`)와 플랫폼 Namespace(`gscode`)의 정책은 아직 없습니다. 사용자 앱 Namespace 정책은 배포 정의 저장소(`charts/gscode-routing`)가 맡습니다.
- `infra/kubernetes/app-access/`의 정책은 앱 접근 차트의 예시(Namespace `gscode-apps`·`gscode-platform`)로, 운영에 반영하지 않습니다.
- 새 정책을 더할 때는 Envoy 프록시가 다른 Namespace(`envoy-gateway-system`)에 있다는 점과, 같은 pod를 고르는 정책끼리는 허용 규칙이 합쳐진다는 점을 확인합니다. 값 검사: `node --test infra/k8s/eks/tests/network-policy.test.mjs`.
