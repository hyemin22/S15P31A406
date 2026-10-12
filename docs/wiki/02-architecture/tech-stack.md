# 기술 스택

굵게 표시한 항목은 **고객 요구 기술 스택**입니다. 변경하려면 고객 협의와 ADR이 필요합니다.

## 애플리케이션

| 영역 | 기술 | 용도 |
| --- | --- | --- |
| Frontend | **Vue.js 3**, **TypeScript** | 배포 포털·운영 관리자 화면 |
| Web Server | **Nginx** | 정적 파일 서빙, Reverse Proxy |
| Backend | **Spring Boot + Kotlin** | 플랫폼 API, 업무 로직 |
| API | **RESTful API**, Swagger(springdoc) | Frontend–Backend, 외부 시스템 연계 |
| Database | **PostgreSQL 16** (Amazon RDS) | 서비스 데이터 저장 |
| Data Lake | **AWS Athena** | 사내 Data Lake 조회·연계 |
| 인증 | **Azure AD (Microsoft Entra ID) / SAML SSO** | 사용자 인증, 권한 연계 |

## CI/CD · 인프라

| 영역 | 기술 | 용도 |
| --- | --- | --- |
| 형상관리 | **GitLab** | 소스·가드레일 저장소 |
| 라이브러리 저장소 | **Nexus** | 의존성·아티팩트 관리 |
| CI/CD | **Jenkins** | 검사·빌드·테스트·배포 자동화 |
| 컨테이너 레지스트리 | Amazon ECR | 애플리케이션 이미지 저장 |
| 오케스트레이션 | Amazon EKS, Helm | 컨테이너 실행·배포 |
| 로드밸런서 | Amazon ALB | 서비스 접근, 호스트 기반 라우팅 |
| 스토리지 | Amazon S3 | 소스 아카이브, 빌드 산출물, 로그 |
| DNS / 인증서 | Route 53, ACM | `gscode.kr`, HTTPS |
| OS | Red Hat Linux | 고객사 운영 환경 |
| GitOps (선택) | Argo CD | 필요한 경우 도입 |

## 품질·보안·모니터링 (오픈소스)

| 영역 | 기술 |
| --- | --- |
| Lint | ESLint (TS/Vue), ktlint (Kotlin) |
| 정적 분석 | SonarQube |
| 취약점 검사 | Trivy (이미지·의존성) |
| 모니터링 | Prometheus, Grafana |
| 알림 | Microsoft Teams, Outlook |

## 개발 환경

| 항목 | 내용 |
| --- | --- |
| IDE | VS Code, IntelliJ IDEA Ultimate |
| AI 코딩 도구 | Claude Code, OpenAI Codex (가드레일 비교·검증용) |
| 고객 개발 환경 | GSC 표준 Framework, DA#, Red Hat Linux, Windows 11 + Chrome·Edge |

## 버전 (확정 시 기입)

| 항목 | 버전 |
| --- | --- |
| JDK | TBD |
| Kotlin | TBD |
| Spring Boot | TBD |
| Node.js | TBD |
| Vue | 3.x |
| PostgreSQL | 16 |
| Kubernetes (EKS) | TBD |
