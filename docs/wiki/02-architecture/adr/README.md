# ADR (Architecture Decision Records)

되돌리기 어렵거나 팀 전체에 영향을 주는 기술 결정을 기록합니다.

## 작성 방법

1. [`_template.md`](_template.md)를 복사해 `NNNN-짧은-제목.md`로 만듭니다 (예: `0002-gitops-argocd.md`).
2. 상태를 `제안`으로 두고 MR을 올립니다.
3. 팀 합의 후 `채택`으로 바꿔 병합합니다. 나중에 결정이 바뀌면 기존 ADR을 지우지 않고 `대체됨(→ NNNN)`으로 표시합니다.

## 목록

상태: 💬 제안 · ✅ 채택 · 🔄 대체됨 · 🗑️ 폐기

| 번호 | 제목 | 상태 |
| --- | --- | --- |
| [0001](0001-record-architecture-decisions.md) | 아키텍처 결정을 ADR로 기록한다 | ✅ 채택 |
| [0002](0002-eks-based-deployment.md) | 사용자 앱을 EKS에 컨테이너로 배포한다 | ✅ 채택 |
| [0003](0003-terraform-iac.md) | AWS 인프라를 Terraform으로 관리한다 | ✅ 채택 |
| [0004](0004-shadcn-vue-ui.md) | 모든 프론트엔드의 UI를 shadcn-vue로 만든다 | 🔄 대체됨 → 0038 |
| [0005](0005-static-frontend-s3-cloudfront.md) | 사용자 앱의 프론트엔드를 OCI 아티팩트로 보관하고 S3·CloudFront로 배포한다 | 🔄 일부 대체됨 → 0015 |
| [0006](0006-auth-token-session.md) | SAML 로그인 이후 Bearer JWT와 PostgreSQL 리프레시 세션을 사용한다 | 🔄 일부 대체됨 → 0007 |
| [0007](0007-redis-auth-session.md) | Redis 로그인 세션과 서명된 리프레시 토큰 세대를 사용한다 | ✅ 채택 (회원별 폐기·생성 순서 보완안: 0012) |
| [0008](0008-backend-multi-project-shared-jwt.md) | 백엔드를 루트 멀티 프로젝트로 묶고 플랫폼 JWT 검증 규칙을 공통 모듈로 공유한다 | ✅ 채택 |
| [0009](0009-ssafy-ec2-ansible-docker-compose.md) | SSAFY EC2를 Ansible로 구성하고 Jenkins를 Docker Compose로 띄운다 | ✅ 채택 |
| [0010](0010-jenkins-build-record-dispatch-job.md) | 개발 배포 기록은 Jenkins 빌드 기록으로 두고, 앱별 Job은 입구 Job이 만든다 | 💬 제안 (앱별 최근 상태 요약 보완: 0031) |
| [0011](0011-promote-dev-pod-on-approval.md) | 공개 배포는 심사한 개발 pod를 운영 pod로 승격한다 | 💬 제안 (일부 수정됨 → 0035) |
| [0012](0012-redis-member-session-revocation.md) | 회원별 세션 폐기 상태를 Redis에서 관리한다 | 💬 제안 |
| [0013](0013-ci-disposable-build-containers.md) | 표준 파이프라인은 사용자 코드를 단계마다 일회용 컨테이너에서 실행한다 | 💬 제안 |
| [0014](0014-gitops-deploy-repo-argocd.md) | 배포 정의 저장소에 플랫폼이 커밋하고, Argo CD가 반영한다 | 💬 제안 |
| [0015](0015-envoy-gateway-nginx-static-gateway.md) | 앱 요청은 Envoy Gateway가 인증 서버로 확인하고, 정적 앱은 Nginx 정적 게이트웨이가 S3에서 제공한다 | 💬 제안 |
| [0016](0016-app-host-authentication-envoy.md) | 앱 주소는 Envoy 외부 인증과 호스트 전용 브라우저 세션으로 보호한다 | 💬 제안 (회원 권한 판정 절은 🔄 일부 대체됨 → 0059) |
| [0017](0017-platform-deletes-static-files-with-aws-sdk.md) | 프로젝트를 삭제하면 배포 플랫폼이 AWS SDK로 정적 앱 파일을 지운다 | 💬 제안 |
| [0018](0018-platform-owned-gitlab-repository.md) | 프로젝트 저장소는 플랫폼이 만들고 소유하며, 현업자는 Developer로 초대한다 | ✅ 채택 |
| [0019](0019-mcp-tools-from-rest-api.md) | 현업자 API는 모두 MCP 도구로도 열고, 도구는 REST API에서 만든다 | 💬 제안 |
| [0020](0020-mcp-oauth-browser-consent.md) | MCP 연결은 브라우저 동의(OAuth 2.1)로 하고, 사용자가 토큰을 다루지 않게 한다 | 💬 제안 |
| [0021](0021-app-monitoring-service-tokens.md) | 계측·내부 호출은 인증 서버가 발급한 전용 JWT로 인증한다 | 💬 제안 |
| [0022](0022-eks-node-autoscaling.md) | EKS 노드를 Cluster Autoscaler로 늘리고 줄이며, VPC CNI prefix delegation으로 노드당 pod 수를 늘린다 | 💬 제안 |
| [0023](0023-platform-ci-gitlab-runner-gitops.md) | 플랫폼 자체의 CI/CD는 GitLab CI(SSAFY EC2 Runner)로 하고, 운영 반영은 배포 정의 저장소 커밋(GitOps)으로 한다 | 💬 제안 |
| [0024](0024-app-shell-iframe.md) | 앱 주소는 플랫폼 머리말을 먼저 띄우고, 앱은 같은 주소의 iframe으로 보여 준다 | 💬 제안 |
| [0025](0025-rules-managed-in-ops-check-ref.md) | 개발 규칙의 원본을 운영 관리로 옮기고, Jenkins 검사 버전을 규칙 묶음 버전과 나눈다 | 🔄 대체됨 → 0040 |
| [0026](0026-shared-db-schema-source-and-versioned-changes.md) | 공통 DB 스키마 원본을 하나로 두고, 변경은 버전 문서로 운영에 수동 적용한다 | 💬 제안 |
| [0027](0027-windows-start-launcher.md) | Windows 시작 도우미로 포털에서 선택한 AI 도구를 열고 기획·저장소 다운로드를 잇는다 | 💬 제안 |
| [0028](0028-portal-app-viewer.md) | 포털의 헤더·사이드바를 유지하며 별도 출처의 배포 앱을 본문에 표시한다 | 💬 제안 |
| [0029](0029-thumbnail-capture-token-playwright.md) | 앱 썸네일 자동 촬영은 배포 플랫폼이 발급한 단기 촬영 토큰과 Jenkins의 Playwright 일회용 컨테이너로 한다 | 💬 제안 |
| [0030](0030-fluent-bit-log-collector.md) | 운영 EKS의 컨테이너 로그는 노드마다 도는 Fluent Bit가 모아 SSAFY EC2의 Loki로 보내고, 환경은 이미지 digest로 고른다 | 💬 제안 |
| [0031](0031-dev-deploy-status-summary-in-db.md) | 앱마다 최근 확인용 배포 상태만 DB에 두고, 웹훅으로 바꾼다 | 💬 제안 |
| [0032](0032-eks-metrics-prometheus-agent-remote-write.md) | 운영 EKS의 노드·pod 지표는 클러스터 안의 Prometheus Agent가 모아 SSAFY EC2의 Prometheus로 remote_write한다 | 💬 제안 |
| [0033](0033-two-stage-inactive-cleanup.md) | 비활성 서비스 정리는 중지·폐기 2단계로 하고, 백업은 폐기 직전에 한 번 한다 | ✅ 채택 |
| [0034](0034-app-env-parameter-store-external-secrets.md) | 앱 환경 변수·비밀정보는 Parameter Store에 두고, 실행할 때 External Secrets로 Secret을 만들어 넣는다 | 💬 제안 |
| [0035](0035-app-database-rds-iam-versioned-clone.md) | 앱 전용 DB는 공용 RDS에 앱·버전마다 따로 두고, pod는 RDS IAM 인증으로 접속하며, 공개 승인 때 공개 DB를 복제해 마이그레이션한다 | 💬 제안 |
| [0036](0036-app-logs-via-ops-internal-api.md) | 앱 제작자용 로그 조회는 배포 플랫폼이 운영 관리 내부 API로 묻고, 비밀값을 가리고 같은 오류를 묶어 MCP로도 연다 | 💬 제안 |
| [0037](0037-entra-oidc-login.md) | Microsoft Entra 로그인은 SAML을 제거하고 OIDC를 사용한다(회사·개발용 두 테넌트 동시 지원, 개발용은 설정으로 끔) | ✅ 채택 (멘토 안내 반영) |
| [0038](0038-gsc-x-design-system.md) | 모든 프론트엔드의 UI를 GSC X 디자인 기준(x- 컴포넌트)으로 만든다 | 💬 제안 |

| [0039](0039-stop-backup-restore-delete.md) | 중단 시 앱 DB 백업·삭제, 같은 이미지로 복구, 중단 90일 뒤 최종 삭제 | 사용자 요청으로 구현·MR 검토 전 |
| [0040](0040-rules-from-git-separate-from-jenkins.md) | 개발 규칙은 Git에서 고쳐 CI가 S3에 올리고, Jenkins 검사와 완전히 나눈다 | ✅ 채택 |
| [0041](0041-shared-data-database.md) | 회사 데이터는 같은 RDS의 읽기 전용 공용 데이터 DB에 두고, 공개 승인된 앱의 공개 제한 계정에만 데이터 소스로 받은 테이블의 읽기 권한을 준다 | 💬 제안 |
| [0042](0042-unified-nsis-start-installer.md) | Windows 시작 도우미를 단일 NSIS 설치 프로그램으로 제공한다 | 💬 제안 (S15P31A406-412 로컬 구현·검증) |
| [0043](0043-athena-s3-pod-identity-session-policy.md) | Athena 테이블·오브젝트 스토리지는 공용 역할 하나에 앱별 Pod Identity 세션 정책을 넣어, 공개 승인된 앱의 공개 pod에만 준다 | 💬 제안 (S15P31A406-443, Terraform·데이터 이전 적용 2026-11-03, 기능은 릴리스 뒤 켬) |
| [0044](0044-governance-rag-plan-review-local-embedding.md) | 거버넌스 RAG는 공개 요청 때 기획서를 기능별로 보안 검사해 FAIL이면 공개 요청을 받지 않고, 임베딩은 배포 백엔드 안의 로컬 모델로 만들어 pgvector에 둔다 | 💬 제안 |
| [0045](0045-tray-host-and-pglite-local-runtime.md) | Windows 로컬 실행은 단일 Tray 본체가 관리하고 앱 개발 DB는 PGlite를 사용한다 | Tray 제안 철회, PGlite 검증 보존 (0049으로 대체) |
| [0046](0046-launcher-download-ticket-cache.md) | 설치기는 단기 티켓으로 직접 다운로드하고 검증한 불변 릴리스를 캐시한다 | 💬 제안 (S15P31A406-500 구현·격리 검증) |
| [0047](0047-app-build-lint-trivy-and-publish-review-results.md) | 확인용 배포 빌드에서 Lint·Trivy로 확실한 위반을 막고, 공개 요청 때 Trivy를 다시 돌려 거버넌스 RAG 결과와 함께 공개 요청에 남겨 승인자가 판단한다 | 💬 제안 (S15P31A406-505 설계, 0044 결정 1·2 일부 변경) |
| [0048](0048-governance-rag-openai-compatible-llm.md) | 거버넌스 RAG의 판정 LLM은 OpenAI 호환 API로 연결하고, 당분간 Ollama 클라우드 모델을 쓴다 | 💬 제안 (S15P31A406-447, 0044 결정 4의 LLM 구현) |
| [0049](0049-wsl-docker-local-runtime.md) | C# Tray를 철회하고 기존 도우미와 Docker Desktop·WSL2를 사용한다 | 사용자 요청으로 구현, MR·팀 검토 전 (S15P31A406-470) |
| [0050](0050-desktop-app-prerequisites-without-cli.md) | Windows AI 준비는 데스크톱 앱을 기준으로 확인하고 독립 CLI 설치·탐지 의존성을 제거한다 | 채택 (S15P31A406-509) |
| [0051](0051-lifecycle-safety-and-collection-health.md) | 접속 수집 정상 여부 분리와 Lifecycle 데이터 보존 | 사용자 요청으로 구현·운영 적용 전 |
| [0052](0052-template-e2e-playwright.md) | 표준 템플릿의 E2E 테스트는 Playwright로 하고, 통합 테스트용 DB 환경은 템플릿에 더하지 않는다 | 💬 제안 (팀 검토 전, 0029의 Playwright 범위 확장) |
| [0053](0053-app-image-os-security-updates-at-build.md) | 컨테이너 앱의 실행 이미지는 만들 때 OS 보안 업데이트를 넣고, x86_64 Jenkins는 QEMU로 ARM64 명령을 실행한다 | 💬 제안 (팀 검토 전, 0013의 「RUN 없음」 변경) |
| [0054](0054-static-gateway-signed-s3-read.md) | 정적 게이트웨이는 서명 프록시 사이드카와 전용 Pod Identity 역할로 정적 버킷을 읽고, 버킷은 그 역할만 읽게 한다 | 💬 제안 (팀 검토 전, S15P31A406-561, 0015의 S3 읽기 허용 변경) |
| [0055](0055-agentic-pentest-isolated-microvm.md) | 블랙박스 에이전틱 모의해킹을 격리 VM에서 약→강 모델 래더로 수행하고, 공격 트래픽을 격리망에 가두며 가드레일은 우회하지 않는다 | 사용자 요청으로 설계, 구현·팀 검토 전 (S15P31A406-565) |
| [0056](0056-dev-sample-datasets.md) | 데이터 소스마다 개발용 샘플 데이터셋을 두고, 확인용 pod는 샘플에 접속하며 로컬은 샘플을 내려받는다 | 💬 제안 (0041·0043에 확인용 샘플 추가, 0035 `dev-rw` 연결 한도 3→5) |
| [0057](0057-launcher-identity-loopback.md) | Git 작성자 연결을 설치 파일명에서 분리한다 | 사용자 요청으로 구현, MR·팀 검토 전 (S15P31A406-470) |
| [0058](0058-k6-load-testing.md) | 서버 스트레스 테스트는 k6(Docker 이미지, 버전 고정)로 하고, 결과는 Node 스크립트로 표·그래프로 정리한다 | 💬 제안 (팀 검토 전, S15P31A406-580) |
| [0059](0059-auth-decision-member-memory-cache.md) | 앱 요청 판정의 Redis 읽기를 한 번으로 묶고, 회원 조회는 pod 메모리에 1초만 둔다 | ✅ 채택 (사용자 결정, S15P31A406-598, 0016의 S15P31A406-548 결정 대체) |
| [0060](0060-oidc-login-state-jwe-cookie.md) | Entra 로그인 진행 정보는 HttpSession 대신 암호화한 쿠키(JWE)에 담고, 인증 서버를 여러 pod로 띄운다 | 💬 제안 (팀 검토 전, S15P31A406-599, 0037의 임시 HttpSession 변경) |
