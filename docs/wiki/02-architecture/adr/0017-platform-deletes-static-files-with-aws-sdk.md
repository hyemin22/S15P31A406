# 0017. 프로젝트를 삭제하면 배포 플랫폼이 AWS SDK로 정적 앱 파일을 지운다

- 상태: 제안
- 날짜: 2026-10-21
- 결정자: 팀 OS
- 관련: 프로젝트 삭제(PROJ-09), 비활성 서비스 정리(보관·폐기), 폐기 자원 정리, S15P31A406-155, S15P31A406-123, [ADR 0014](0014-gitops-deploy-repo-argocd.md), [ADR 0015](0015-envoy-gateway-nginx-static-gateway.md)

## 배경

- 현업자가 프로젝트를 지우면 개발·운영 pod와 정적 앱 파일도 함께 지워야 합니다. 운영 관리(ops)의 보관(ARCHIVE) 절차도 같은 자원 제거를 배포 플랫폼에 요청하기로 했습니다(운영관리 API 명세의 `DELETE /internal/projects/{projectId}/resources`).
- pod와 주소는 배포 정의 저장소에서 앱 디렉터리를 지우면 Argo CD가 지웁니다([ADR 0014](0014-gitops-deploy-repo-argocd.md)). 정적 앱 파일은 Jenkins가 정적 앱 버킷의 `<앱 Job>/sha256-<digest>/`에 빌드마다 새로 올리므로, 앱을 지워도 그대로 남습니다.
- 정적 앱 버킷에 쓰는 것은 지금 Jenkins뿐이고, Jenkins에는 일부러 삭제 권한을 주지 않았습니다(`infra/terraform/platform/jenkins.tf`). 배포 플랫폼에는 S3를 다루는 코드와 권한이 없습니다.

## 검토한 선택지

1. **배포 플랫폼이 AWS SDK(S3)로 직접 지움**: 삭제 요청 안에서 결과를 바로 알 수 있고, 실패하면 앱을 폐기하지 않고 다시 시도할 수 있습니다. 백엔드에 AWS SDK 의존성이 생기고, 배포 플랫폼 역할에 정적 앱 버킷 목록·삭제 권한을 줘야 합니다.
2. **Jenkins 정리 Job**: 플랫폼은 Job만 실행하고 Jenkins가 aws CLI로 지웁니다. SDK는 필요 없지만 결과를 웹훅으로 따로 받아야 하고, 사용자 코드를 실행하는 Jenkins에 삭제 권한을 줘야 합니다.
3. **지우지 않음(주소만 닫음)**: HTTPRoute가 없어지면 주소는 404이므로 당장은 문제가 없습니다. 파일이 쌓이고, 폐기 자원 정리(S15P31A406-123)로 미뤄집니다.

## 결정

1번을 선택합니다.

- 배포 백엔드에 `software.amazon.awssdk:s3`(동기 클라이언트, Netty 제외)를 더합니다. 버전은 AWS SDK BOM으로 맞춥니다.
- `S3StaticFileStore`가 `<앱 Job>/` 아래 키를 1,000개씩 읽어 `DeleteObjects`로 지웁니다. 지울 파일이 없으면 아무것도 하지 않으므로 같은 요청을 다시 해도 안전합니다.
- 운영(EKS)은 키 없이 Pod Identity로 접근합니다. 서비스 계정 하나에는 Pod Identity 역할을 하나만 연결할 수 있어, 배포 플랫폼(`gscode-platform`)이 이미 쓰는 가이드 버킷 역할에 정적 앱 버킷의 `s3:ListBucket`, `s3:DeleteObject`만 더합니다. 업로드 권한은 주지 않으므로 정적 앱 버킷에 쓰는 것은 여전히 Jenkins뿐입니다.
- 로컬은 SeaweedFS 주소와 키(`STATIC_FILES_*`)를 넣고 경로 방식(path-style)으로 접근합니다. S3 호환 저장소가 새 체크섬 헤더를 모를 수 있어, 체크섬은 API가 요구할 때만 붙입니다.
- 자원 제거는 `AppResourceService` 한 곳에서 합니다(배포 정의 삭제 → 정적 앱 파일 삭제). 프로젝트 삭제가 먼저 쓰고, ops의 보관 절차는 내부 API 호출자 인증이 정해진 뒤 같은 서비스를 내부 API로 엽니다.

## 영향

- 삭제가 중간에 실패하면 ERR-COMMON-07(502)을 돌려주고 앱 상태를 그대로 둡니다. 다시 요청하면 남은 자원부터 지웁니다.
- 운영에 적용하려면 Terraform(`infra/terraform/platform/static.tf`의 `platform_static_cleanup`)을 사람이 확인하고 적용한 뒤, 배포 백엔드에 `STATIC_FILES_BUCKET`을 넣어야 합니다. 값이 없으면 정적 앱 파일을 지우지 않고 pod·주소만 닫습니다.
- Argo CD가 만든 Namespace(`app-<프로젝트 ID>`), ECR 이미지, GitLab 저장소, 앱 데이터는 이 결정으로 지우지 않습니다. 폐기 자원 정리(S15P31A406-123)와 ops 폐기 절차에서 다룹니다.
- 백엔드 이미지가 AWS SDK만큼 커집니다(S3 동기 클라이언트와 Apache HTTP 클라이언트).
