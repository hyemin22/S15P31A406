# 기술 스택

굵게 표시한 항목은 **고객 요구 기술 스택**입니다. 변경하려면 고객 협의와 ADR이 필요합니다.

## 애플리케이션

| 영역 | 기술 | 용도 |
| --- | --- | --- |
| Frontend | **Vue.js 3**, **TypeScript** | 배포 포털(`deployment/frontend`), 운영 관리 화면(`ops/frontend`), 가드레일 표준 템플릿 |
| Frontend 라우팅·상태 | Vue Router, Pinia | 화면 라우팅, 전역 상태 관리 (`ops/frontend`, `deployment/frontend`) |
| UI 컴포넌트 | GSC X `x-` 컴포넌트 (직접 구현, 내부 접근성은 Reka UI) | 모든 프론트엔드의 유일한 UI 컴포넌트. 사내 디자인 기준의 태그·props를 따릅니다 ([ADR 0038](adr/0038-gsc-x-design-system.md)) |
| 스타일 | CSS 변수(`--x-*`) + 컴포넌트·화면별 CSS | 테마 Jade Green, 본문 13px, 컨트롤 28px. CSS 프레임워크는 쓰지 않습니다 |
| 아이콘 | 사내 아이콘 이름(`ICONS.md`) → Lucide(`@lucide/vue`) | `x-icon`이 이름을 Lucide 아이콘으로 바꿔 그립니다 |
| 폰트 | Pretendard (npm `pretendard`) | 유일한 폰트. 폰트 파일을 빌드 결과에 포함하고 외부 CDN을 쓰지 않습니다 |
| Frontend 빌드 | Vite | 개발 서버(`/api` 요청은 BE로 프록시), 번들링 |
| Web Server | **Nginx** | 정적 파일 서빙, Reverse Proxy. 사용자 정적 앱은 Nginx 정적 게이트웨이가 S3에서 제공합니다 ([ADR 0015](adr/0015-envoy-gateway-nginx-static-gateway.md)) |
| Backend | **Spring Boot + Kotlin** (Embedded Tomcat) | 플랫폼 API, 업무 로직. Kotlin이 기본이며 진행이 어려우면 Java도 허용(10/7 멘토링) |
| API | **RESTful API**, Swagger(springdoc) | Frontend–Backend, 외부 시스템 연계 ([API 명세](api-spec.md)) |
| Database | **PostgreSQL 16** (Amazon RDS) | 서비스 데이터 저장 ([ERD](erd.md)) |
| 데이터 접근 | Spring Data JPA (Hibernate) | 엔티티 매핑. `ddl-auto=validate`로 테이블과 엔티티가 맞는지만 검사 |
| 스키마 관리 | 공통 원본 `common/db/schema.sql` + [버전별 변경 문서](db-changes/README.md) | 빈 DB는 원본으로 만들고, 이미 있는 DB는 버전 문서의 SQL을 수동 적용합니다. 앱은 DDL을 실행하지 않고, 마이그레이션 도구는 쓰지 않습니다 ([ADR 0026](adr/0026-shared-db-schema-source-and-versioned-changes.md)) |
| Data Lake | **AWS Athena** | 사내 Data Lake 조회·연계 |
| 인증 | **Azure AD (Microsoft Entra ID) / OIDC SSO** | 사용자 인증, 권한 연계. 요구명세서 개발 환경에는 "Azure AD SSO / NETS 7.0 / 필요시 SAML"로 적혀 있습니다. 멘토의 OIDC 전환 안내를 ADR 0037에 기록했으며 로그인 후 플랫폼 JWT를 발급합니다. |
| AI 도구 연동 | MCP 서버(Spring AI MCP 서버 2.0, 배포 백엔드 `/mcp`), 브라우저 동의 OAuth 2.1(인증 서버의 Spring Authorization Server, `spring-boot-starter-security-oauth2-authorization-server`) | Codex·Claude Code에서 플랫폼 기능 호출. 현업자 API는 모두 도구로도 엽니다 ([ADR 0019](adr/0019-mcp-tools-from-rest-api.md)). 도구는 브라우저 동의로 토큰을 받고 사용자는 토큰을 다루지 않습니다 ([ADR 0020](adr/0020-mcp-oauth-browser-consent.md)) |
| LLM | AWS Bedrock (Claude API, 고객사 제공 예정) | AI 코드 검수, 거버넌스 RAG |
| 벡터 저장소 | pgvector | 거버넌스 RAG 임베딩 (문서 원본은 S3) |

## CI/CD · 인프라

| 영역 | 기술 | 용도 |
| --- | --- | --- |
| 형상관리 | **GitLab** | 소스·가드레일 저장소, 템플릿 저장소 Fork |
| CI/CD | **Jenkins** | CI: 검사·빌드·테스트·이미지 Push (SSAFY EC2). 설정은 JCasC·Job DSL로 저장소에서 관리 |
| 서버 구성 | Ansible, Docker Compose | SSAFY EC2에 Docker 설치, Jenkins 기동 ([ADR 0009](adr/0009-ssafy-ec2-ansible-docker-compose.md)) |
| 컨테이너 레지스트리 | Amazon ECR | 애플리케이션 이미지 저장 (버전 태그) |
| 오케스트레이션 | Amazon EKS, Helm | 컨테이너 실행·배포. 사용자 앱 차트는 배포 정의 저장소(`gscode-deploy-manifests`)에 둡니다 |
| 로드밸런서 | Amazon ALB | 서비스 접근, TLS 종료. 모든 요청을 Envoy Gateway로 보냅니다 |
| 인그레스 | Envoy Gateway (Gateway API) | 호스트 기반 라우팅, 앱 요청마다 인증 서버 확인(외부 인증). ingress-nginx는 2026년 3월 지원 종료로 쓰지 않습니다 ([ADR 0015](adr/0015-envoy-gateway-nginx-static-gateway.md)) |
| 스토리지 | Amazon S3 | 소스 아카이브, 빌드 산출물, 로그, 앱 DB 백업, RAG 문서 원본, 정적 앱 파일 |
| DNS / 인증서 | Route 53, ACM | `gscode.co.kr`, 와일드카드 인증서 `*.gscode.co.kr`·`*.dev.gscode.co.kr` |
| OS | Red Hat Linux | 고객사 운영 환경 |
| GitOps (CD) | Argo CD | EKS 배포. 멘토 권고(10/15)로 도입, 아키텍처 확정안(10/16) 반영. 배포 정의 저장소를 반영합니다 ([ADR 0014](adr/0014-gitops-deploy-repo-argocd.md)) |

## 품질·보안·모니터링 (오픈소스)

| 영역 | 기술 | 기준 |
| --- | --- | --- |
| Lint | ESLint (TS/Vue), ktlint (Kotlin) | 오류면 실패, 경고는 허용 |
| 정적 분석 | SonarQube | 선택 기능. 기본 Quality Gate(신규 코드 기준) |
| 취약점 검사 | Trivy (이미지·의존성) | Critical·High 1건 이상이면 실패, Medium 이하는 경고 |
| 모니터링 | Prometheus, Grafana | 리소스(CPU/RAM) 사용량, 헬스체크 (SSAFY EC2) |
| 메트릭 노출 | Spring Boot Actuator, Micrometer (Prometheus registry) | `health`, `info`, `prometheus` 엔드포인트, Kubernetes probe용 헬스체크 |
| 로그 | Loki | FE/BE 앱 오류 로그 (SSAFY EC2) |
| 활용도 분석 | PostgreSQL | 접속 기록(DAU/MAU, `app_daily_access`). 인증 서버가 기록하고 운영 관리가 조회합니다. ClickHouse는 쓰지 않기로 했습니다(10.23, S15P31A406-189) |
| 알림 | Microsoft Teams, Outlook | 배포·승인·비활성 알림 |

## 테스트

| 영역 | 기술 | 용도 |
| --- | --- | --- |
| Frontend 단위 테스트 | Vitest, @vue/test-utils (jsdom) | 컴포넌트·로직 테스트 |
| Backend 테스트 | JUnit 5 (kotlin-test-junit5), Spring Boot Test | 단위·통합 테스트 |
| Backend 통합 테스트 DB | Testcontainers (PostgreSQL) | 실제 PostgreSQL 16 컨테이너로 통합 테스트. 표준 템플릿 앱의 표준 파이프라인은 사용자 코드에 Docker를 주지 않아 건너뜁니다([ADR 0052](adr/0052-template-e2e-playwright.md)) |
| Frontend E2E 테스트 | Playwright (`@playwright/test`) | 표준 템플릿 앱의 화면 흐름 확인. PC는 설치된 Edge, 표준 파이프라인은 Playwright 이미지의 Chromium([ADR 0052](adr/0052-template-e2e-playwright.md)) |

## 개발 환경

| 항목 | 내용 |
| --- | --- |
| IDE | VS Code, IntelliJ IDEA Ultimate |
| 로컬 DB | Docker Compose (`spring-boot-docker-compose`): 백엔드 실행 시 `compose.yaml`의 PostgreSQL 16을 자동으로 띄웁니다 (개발 전용 의존성) |
| AI 코딩 도구 | Claude Code, OpenAI Codex (고객사도 두 도구를 모두 사용, 가드레일 비교·검증용) |
| 고객 개발 환경 | DA#, Red Hat Linux, Windows 11 + Chrome·Edge |

## 버전 (확정 시 기입)

운영 관리 모듈(`ops/`)을 만들면서 아래 버전으로 시작했습니다. 다른 모듈도 같은 버전을 쓰는 것을 기본으로 하며, 배포 플랫폼(`deployment/`)도 같은 버전을 씁니다.
설치 방법과 라이브러리별 잠긴 버전은 [개발 환경](../03-conventions/dev-environment.md)을 참고합니다.
표준 템플릿(`development-guardrail/templates/`)도 아래 주요 버전을 따르지만, 라이브러리의 패치 버전은 다를 수 있습니다. 버전은 보안 수정처럼 이유가 있을 때만 올립니다.

| 항목 | 버전 |
| --- | --- |
| JDK | 21 (LTS, Gradle toolchain) |
| Kotlin | 2.3.21 |
| Spring Boot | 4.1.2 (2026-11 보안 패치: 내장 Tomcat·Jackson 취약점) |
| Gradle | 9.8.1 (wrapper) |
| Node.js | 24 LTS |
| Vue | 3.5 |
| TypeScript | 6.0 |
| Vite | 8 |
| Reka UI | 2.11 |
| Pretendard | 1.3.9 |
| PostgreSQL | 16 |
| Kubernetes (EKS) | TBD |
