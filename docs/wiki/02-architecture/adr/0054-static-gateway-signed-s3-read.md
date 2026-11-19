# 0054. 정적 게이트웨이는 서명 프록시 사이드카와 전용 Pod Identity 역할로 정적 버킷을 읽고, 버킷은 그 역할만 읽게 한다

- 상태: 제안
- 날짜: 2026-11-10
- 결정자: (팀 검토 전)
- 관련: 보안 점검 V4-EDGE-05([점검 결과](../../03-conventions/security-review-2026-11.md)), S15P31A406-561, [ADR 0015](0015-envoy-gateway-nginx-static-gateway.md)(「S3」의 읽기 허용 방식을 바꿈), [ADR 0017](0017-platform-deletes-static-files-with-aws-sdk.md), [ADR 0043](0043-athena-s3-pod-identity-session-policy.md)

## 배경

- ADR 0015는 정적 앱 버킷을 "S3 Gateway VPC 엔드포인트를 거친 요청만 읽기 허용"으로 두었습니다. 버킷 정책은 Principal `*`에 `aws:SourceVpce` 조건만 붙인 `s3:GetObject` 허용이었고, Nginx 정적 게이트웨이는 서명 없이 S3를 읽었습니다.
- EKS 노드 서브넷이 그 엔드포인트의 라우트 테이블을 쓰므로, 클러스터 안의 **어느 pod든**(사용자 앱 pod 포함) 서명 없는 HTTPS 요청으로 이 조건을 만족합니다. 경로(`<앱>/sha256-<digest>/`)만 알면 Envoy 인증·공개 범위 검사를 거치지 않고 비공개·미공개 앱의 화면과 번들을 읽을 수 있습니다(V4-EDGE-05, 운영 버킷 정책으로 확인). 목록 조회 권한은 없어 digest를 알아야 하지만, 포털 API가 산출물 이름을 내려주므로 볼 수 있는 사람에게는 알려질 수 있습니다.
- 버킷 정책을 특정 역할로 좁히려면 정적 게이트웨이가 그 역할의 자격 증명으로 SigV4 서명해 읽어야 합니다. Nginx 공식 이미지에는 SigV4 서명 기능이 없습니다.
- 클러스터의 다른 컴포넌트(배포 플랫폼, 운영 관리, Cluster Autoscaler 등)는 모두 EKS Pod Identity(`terraform-aws-modules/eks-pod-identity`)로 AWS 권한을 받습니다. IRSA는 쓰지 않습니다.

## 검토한 선택지

1. **서명 프록시 사이드카(`awslabs/aws-sigv4-proxy`)**: AWS가 관리하는 오픈 소스 프록시이고, 공식 이미지를 Amazon ECR Public(`public.ecr.aws/aws-observability/aws-sigv4-proxy`)에 냅니다. 받은 요청을 SDK의 기본 자격 증명 체인으로 서명해 보내므로 Pod Identity를 그대로 씁니다(1.13.1은 aws-sdk-go 1.55.8, Pod Identity는 1.47.11부터 지원). Nginx 설정은 S3 주소만 바뀝니다. / 단점: 컨테이너가 하나 늘고, 응답 본문을 메모리에 다 받은 뒤 돌려주며(스트리밍하지 않음), 쓰는 SDK(aws-sdk-go v1)의 지원이 끝났습니다.
2. Nginx njs로 서명(예: NGINX의 `nginx-s3-gateway`): 같은 컨테이너에서 끝납니다. / 단점: 서명·자격 증명 갱신 스크립트를 우리가 가져와 유지해야 하고, 그 프로젝트는 ECS·IRSA·EC2 자격 증명을 기준으로 만들어져 Pod Identity(컨테이너 자격 증명 토큰) 지원을 따로 확인하고 손봐야 합니다. Nginx 이미지를 바꾸거나 스크립트를 마운트해야 합니다.
3. Envoy Gateway가 S3를 직접 서명해 읽기: ADR 0015에서 Envoy 직접 연결을 쓰지 않기로 했고(확장 API 의존), 서명은 그보다 더 많은 확장 설정이 필요합니다.
4. 버킷 정책은 그대로 두고 NetworkPolicy로 사용자 앱 pod의 S3 egress를 막기: 운영 EKS에서 NetworkPolicy가 아직 동작하지 않고(V4-EDGE-02), 사용자 앱 Namespace 정책은 외부 저장소에 있습니다. 앱이 Athena·데이터 버킷(ADR 0043)을 쓰려면 S3 egress가 필요해 엔드포인트 단위로 막을 수도 없습니다. 완화책으로는 쓸 수 있지만 버킷의 익명 허용은 남습니다.

## 결정

선택지 1로 합니다.

- **역할**: Terraform `static.tf`에 정적 게이트웨이 전용 Pod Identity 역할(`<이름>-static-gateway`)을 둡니다. 권한은 정적 버킷의 `s3:GetObject` 하나이고, `aws:SourceVpce` 조건으로 VPC 엔드포인트를 거친 요청만 됩니다. 연결 대상은 `gscode-gateway` Namespace의 `static-gateway` 서비스 계정입니다. 목록 조회는 주지 않으므로 없는 파일은 403이 오고, 정적 게이트웨이는 403과 404를 똑같이 처리합니다.
- **버킷 정책**: Principal `*` 허용을 지우고, 그 역할(Principal AWS)이 VPC 엔드포인트를 거쳐 보낸 `s3:GetObject`만 허용합니다. 퍼블릭 차단과 HTTPS 강제는 그대로입니다. Jenkins(업로드, IAM 사용자 정책)와 배포 플랫폼(삭제, ADR 0017)은 자기 IAM 정책으로 접근하므로 바뀌지 않습니다.
- **사이드카**: 운영 EKS 오버레이(`infra/k8s/eks/static-gateway-signer.patch.yaml`)가 정적 게이트웨이 Deployment에 `s3-signer` 컨테이너를 붙입니다.
  - 이미지: `public.ecr.aws/aws-observability/aws-sigv4-proxy:1.13.1`(2026-10-09 릴리스), 멀티 아키텍처 인덱스 다이제스트 `sha256:d9e62d98e8a1fc8ba8859f491a5792f9134c453a38cc4f529145149eb255bfb9`로 고정합니다. 출처는 [awslabs/aws-sigv4-proxy](https://github.com/awslabs/aws-sigv4-proxy)(Apache-2.0)의 릴리스 워크플로가 올린 공식 이미지입니다. arm64(운영 t4g 노드)·amd64를 모두 냅니다.
  - `--port=127.0.0.1:8090`: pod 루프백에서만 받고 containerPort를 열지 않습니다. 다른 pod가 이 프록시로 서명을 빌려 쓰면 막은 경로가 다시 열리기 때문입니다.
  - `--name=s3 --region=<리전> --host=<버킷 주소>`: 서명 대상과 보낼 곳을 고정합니다. S3로는 HTTPS로 보내고 인증서를 확인합니다(이미지의 CA 묶음).
  - `--strip=Connection`: Nginx가 보내는 `Connection: close`를 지워 S3 연결을 다시 씁니다.
  - 비root(65532), 읽기 전용 루트 파일 시스템, 권한 상승·capability 없음. 요청 CPU 20m·메모리 32Mi, 한도 CPU 250m·메모리 256Mi.
    - S15P31A406-595에서 요청 CPU 50m·메모리 64Mi, 한도 CPU 500m·메모리 512Mi, `GOMEMLIMIT=400MiB`로 바꿨습니다. 운영 측정(2026-11-17 ST-03)에서 동시 3,000명일 때 256Mi로 OOMKilled됐기 때문입니다. 같은 티켓에서 Nginx가 `/assets/`를 pod의 디스크에 캐시해 사이드카 요청도 줄였습니다([`infra/k8s/README.md`](../../../../infra/k8s/README.md), [스트레스 테스트 계획 7.5](../stress-test-plan.md#75-공용-정적-게이트웨이)).
  - Pod Identity 자격 증명은 사이드카에만 넣습니다(`eks.amazonaws.com/skip-containers: nginx`). 서비스 계정은 쿠버네티스 API 토큰을 마운트하지 않습니다.
- **Nginx**: 운영의 `S3_ORIGIN`은 `http://127.0.0.1:8090`(사이드카)입니다. 설정 템플릿은 공용 그대로이고, S3·사이드카의 5xx는 오류 본문 대신 `502 Bad Gateway`(캐시 안 함)로 바꿉니다. 사이드카의 오류 본문에는 자격 증명 오류 같은 내부 문구가 들어가기 때문입니다.
- **로컬**: 로컬 오버레이는 바꾸지 않습니다. 정적 게이트웨이는 사이드카 없이 SeaweedFS를 읽습니다(익명 읽기, 로컬 전용).
- **Nginx 주소 전환**: `eks/bootstrap.sh`가 Argo CD Application 패치의 `S3_ORIGIN`을 정합니다(`eks/static-gateway-origin.sh`). 지금 정적 게이트웨이 Deployment에 사이드카가 있거나 Deployment가 없으면(새 클러스터) 사이드카 주소, 사이드카가 없으면 예전처럼 버킷 주소입니다. master 릴리스 전에 다른 이유로 스크립트를 다시 실행해도 Nginx가 없는 사이드카를 부르지 않게 하기 위해서입니다.
- **운영 적용**: 중단 없이 두 번의 Terraform 적용으로 나눕니다. ① `terraform apply -target=module.static_gateway_pod_identity`(역할·연결만, 버킷 정책은 그대로) → ② master 릴리스로 사이드카 반영(Nginx는 아직 버킷을 직접 읽음), `eks/bootstrap.sh` 다시 실행으로 Nginx를 사이드카로 전환, 정적 게이트웨이 재시작(ConfigMap 환경 값은 pod를 다시 띄워야 반영) → ③ 동작 확인(정적 앱 열림, 사이드카 로그에 자격 증명 오류 없음) → ④ `terraform apply -target=aws_s3_bucket_policy.static`(익명 허용 제거). ③까지는 익명 허용이 남아 있으므로 어느 단계에서 멈춰도 정적 앱이 열립니다.

## 영향

- 클러스터 안의 pod가 서명 없이 정적 버킷을 읽던 경로가 막힙니다. 정적 게이트웨이를 Envoy를 거치지 않고 직접 부르는 경로(V4-EDGE-02, NetworkPolicy)는 이 결정과 따로 막아야 합니다.
- 정적 파일 요청이 pod 안에서 한 번 더 거칩니다(루프백). 지금까지 Nginx는 요청마다 S3에 새 TLS 연결을 열었지만, 사이드카는 S3 연결을 다시 쓰므로 체감 지연은 크게 늘지 않을 것으로 봅니다(운영 측정은 적용 때). 캐시 정책(`assets/` 1년, 나머지 `no-cache`)과 조건부 요청(304)·Range는 그대로입니다.
- 사이드카는 응답 본문을 메모리에 다 받은 뒤 돌려줍니다. 정적 파일 하나가 메모리 한도(256Mi)에 가까우면 사이드카가 OOM으로 다시 시작합니다. 정적 앱의 파일은 빌드 결과물이라 보통 수 MB 이하입니다.
  - 운영 측정에서는 큰 파일이 아니라 동시 요청 수가 문제였습니다. CPU 상한에 막혀 진행 중인 요청이 쌓이면 작은 파일만으로도 한도를 넘습니다(ST-03 3,000명). S15P31A406-595의 캐시·한도 조정이 이 대응입니다.
  - 재측정(2026-11-20 ST-04)에서 캐시하지 않던 `/assets/` 밖 4MB 파일을 동시 400명이 받으면 OOM 없이 처리량에서 막혔습니다(p95 25초, 오류 7%). S15P31A406-611에서 그 파일들(HTML 문서 제외)도 Nginx 서버 캐시에 넣어 사이드카로는 pod마다 버전·파일당 한 번만 가게 했습니다. `Content-Length` 50,000,000바이트(약 48MiB) 이상인 파일은 캐시하지 않아 지금처럼 사이드카가 요청마다 메모리에 다 받습니다([스트레스 테스트 계획 7.5](../stress-test-plan.md#75-공용-정적-게이트웨이)).
- 사이드카가 멈추거나 자격 증명을 받지 못하면 그 pod의 정적 앱 요청은 502가 됩니다. 사이드카가 멈추면 pod가 Ready가 아니게 되어 Service에서 빠지고, 두 pod가 모두 그러면 Envoy가 503을 줍니다. 404 안내(8081)·머리말(8082)은 사이드카를 쓰지 않아 그대로입니다.
- 사이드카가 쓰는 aws-sdk-go v1은 2025-07-31에 지원이 끝났습니다. 서명·자격 증명 부분은 바뀌지 않는 표준이지만, 프로젝트가 SDK v2로 옮기거나 보안 수정이 나오면 버전을 올립니다. 올릴 때는 `infra/k8s/eks/tests/static-gateway-signer.test.mjs`(Docker)로 서명 요청이 SeaweedFS의 서명 검사를 통과하는지 확인합니다.
- 되돌리기: 버킷 정책을 먼저 이전 정책(Principal `*` + `aws:SourceVpce`)으로 되돌리고(이 MR 이전 `static.tf`로 `-target=aws_s3_bucket_policy.static`), 그 뒤 Argo CD Application 패치의 `S3_ORIGIN`을 `https://<버킷 주소>`로 되돌려 정적 게이트웨이를 다시 시작합니다. 사이드카는 남아 있어도 쓰이지 않습니다.
- 확인: `node --test infra/k8s/eks/tests/static-gateway-signer.test.mjs`가 운영·로컬 오버레이 렌더링, Terraform 정책(익명 허용 없음, 역할 권한), `bootstrap.sh` 패치를 보고, Docker가 있으면 같은 사이드카 이미지를 Nginx와 한 네트워크 네임스페이스에 띄워 서명을 검사하는 SeaweedFS(익명 읽기 없음)와 Pod Identity 에이전트 흉내로 서명 요청·한글 파일 이름·SPA·304·Range, pod 밖에서 사이드카에 닿지 않음, 자격 증명 실패와 사이드카 중단 때 502를 확인합니다. 실제 EKS Pod Identity 연결과 S3 서명은 운영 적용 ③에서 확인합니다.
