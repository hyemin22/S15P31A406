# 기술 스택

굵게 표시한 항목은 **고객 요구 기술 스택**입니다. 변경하려면 고객 협의와 ADR이 필요합니다.

## 애플리케이션

| 영역 | 기술 | 용도 |
| --- | --- | --- |
| Frontend | **Vue.js 3**, **TypeScript** | 배포 포털·운영 관리자 화면 |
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

## 버전 (확정 시 기입)

운영 관리 모듈(`ops/`)을 만들면서 아래 버전으로 시작했습니다. 다른 모듈도 같은 버전을 쓰는 것을 기본으로 합니다.
설치 방법과 라이브러리별 잠긴 버전은 [개발 환경](../03-conventions/dev-environment.md)을 참고합니다.

| 항목 | 버전 |
| --- | --- |
| JDK | 21 (LTS, Gradle toolchain) |
| Kotlin | 2.3.21 |
| Spring Boot | 4.1.1 |
| Gradle | 9.8.1 (wrapper) |
| Node.js | 24 LTS |
| Vue | 3.5 |
| TypeScript | 6.0 |
| Vite | 8 |
| PostgreSQL | 16 |
| Kubernetes (EKS) | TBD |
