# 기술 스택

굵게 표시한 항목은 **고객 요구 기술 스택**입니다. 변경하려면 고객 협의와 ADR이 필요합니다.

## 애플리케이션

| 영역 | 기술 | 용도 |
| --- | --- | --- |
| Frontend | **Vue.js 3**, **TypeScript** | 배포 포털·운영 관리자 화면 |
| UI 컴포넌트 | shadcn-vue (Reka UI + Tailwind CSS v4) | 공통 UI 컴포넌트, 테마 ([ADR 0004](adr/0004-shadcn-vue-ui.md)) |
| Web Server | **Nginx** | 정적 파일 서빙, Reverse Proxy |
| Backend | **Spring Boot + Kotlin** (Embedded Tomcat) | 플랫폼 API, 업무 로직. Kotlin이 기본이며 진행이 어려우면 Java도 허용(10/7 멘토링) |
| API | **RESTful API**, Swagger(springdoc) | Frontend–Backend, 외부 시스템 연계 ([API 명세](api-spec.md)) |
| 실시간 갱신 | SSE | 파이프라인 진행 상황 스트림(DEP-07) |
| Database | **PostgreSQL 16** (Amazon RDS) | 서비스 데이터 저장 ([ERD](erd.md)) |
| Data Lake | **AWS Athena** | 사내 Data Lake 조회·연계 |
| 인증 | **Azure AD (Microsoft Entra ID) / SAML SSO** | 사용자 인증, 권한 연계. 요구명세서 개발 환경에는 "Azure AD SSO / NETS 7.0 / 필요시 SAML"로 적혀 있습니다. 로그인 후 플랫폼 JWT를 발급합니다. |
| AI 도구 연동 | MCP 서버, 개인 액세스 토큰 | Codex·Claude Code에서 플랫폼 기능 호출 |
| LLM | AWS Bedrock (Claude API, 고객사 제공 예정) | AI 코드 검수, 거버넌스 RAG |
| 벡터 저장소 | pgvector | 거버넌스 RAG 임베딩 (문서 원본은 S3) |

## CI/CD · 인프라

| 영역 | 기술 | 용도 |
| --- | --- | --- |
| 형상관리 | **GitLab** | 소스·가드레일 저장소, 템플릿 저장소 Fork |
| 라이브러리 저장소 | **Nexus** | 의존성(라이브러리) 관리 |
| CI/CD | **Jenkins** | CI: 검사·빌드·테스트·이미지 Push (SSAFY EC2) |
| 컨테이너 레지스트리 | Amazon ECR | 애플리케이션 이미지 저장 (버전 태그) |
| 오케스트레이션 | Amazon EKS, Helm | 컨테이너 실행·배포 |
| 로드밸런서 | Amazon ALB | 서비스 접근, 호스트 기반 라우팅 |
| 스토리지 | Amazon S3 | 소스 아카이브, 빌드 산출물, 로그, 앱 DB 백업, RAG 문서 원본 |
| DNS / 인증서 | Route 53, ACM | `gscode.kr`, 와일드카드 인증서 `*.gscode.kr` |
| OS | Red Hat Linux | 고객사 운영 환경 |
| GitOps (CD) | Argo CD | EKS 배포. 멘토 권고(10/15)로 도입, 아키텍처 확정안(10/16) 반영 |

## 품질·보안·모니터링 (오픈소스)

| 영역 | 기술 | 기준 |
| --- | --- | --- |
| Lint | ESLint (TS/Vue), ktlint (Kotlin) | 오류면 실패, 경고는 허용 |
| 정적 분석 | SonarQube | 선택 기능. 기본 Quality Gate(신규 코드 기준) |
| 취약점 검사 | Trivy (이미지·의존성) | Critical·High 1건 이상이면 실패, Medium 이하는 경고 |
| 모니터링 | Prometheus, Grafana | 리소스(CPU/RAM) 사용량, 헬스체크 (SSAFY EC2) |
| 로그 | Loki | FE/BE 앱 오류 로그 (SSAFY EC2) |
| 활용도 분석 | ClickHouse | 활성도(DAU/MAU) 집계용 방문 데이터 (SSAFY EC2). 고객 요구 스택 밖이라 ADR 필요 |
| 알림 | Microsoft Teams, Outlook | 배포·승인·비활성 알림 |

## 개발 환경

| 항목 | 내용 |
| --- | --- |
| IDE | VS Code, IntelliJ IDEA Ultimate |
| AI 코딩 도구 | Claude Code, OpenAI Codex (고객사도 두 도구를 모두 사용, 가드레일 비교·검증용) |
| 고객 개발 환경 | DA#, Red Hat Linux, Windows 11 + Chrome·Edge |

## 개발 표준 사양 (배포 플랫폼)

배포 플랫폼(`deployment/`) 프로젝트의 표준 버전입니다. 버전을 올리거나 바꾸면 이 표를 같은 MR에서 갱신합니다.

- 그룹 `kr.co.gscode`, 아티팩트 `deployment`, 기본 패키지 `kr.co.gscode.deployment`
- 실행 방법은 [`deployment/README.md`](../../../deployment/README.md)를 참고합니다.

### 공통 실행 환경

| 항목 | 버전 | 비고 |
| --- | --- | --- |
| JDK | 21 (LTS) | 없으면 Gradle이 자동 설치 (foojay toolchain) |
| Node.js / npm | 24 LTS / 11.x | `deployment/frontend/.nvmrc` = 24 |
| Docker | Docker Desktop | 로컬 DB와 통합 테스트(Testcontainers)에 필요 |
| DB | PostgreSQL 16 (`postgres:16-alpine`) | 로컬은 Docker Compose, `localhost:5432` |

### Backend (`deployment/backend`) — 포트 8080

| 구분 | 기술 | 버전 |
| --- | --- | --- |
| 언어 | Kotlin | 2.3.21 |
| 프레임워크 | Spring Boot | 4.1.1 (Spring Framework 7.0.9) |
| 빌드 | Gradle (Kotlin DSL, wrapper) | 9.8.1 |
| 웹 | Spring Web MVC + Tomcat | Tomcat 11.0.24 |
| DB 접근 | Spring Data JPA + Hibernate | Hibernate 7.4.5 |
| 커넥션 풀 / 드라이버 | HikariCP / PostgreSQL JDBC | 7.0.2 / 42.7.13 |
| JSON | Jackson (Kotlin 모듈) | 3.1.5 |
| 검증 | Bean Validation (Hibernate Validator) | 9.1.3 |
| API 문서 | springdoc-openapi (Swagger UI) | 3.1.1 |
| 모니터링 | Actuator + Micrometer Prometheus | 1.17.1 |
| 로컬 DB 자동 기동 | spring-boot-docker-compose (개발 전용) | 4.1.1 |
| Lint/포맷 | ktlint (Gradle 플러그인 14.2.0) | 1.5.0 |
| 테스트 | JUnit / Testcontainers | 6.0.3 / 2.0.5 |

- 마이그레이션 도구(Flyway)는 팀 합의로 사용하지 않습니다. 테이블 관리 방식은 결정 예정입니다(현재 `ddl-auto: none`).
- 주소: `/swagger-ui.html`, `/actuator/health`, `/actuator/prometheus`

### Frontend (`deployment/frontend`) — 포트 5173

| 구분 | 기술 | 버전 |
| --- | --- | --- |
| 프레임워크 | Vue | 3.5.44 |
| 언어 | TypeScript | 6.0.3 |
| 빌드/개발 서버 | Vite (+ @vitejs/plugin-vue) | 8.3.4 (6.0.10) |
| 라우터 | Vue Router | 5.4.0 |
| 상태 관리 | Pinia | 4.1.0 |
| UI 컴포넌트 | shadcn-vue (CLI) + Reka UI | 2.8.2 + 2.11.0 |
| 스타일 | Tailwind CSS (+ @tailwindcss/vite) | 4.3.3 |
| 아이콘 / 폰트 | @lucide/vue / Geist (@fontsource-variable/geist) | 1.58.0 / 5.3.0 |
| 타입 체크 | vue-tsc | 3.3.13 |
| Lint | ESLint + Oxlint | 10.12.0 + 1.82.0 |
| 포맷 | Prettier | 3.9.6 |
| 테스트 | Vitest + @vue/test-utils (jsdom) | 4.1.11 + 2.5.1 |

- 의존성 설치는 반드시 `npm ci`를 씁니다(`npm install` 아님). 의존성을 바꿀 때만 `npm install`로 `package-lock.json`을 갱신합니다.
- 개발 서버의 `/api` 요청은 백엔드(`localhost:8080`)로 프록시합니다.
- UI 컴포넌트는 shadcn-vue로 추가합니다(`npx shadcn-vue@2.8.2 add <component>`). 설정은 `components.json`, 테마 변수는 `src/assets/main.css`에 있습니다([ADR 0004](adr/0004-shadcn-vue-ui.md)).

### 인프라

| 항목 | 버전 |
| --- | --- |
| PostgreSQL (RDS) | 16 |
| Kubernetes (EKS) | TBD |
