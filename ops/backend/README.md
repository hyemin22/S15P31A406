# 운영 관리 Backend

GSCode 운영 관리 API(서비스 모니터링, 활용도 분석, 비활성 서비스 Lifecycle 관리)의 백엔드입니다.

- JIRA: S15P31A406-23 운영 관리 프로젝트 만들기
- 스택: Kotlin 2.3, Spring Boot 4.1, Gradle Kotlin DSL, JDK 21
- 구성: Spring Web MVC, Data JPA, Validation, Actuator + Prometheus, springdoc-openapi
- 품질: ktlint (`./gradlew :ops:ktlintCheck`, `build`에 포함)
- 빌드: 저장소 루트의 Gradle 멀티 프로젝트입니다. 명령은 저장소 루트에서 `:ops:` 접두어로 실행합니다([ADR 0008](../../docs/wiki/02-architecture/adr/0008-backend-multi-project-shared-jwt.md)).
- 테스트: JUnit 5, Testcontainers(PostgreSQL 16)

## 요구 환경

- JDK: 로컬에 JDK 21이 없으면 Gradle이 자동으로 내려받습니다 (foojay toolchain resolver).
- Docker: 로컬 DB와 통합 테스트에 필요합니다. Docker가 없으면 통합 테스트는 건너뜁니다.

## 실행

처음 한 번 `.env.example`을 `.env`로 복사하고 `POSTGRES_PASSWORD`를 채웁니다. `.env`는 커밋하지 않습니다.

```sh
./gradlew :ops:bootRun       # 저장소 루트에서. compose.yaml의 PostgreSQL 16을 자동으로 띄운 뒤 앱 실행
```

IntelliJ에서는 상단 실행 설정 목록에서 **ops-backend**를 골라 실행합니다(저장소의 `.run/ops-backend.run.xml`).
`main` 옆 아이콘으로 자동 생성된 실행 설정은 작업 폴더가 저장소 루트라서 `No Docker Compose file found` 오류가 납니다.
그 설정을 쓰려면 실행 설정의 **작업 디렉터리**를 `$MODULE_WORKING_DIR$`(= `ops/backend`)로 바꿉니다.

- 테이블은 앱이 시작할 때 `src/main/resources/schema.sql`로 자동으로 만들어집니다(Flyway 미사용). 자세한 규칙은 [코드 컨벤션 §10](docs/conventions/code.md#10-db-스키마)을 봅니다.
- DB 컨테이너(`gscode-ops-postgres`)는 앱을 꺼도 남아 있고, 데이터는 볼륨에 유지됩니다.
- DataGrip 등에서는 `localhost:5432`, DB `gscode_ops`, 사용자 `gscode`, 비밀번호는 `.env` 값으로 접속합니다.
- DB를 완전히 지우려면 `docker compose down -v`를 실행합니다.
- 외부 DB(RDS 등)에 붙을 때는 `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`를 지정하고 `spring.docker.compose.enabled=false`로 실행합니다.

기본 포트는 `8080`입니다. 바꾸려면 `SERVER_PORT` 환경 변수를 지정합니다.
환경 변수 키는 [`.env.example`](.env.example)에 있습니다.

| 주소 | 내용 |
| --- | --- |
| `/actuator/health` | 헬스체크 (liveness, readiness 그룹 포함) |
| `/actuator/prometheus` | Prometheus 메트릭 |
| `/swagger-ui.html` | Swagger UI. Authorize에 플랫폼 액세스 JWT를 넣으면 Bearer 헤더를 붙여 호출합니다 |
| `/v3/api-docs` | OpenAPI 문서 |

## 인증

인증 서버가 발급한 플랫폼 JWT 검증을 연결해 두었습니다(공통 모듈 `common/auth-token`). Spring Security는 모든 요청을 통과시키고, 역할은 API마다 서비스에서 회원 테이블 값으로 확인합니다(`CurrentMemberService.requireRole`, 권한은 API 명세서 목록의 권한 칸).

- `AUTH_JWT_PUBLIC_KEY_LOCATION`(그리고 `AUTH_JWT_ISSUER`, `AUTH_JWT_AUDIENCE`)을 설정하면 `Authorization: Bearer` 토큰을 검증합니다. 유효하면 사용자 정보를 SecurityContext에 두고(`PlatformPrincipal.from(jwt)`로 회원 ID·역할을 읽음), 잘못된 토큰은 401로 막습니다.
- 설정하지 않으면 토큰을 검증하지 않는 **로컬 모드**입니다. 요청한 회원은 `X-Member-Id` 헤더 값으로 정합니다. 로컬 모드는 `OPS_LOCAL_AUTH=true`로 명시해야 켜지고, 명시하지 않으면 기동하지 않습니다(배포 환경에서 공개키 설정이 빠졌을 때 누구나 관리자로 행세하지 못하게). `./gradlew :ops:bootRun`은 로컬 개발용이라 기본으로 켜고, IntelliJ로 `OpsApplication`을 실행할 때는 실행 설정의 환경 변수에 넣습니다. 키 설명은 `.env.example`에 있습니다.

## 알림 확인 (로컬)

알림 발송 모듈(기능 명세서 9.4.1)과 알림 API(NOTI-01~04)를 로컬에서 확인하는 방법입니다.

1. 앱을 한 번 실행해 테이블을 만든 뒤, [`db/local-seed.sql`](db/local-seed.sql)을 DataGrip 등에서 실행합니다. 빈 DB면 관리자가 `member_id` 1입니다.
2. Teams까지 확인하려면 Teams 채널의 **워크플로 → "웹훅 요청을 받으면 채널에 게시"**로 webhook URL을 만들고, IntelliJ 실행 설정의 환경 변수에 `TEAMS_WEBHOOK_URL`로 넣습니다.
   - 저장소의 `.run/ops-backend.run.xml`은 커밋되는 파일입니다. URL은 비밀값이라 이 설정에 저장하지 말고, 실행 설정을 복사해 "Store as project file"을 끈 설정에 넣거나 OS 사용자 환경 변수로 둡니다.
   - 넣지 않으면 Teams는 건너뛰고 플랫폼 알림만 남습니다(테스트 결과에 "설정 안 됨").
3. Outlook까지 확인하려면 Power Automate에서 메일 흐름을 만들고, 그 webhook URL을 Teams와 같은 방식으로 `OUTLOOK_WEBHOOK_URL`에 넣습니다.
   - 흐름: 트리거 **"Teams 웹후크 요청이 수신된 경우"** → 작업 **"메일 보내기(V2)"**(Office 365 Outlook). 저장하면 트리거에 URL이 나옵니다.
   - 트리거의 "누가 흐름을 트리거할 수 있나요?"는 **모든 사용자**로 둡니다. "내 테넌트의 모든 사용자"면 OAuth 토큰이 필요해 `DirectApiAuthorizationRequired`로 거절됩니다. 설정을 바꾸면 URL도 바뀌므로 다시 복사합니다.
   - 메일 칸은 **식(fx)**으로 채웁니다. 받는 사람 `triggerBody()?['to']`, 제목 `triggerBody()?['subject']`, 본문 `triggerBody()?['body']`(편집기를 `</>`로 바꾼 뒤). 칸에 직접 타이핑하면 글자로 들어가므로, 작업의 "코드 보기"에서 값이 `@`로 시작하는지 확인합니다.
   - 운영 관리는 `{"to": "a@example.com;b@example.com", "subject": "[종류] 앱", "body": "<p>…</p>"}`를 보내고, 메일은 흐름의 Outlook 연결 계정이 보냅니다.
   - 테스트 알림은 요청한 관리자의 `member.email`로 갑니다. 로컬 시드 관리자는 `ops-admin@example.com`이므로 받아 볼 주소로 바꿔 둡니다.
4. 프론트엔드 `.env`에 `OPS_DEV_MEMBER_ID=1`을 넣고 `npm run dev`로 띄운 뒤, 헤더의 알림 버튼 → 맨 아래 "알림 채널 확인"의 **전체 알림 보내기**를 누릅니다(채널마다 "…만 보내기"로 따로 보낼 수도 있습니다). 채널별 결과가 보이고, 헤더 배지와 알림 목록에 테스트 알림이 생깁니다.

API만 확인하려면 Swagger(`/swagger-ui.html`)에서 `X-Member-Id: 1` 헤더를 붙여 `POST /api/v1/admin/notifications/test`를 부릅니다.

## 빌드·검사

```sh
./gradlew :ops:build          # 컴파일 + ktlintCheck + 테스트
./gradlew :ops:ktlintFormat   # Kotlin 포맷 자동 수정
```

## 회사 네트워크에서 다운로드가 막힐 때

TLS 검사 프록시가 있는 PC에서는 Java가 프록시 인증서를 신뢰하지 않아 Gradle 다운로드가
`PKIX path building failed`로 실패할 수 있습니다. Windows 인증서 저장소를 쓰게 하면 해결됩니다.

```sh
export JAVA_TOOL_OPTIONS="-Djavax.net.ssl.trustStoreType=Windows-ROOT"
```

## 디렉터리

| 문서 | 내용 |
| --- | --- |
| [아키텍처 개요](docs/architecture/overview.md) | 패키지 구조, 계층 책임, 의존성 원칙 |
| [코드 컨벤션](docs/conventions/code.md) | Kotlin·DTO·JPA·로깅·테스트·KDoc 규칙 |
| [API 규칙](docs/conventions/api.md) | 경로, 상태 코드, 접근 권한 표기 |
| [환경 변수 규칙](docs/conventions/environment.md) | 설정값 위치 기준, `.env`·`application.properties` 역할 |
| [문서 작성 규칙](docs/conventions/documentation.md) | 어떤 내용을 어느 문서에 쓰는지 |
| [ERD](docs/erd.md) | 다이어그램과 DDL (PostgreSQL 16) |
| [ADR](docs/adr/) | 백엔드 전용 기술 결정 |

```text
src/main/kotlin/kr/co/gscode/management/
├── OpsApplication.kt
├── global/config/       # 공통 설정 (OpenAPI 등)
└── <domain>/            # controller, service, repository, domain, dto
src/main/resources/
├── application.properties
└── schema.sql           # 테이블 DDL (앱 시작 시 실행, ADR-0001)
```

공통 응답·예외 처리·로깅은 S15P31A406-24에서 추가합니다.
