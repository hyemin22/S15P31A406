# 0014. 배포 정의 저장소에 플랫폼이 커밋하고, Argo CD가 반영한다

- 상태: 제안
- 날짜: 2026-10-20
- 결정자: 팀 OS
- 관련: CI/CD 자동 배포, 개발 배포, 공개 배포, S15P31A406-147, [ADR 0010](0010-jenkins-build-record-dispatch-job.md), [ADR 0011](0011-promote-dev-pod-on-approval.md), [ADR 0015](0015-envoy-gateway-nginx-static-gateway.md)

## 배경

Jenkins는 산출물을 ECR에 올리는 데까지만 하고 클러스터를 직접 바꾸지 않습니다([ADR 0002](0002-eks-based-deployment.md) 갱신). 그 뒤 산출물을 실행 환경에 반영하는 경로가 비어 있었습니다.

- 시스템 아키텍처는 "Argo CD가 바뀐 배포 정의를 보고 배포한다"고만 적었고, 배포 정의 저장소의 구조와 누가 그 저장소를 바꾸는지는 미결이었습니다.
- [ADR 0011](0011-promote-dev-pod-on-approval.md)은 Helm release를 개발·운영으로 고정하지 않고 배포 단위로 만들어, 공개 주소가 가리킬 release만 바꾸고 이전 release를 지울 수 있어야 한다고 했습니다.
- 앱 타입마다 산출물이 다릅니다. 정적 앱(`STATIC_WEBSITE`)은 빌드한 정적 파일이고, 나머지(`FE_ONLY`, `FE_BE`, `FE_BE_DB`)는 컨테이너 이미지입니다. FE+BE 앱은 Spring Boot가 프론트엔드까지 제공하므로 이미지 하나입니다([ADR 0015](0015-envoy-gateway-nginx-static-gateway.md)).
- 개발 배포 진행 상황(DEP-06)은 지금 Jenkins 빌드가 끝나면 성공으로 봅니다. 하지만 이미지가 올라간 뒤에도 pod가 뜨지 않으면 현업자는 개발 주소에서 앱을 볼 수 없습니다.

## 검토한 선택지

1. **플랫폼이 Kubernetes API로 직접 배포**: 구성 요소가 적습니다. 대신 클러스터 상태의 원본이 플랫폼 코드 안에 흩어지고, 아키텍처 확정안(Argo CD)과 멘토 권고에서 벗어납니다.
2. **Jenkins가 배포 정의를 커밋**: 빌드 직후 바로 반영됩니다. 대신 심사 중에는 개발 배포 이미지를 바꾸지 않는다는 규칙(ERR-DEP-08)을 Jenkins가 알아야 하고, 승인할 때 바꾸는 주체(플랫폼)와 갈라집니다.
3. **배포 정의 저장소를 따로 두고 플랫폼만 커밋, Argo CD가 반영**: 개발 배포와 승격을 같은 주체가 같은 방식으로 바꿉니다. 바뀐 내역이 Git 이력으로 남습니다. 대신 GitLab 저장소와 Argo CD를 운영해야 합니다.

## 결정

선택지 3을 채택합니다.

### 산출물과 기록

| 앱 타입 | 산출물 | 위치 |
| --- | --- | --- |
| `FE_ONLY`, `FE_BE`, `FE_BE_DB` | 컨테이너 이미지 하나(ARM64) | ECR `apps/{도메인}-{프로젝트 ID}` |
| `STATIC_WEBSITE` | 정적 파일 | ECR 같은 저장소에 OCI 아티팩트로 보관하고, 같은 빌드에서 S3 `{도메인}-{프로젝트 ID}/sha256-{digest}/`에도 올림 |

- ECR 태그는 배포 ID(`{프로젝트 ID}-{UUID}`)입니다. Jenkins 빌드, ECR, 배포 정의가 배포 ID 하나로 이어집니다.
- 앱마다 산출물이 하나이므로 `app.develop_image_name`, `app.deploy_image_name`, `publish_request.image_name`에는 digest로 고정한 참조 하나(`{레지스트리}/apps/{도메인}-{프로젝트 ID}@sha256:…`)를 기록합니다. 스키마는 바꾸지 않습니다.
- S3 경로는 digest마다 따로라서 덮어쓰지 않습니다. 이미 있는 경로에는 다시 올리지 않습니다.

### 배포 정의 저장소

[`gscode-deploy-manifests`](https://lab.ssafy.com/gscode/gscode-deploy-manifests)를 따로 둡니다. 커밋은 배포 플랫폼만 GitLab API로 합니다.

```text
gscode-deploy-manifests/
  argocd/                       # ApplicationSet, AppProject
  charts/
    gscode-app/                 # 컨테이너 앱 release: Deployment, Service
    gscode-routing/             # 앱 주소: 개발·공개 주소의 HTTPRoute (ADR 0015)
  apps/
    oil-stock-3/                # {도메인}-{프로젝트 ID}
      app.yaml                  # 앱 타입, 도메인, resources
      routing.yaml              # dev, prod가 가리킬 배포 ID (정적 앱은 S3 경로도)
      releases/
        3-5f0c2a7e…/values.yaml # 산출물 참조(digest)
```

- ApplicationSet이 `releases/*`마다 Application(`<앱>-r<배포 ID의 sha256 앞 10자>`)을 하나씩 만들고, 앱마다 라우팅 Application(`<앱>-routing`)을 하나 만듭니다. 정적 앱의 release Application은 쿠버네티스 리소스가 없는 빈 Application입니다.
- release Application 이름이 Helm release, Deployment, Service 이름입니다. 라우팅 차트는 같은 규칙으로 Service 이름을 계산합니다.
- 앱마다 Namespace(`app-{프로젝트 ID}`)를 하나 두고, 그 앱의 개발·운영 release를 함께 둡니다.
- 앱마다 남는 release는 개발 주소와 공개 주소가 가리키는 것뿐입니다(최대 2개).
- 파일 형식(`app.yaml`, `routing.yaml`, `releases/<배포 ID>/values.yaml`)은 저장소의 README에 있습니다.

### 브랜치와 환경

브랜치 하나가 환경 하나입니다. 환경별 값(도메인, Gateway 위치, 외부 인증)은 파일이 아니라 `argocd/` 차트를 가리키는 루트 Application이 넣으므로, `apps/`의 앱 정의는 어느 환경에서든 같습니다.

| 브랜치 | 환경 | 루트 Application |
| --- | --- | --- |
| `master` (기본 브랜치) | 운영 EKS | 운영 배포 때 만듭니다 |
| `e2e/<사용자>` | 각자의 로컬 Docker Desktop Kubernetes | `infra/k8s/local/bootstrap.sh` |

차트를 고치면 `master`에 MR로 반영하고, 각자의 `e2e/<사용자>` 브랜치에 `master`를 병합합니다. 로컬 Argo CD는 읽기 전용 Deploy Token으로 저장소를 읽습니다.

### 흐름

1. Jenkins가 산출물을 올리고 HOOK-01로 알립니다.
2. 플랫폼은 앱 행을 잠그고 개발 배포 이미지를 기록한 뒤, 같은 잠금 안에서 커밋 하나로 `releases/{배포 ID}`를 추가하고 `routing.yaml`의 `dev`를 바꿉니다. 이전 개발 release가 운영 release가 아니면 같은 커밋에서 지웁니다.
3. Argo CD가 커밋을 반영해 개발 pod를 띄우거나, 정적 앱의 개발 주소를 새 S3 경로로 바꿉니다.
4. 승인(APR-03)하면 플랫폼이 커밋 하나로 `routing.yaml`의 `prod`를 심사한 배포 ID로 바꾸고 이전 운영 release를 지웁니다. 승격 직후 `dev`도 그 release를 계속 가리키므로 `app.develop_image_name`은 바뀌지 않습니다.
5. 승인한 산출물에는 ECR에서 `release-{공개 요청 ID}` 태그를 하나 더 붙입니다. ECR 수명 주기 정책은 이 태그가 붙은 산출물을 지우지 않습니다. 2026-11-03에 구현했습니다([갱신](#갱신-2026-11-03-공개-승인-이미지-태그-구현)).

### 커밋 규칙

- 커밋 메시지에 배포 ID를 넣습니다.
- 바꿀 내용이 지금 저장소와 같으면 커밋하지 않습니다. 같은 웹훅이 다시 와도 결과가 같습니다.
- 웹훅 처리 중 커밋에 실패하면 502(ERR-COMMON-07)로 응답합니다. Jenkins가 다시 보내고, 끝내 실패하면 빌드가 실패로 끝납니다([ADR 0010](0010-jenkins-build-record-dispatch-job.md)).
  - 2026-10-29 갱신(S15P31A406-371): 이제 확인용 배포를 플랫폼 실패로 끝내고 204로 응답해 다시 보내지 않게 합니다. 이유와 기준은 [ADR 0031](0031-dev-deploy-status-summary-in-db.md#갱신-2026-10-29-플랫폼-실패와-반영-판정-유예)에 있습니다.
- 승인 중 커밋에 실패하면 승인을 되돌리고 502로 응답합니다([ADR 0011](0011-promote-dev-pod-on-approval.md)).

### 진행 상황(DEP-06)의 성공 기준

Jenkins 빌드가 성공한 것만으로는 성공이 아닙니다. 마지막 단계인 개발 배포(`Deploy Dev`)는 Jenkins가 아니라 Argo CD에서 읽습니다.

- 플랫폼은 그 배포 ID의 release를 추가한 커밋을 GitLab에서 찾고, Argo CD가 그 커밋이나 이후 리비전으로 동기화(Synced)했는지 확인합니다.
- release Application과 라우팅 Application이 모두 Synced이고 Healthy이면 성공입니다. 그 리비전에서 release Application이 Degraded이거나 커밋 뒤 10분 안에 Healthy가 되지 않으면 실패입니다. 그 전에는 진행 중입니다.
- 라우팅 Application의 Degraded는 바로 실패로 보지 않습니다. 첫 배포에서는 라우팅이 release보다 먼저 반영돼, HTTPRoute가 아직 없는 Service를 가리키는 동안 잠깐 Degraded이기 때문입니다. 계속되면 시간 초과로 실패합니다.
- release를 커밋하지 않은 성공 빌드(공개 심사 중에 끝난 빌드, digest가 없는 이미지)는 개발 배포 단계를 `NOT_RUN`으로 둡니다. 다음 개발 배포로 release가 지워진 배포는 지금 상태를 볼 수 없으므로, 커밋까지 됐던 것으로 성공이라고 봅니다.
- 플랫폼은 Argo CD API를 읽기 전용 계정으로 조회합니다. 결과는 따로 저장하지 않고 그때그때 읽습니다([ADR 0010](0010-jenkins-build-record-dispatch-job.md)과 같은 방식).
- 커밋한 뒤에는 Argo CD에 그 앱의 Application을 다시 읽으라고 요청합니다(refresh). 요청하지 않으면 Argo CD가 저장소를 다시 읽을 때까지(기본 3분) 반영되지 않습니다.

## 로컬 확인 (2026-10-20)

로컬 Docker Desktop Kubernetes에서 플랫폼 대신 스크립트(`infra/k8s/local/publish-sample.sh --commit`)로 커밋해 아래를 확인했습니다([로컬 통합 테스트 3-1절](../../03-conventions/local-e2e.md#3-1-로컬-kubernetes-배포-실행-환경)).

| 흐름 | 결과 |
| --- | --- |
| 정적 앱 개발 배포 | 커밋 후 약 30초 만에 개발 주소가 200. SPA 경로, `assets/` 캐시, 없는 파일 404 |
| 컨테이너 앱 개발 배포와 승격 | 개발·공개 주소가 같은 pod로 응답. 사용자가 보낸 `X-GSCode-Member-Id` 헤더는 앱에 닿지 않음 |
| 승격 뒤 다시 개발 배포 | 새 release pod가 뜨고 개발 주소만 새 pod로. 공개 주소는 이전 pod 유지 |
| 두 번째 release 승격 | 공개 주소가 심사한 pod로 바뀌고, 이전 운영 release(Application, pod)가 지워짐 |
| 앱 삭제 | Application, pod, HTTPRoute, ReferenceGrant가 지워지고 주소는 404 |
| 실제 파이프라인(2026-10-21) | MR !52 표준 파이프라인이 표준 템플릿 저장소를 빌드해 Harbor(ECR 대신)·SeaweedFS(S3 대신)에 올리고, 플랫폼 웹훅 → 커밋 → Argo CD로 정적 앱과 FE+BE 앱이 개발 주소에서 응답. DEP-06이 `Deploy Dev`까지 성공. 승인 뒤 약 4초 만에 공개 주소 응답 |
| 플랫폼 연동(2026-10-21) | 배포 백엔드가 웹훅을 받아 개발 배포를 커밋해 24초 뒤 개발 주소가 응답하고, 같은 커밋에서 이전 release를 지움. 승인 API가 승격을 커밋하고 Argo CD에 다시 읽기를 요청해 3초 뒤 공개 주소가 같은 pod로 응답. DEP-06이 쓰는 GitLab 경로 이력·merge_base와 Argo CD의 동기화 리비전이 구현의 가정과 같음 |
| 웹훅(HOOK-01, 2026-10-21) | 성공 빌드의 digest 참조가 `app.develop_image_name`에 기록되고, 배포 정의 저장소에 커밋한 값과 같은 문자열임. 실패 빌드·배포 ID와 프로젝트 불일치·공개 심사 중에는 기록하지 않음. 토큰이 틀리면 401, 필수 값이 없으면 400 |

확인하면서 알게 된 점입니다.

- **`Synced`는 이전 커밋 기준일 수 있습니다.** 두 번째 개발 배포 직후 라우팅 Application은 이전 커밋으로 `Synced/Healthy`였고, 새 커밋을 반영하기까지 약 60초 걸렸습니다. DEP-06은 상태만 보지 않고 동기화한 리비전이 그 커밋 이후인지 확인해야 합니다(위 성공 기준).
- **새 앱·release 디렉터리는 ApplicationSet이 저장소를 다시 읽어야 찾습니다.** 기본 간격은 180초라서, 로컬은 30초로 줄였습니다(`argocd/` 차트의 `requeueAfterSeconds`).
- **Argo CD는 자기가 만든 Namespace를 지우지 않습니다.** 앱을 지워도 `app-{프로젝트 ID}` Namespace가 남으므로, 폐기할 때 플랫폼이 지웁니다(S15P31A406-123).
- **첫 배포의 라우팅 Application은 잠깐 Degraded입니다.** 실제 파이프라인 확인 때 DEP-06이 한때 실패로 답했던 원인입니다. 위 성공 기준에 반영했습니다.
- **첫 배포에는 커밋 뒤 다시 읽기 요청이 403입니다.** ApplicationSet이 아직 Application을 만들지 않았기 때문이고(Argo CD는 없는 Application에 403을 줌), 권한 문제가 아닙니다. 다음 배포부터는 `get` 권한만으로 다시 읽기가 됩니다.
- **정적 앱 OCI 아티팩트의 digest는 빌드마다 다릅니다.** ORAS가 만든 시각을 manifest에 넣기 때문입니다. 같은 소스를 다시 빌드해도 새 S3 경로가 생깁니다.

## 영향

- Jenkins 파이프라인에서 `Deploy Dev` 단계를 빼고, 정적 앱은 `Push Image` 단계에서 OCI 아티팩트 Push와 S3 업로드를 함께 합니다(S15P31A406-52). 웹훅의 `imageName`은 digest 참조로 채웁니다.
- 플랫폼에 GitLab 배포 정의 저장소 쓰기 토큰, Argo CD 읽기 전용 토큰, ECR 태그 추가 권한(Pod Identity)이 필요합니다.
- Terraform: 정적 파일 버킷(`static.tf`), Jenkins의 그 버킷 업로드 권한, `release-` 태그 보존 규칙, Gateway ALB의 DNS 레코드를 추가했습니다(적용 전). "최신 30개 보관" 규칙만 있으면 개발 배포를 30번 넘게 했을 때 운영 중인 이미지가 지워지므로, 승인할 때 `release-` 태그를 붙이는 기능이 필요합니다(2026-11-03 구현, [갱신](#갱신-2026-11-03-공개-승인-이미지-태그-구현)).
- 운영 EKS 설치(AWS Load Balancer Controller, Envoy Gateway, Argo CD, ALB Ingress, 루트 Application)는 `infra/k8s/eks`에 있습니다(적용 전, [순서](../../../infra/k8s/README.md)).
- 배포 정의 저장소가 클러스터 상태의 원본이 됩니다. 사람이 이 저장소를 직접 고치지 않습니다. 고쳐야 하면 플랫폼 기능으로 만듭니다.
- 앱마다 Namespace를 두는 결정은 개발·공개 Namespace 분리 계획(S15P31A406-55)을 대체합니다.
- 지운 release의 S3 정적 파일은 남습니다. 정리는 폐기 자원 정리(S15P31A406-123)에서 다룹니다.
- 롤백(DEP-13)은 ECR의 이전 산출물로 release를 새로 추가하고 `prod`를 바꾸는 방식으로 할 수 있습니다.
- [ADR 0011](0011-promote-dev-pod-on-approval.md)의 미결 "승격 직후 개발 주소가 무엇을 가리킬지"는 흐름 4번으로 정합니다.

## 갱신 (2026-11-03): 공개 승인 이미지 태그 구현

흐름 5번을 S15P31A406-445로 구현했습니다. 공개 버전 롤백(DEP-12·13, [ADR 0035](0035-app-database-rds-iam-versioned-clone.md) 18절)이 예전 승인 산출물로 되돌리므로, 그 이미지가 수명 주기 정책의 「최신 30개」 규칙에 지워지면 롤백이 실패하기 때문입니다.

- **위치**: 배포 플랫폼(`kr.co.gscode.deployment.releasetag`)입니다. 승인 시점과 공개 요청 ID를 아는 곳이 플랫폼이고, 이미 쓰는 AWS SDK ECR 모듈(`software.amazon.awssdk:ecr`, 중단 이미지 보호 태그와 같은 것)로 충분해 새 라이브러리·ADR이 필요 없습니다. Jenkins는 승인 뒤에 돌지 않으므로 맡기지 않았습니다.
- **시점**: 앱 DB 전환이 없는 승인(APR-03)은 승인 반영을 마쳐 `APPROVED`가 커밋된 뒤([API 명세](../api-spec.md#공개-승인-비동기-반영)), 앱 DB 공개 승인 전환([ADR 0035](0035-app-database-rds-iam-versioned-clone.md) 6절)은 전환을 마쳐 `APPROVED`가 커밋된 뒤입니다. 전환이 실패한 요청(`PROMOTION_FAILED`)에는 붙이지 않습니다. 같은 산출물을 다시 승인한 요청(S15P31A406-423)도 새 요청 ID의 태그를 하나 더 붙입니다(이미지 하나에 태그 여러 개).
- **방식**: 다시 빌드하지 않고 `BatchGetImage`로 digest의 manifest를 읽어 `PutImage`로 태그만 더합니다. `PutImage`에 digest를 함께 넘겨 다른 이미지가 생기지 않게 하고, 멀티 아키텍처 목록·OCI 형식을 그대로 받도록 받을 형식을 모두 적습니다. 같은 태그가 이미 그 이미지에 있으면 성공으로 봅니다(`IMMUTABLE` 저장소의 `ImageAlreadyExists`·`ImageTagAlreadyExists` 포함).
- **실패 처리**: 태그는 별도 스레드에서 붙이고, 실패해도 승인은 그대로입니다. 경고 로그를 남기고, 1시간마다 최근 7일 안에 승인된 요청을 모두 다시 확인해 빠진 태그를 붙입니다(`RELEASE_IMAGE_TAG_RETRY_INTERVAL`·`RELEASE_IMAGE_TAG_RETRY_WINDOW`). 배포 플랫폼이 다시 떠 잃은 작업도 이 재시도가 붙입니다. 태그 여부는 ECR 자체가 기록이므로 DB 스키마를 바꾸지 않았습니다.
- **로컬 E2E**: 산출물이 Harbor에 있으므로 ECR digest 참조(`<계정>.dkr.ecr.<리전>.amazonaws.com/apps/...@sha256:...`)가 아니면 건너뜁니다. 기능 플래그 `RELEASE_IMAGE_TAG_ENABLED`(기본 `true`)로 끌 수도 있습니다.
- **권한**: 배포 플랫폼 Pod Identity 역할의 정책 `app-db`에 이미 있는 앱 저장소(`apps/*`)의 `ecr:BatchGetImage`·`ecr:PutImage`(중단 이미지 보호용, `ProtectAndDeleteAppImages`)를 함께 씁니다. 새 IAM 작업은 없습니다.
- **소급 적용**: 이 기능 전에 승인한 요청은 같은 코드(`ReleaseImageTagBackfillKt`)를 운영 배포 플랫폼 이미지의 임시 Job으로 돌려 붙입니다. 기본은 미리보기이고 `--yes`일 때만 붙입니다([운영 매뉴얼 10-12](../../03-conventions/aws-infra-setup.md#10-12-공개-승인-이미지-태그-소급-적용-s15p31a406-445)). 이미 지워진 이미지는 「이미지 없음」으로 알려 줍니다.
