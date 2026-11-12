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

- 테이블은 DB 컨테이너를 처음 만들 때 공통 스키마 원본 [`common/db/schema.sql`](../../common/db/schema.sql)로 만들어집니다(Flyway 미사용, 앱은 DDL을 실행하지 않음). 원본이 바뀌면 [DB 변경 이력](../../docs/wiki/02-architecture/db-changes/README.md)의 up SQL을 적용하거나 `docker compose down -v`로 DB를 다시 만듭니다. 자세한 규칙은 [코드 컨벤션 §10](docs/conventions/code.md#10-db-스키마)을 봅니다.
- DB 컨테이너(`gscode-ops-postgres`)는 앱을 꺼도 남아 있고, 데이터는 볼륨에 유지됩니다.
- DataGrip 등에서는 `localhost:5432`, DB `gscode_ops`, 사용자 `gscode`, 비밀번호는 `.env` 값으로 접속합니다.
- DB를 완전히 지우려면 `docker compose down -v`를 실행합니다.
- 외부 DB(RDS 등)에 붙을 때는 `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`를 지정하고 `spring.docker.compose.enabled=false`로 실행합니다.

기본 포트는 `8080`입니다. 바꾸려면 `SERVER_PORT` 환경 변수를 지정합니다.
환경 변수 키는 [`.env.example`](.env.example)에 있습니다.

| 주소 | 내용 |
| --- | --- |
| `/actuator/health` | 헬스체크 (liveness, readiness 그룹 포함) |
| `/swagger-ui.html` | Swagger UI(bootRun에서만 켜짐). Authorize에 플랫폼 액세스 JWT를 넣으면 Bearer 헤더를 붙여 호출합니다 |
| `/v3/api-docs` | OpenAPI 문서(bootRun에서만 켜짐) |

API 문서(`/swagger-ui.html`, `/v3/api-docs`)는 기본으로 꺼져 있고, `./gradlew :ops:bootRun`으로 띄울 때만 빌드 스크립트가 `SPRINGDOC_APIDOCS_ENABLED=true`, `SPRINGDOC_SWAGGERUI_ENABLED=true`를 넣어 켭니다(S15P31A406-573). 이미지(`java -jar`)로 띄운 서버는 환경 변수로 켜지 않는 한 404입니다. 운영(EKS) 차트도 같은 환경 변수를 `false`로 한 번 더 넣습니다. API 문서는 bootRun으로 띄운 서버의 `/swagger-ui.html`(로컬 통합 테스트에서는 http://localhost:18081/swagger-ui.html)에서 봅니다.

## 인증

인증 서버가 발급한 플랫폼 JWT 검증을 연결해 두었습니다(공통 모듈 `common/auth-token`). Spring Security는 로그인 여부(와 관리자 API의 토큰 역할)만 확인하고, 역할은 API마다 서비스에서 회원 테이블 값으로 확인합니다(`CurrentMemberService.requireRole`, 권한은 API 명세서 목록의 권한 칸).

- `AUTH_JWT_PUBLIC_KEY_LOCATION`(그리고 `AUTH_JWT_ISSUER`, `AUTH_JWT_AUDIENCE`)을 설정하면 `Authorization: Bearer` 토큰을 검증합니다. 유효하면 사용자 정보를 SecurityContext에 두고(`PlatformPrincipal.from(jwt)`로 회원 ID·역할을 읽음), 잘못된 토큰은 401로 막습니다. `/api` 아래 API는 토큰이 없어도 요청 파라미터를 읽기 전에 401로 막고(S15P31A406-576), `/api/v1/admin` 아래는 토큰 역할이 관리자여야 합니다. `/api` 밖(헬스체크·API 문서)은 보안 설정에서 막지 않습니다.
- 설정하지 않으면 토큰을 검증하지 않는 **로컬 모드**입니다. 요청한 회원은 `X-Member-Id` 헤더 값으로 정합니다. 로컬 모드는 `OPS_LOCAL_AUTH=true`로 명시해야 켜지고, 명시하지 않으면 기동하지 않습니다(배포 환경에서 공개키 설정이 빠졌을 때 누구나 관리자로 행세하지 못하게). `./gradlew :ops:bootRun`은 로컬 개발용이라 기본으로 켜고, IntelliJ로 `OpsApplication`을 실행할 때는 실행 설정의 환경 변수에 넣습니다. 키 설명은 `.env.example`에 있습니다.

## 알림 확인 (로컬)

알림 발송 모듈(기능 명세서 9.4.1)과 알림 API(NOTI-01~05)를 로컬에서 확인하는 방법입니다. Teams·Outlook 발송 코드는 배포 플랫폼과 함께 쓰는 공통 모듈 [`common/notification-webhook`](../../common/notification-webhook/README.md)에 있습니다.

1. 앱을 한 번 실행해 DB 컨테이너(테이블 포함)를 만든 뒤, [`db/local-seed.sql`](db/local-seed.sql)을 DataGrip 등에서 실행합니다. 빈 DB면 관리자가 `member_id` 1입니다.
2. Teams까지 확인하려면 Teams 채널의 **워크플로 → "웹훅 요청을 받으면 채널에 게시"**로 webhook URL을 만들고, IntelliJ 실행 설정의 환경 변수에 `TEAMS_WEBHOOK_URL`로 넣습니다.
   - 저장소의 `.run/ops-backend.run.xml`은 커밋되는 파일입니다. URL은 비밀값이라 이 설정에 저장하지 말고, 실행 설정을 복사해 "Store as project file"을 끈 설정에 넣거나 OS 사용자 환경 변수로 둡니다.
   - 넣지 않으면 Teams는 건너뛰고 플랫폼 알림만 남습니다(테스트 결과에 "설정 안 됨").
3. Outlook까지 확인하려면 Power Automate에서 메일 흐름을 만들고, 그 webhook URL을 Teams와 같은 방식으로 `OUTLOOK_WEBHOOK_URL`에 넣습니다.
   - 흐름: 트리거 **"Teams 웹후크 요청이 수신된 경우"** → 작업 **"메일 보내기(V2)"**(Office 365 Outlook). 저장하면 트리거에 URL이 나옵니다.
   - 트리거의 "누가 흐름을 트리거할 수 있나요?"는 **모든 사용자**로 둡니다. "내 테넌트의 모든 사용자"면 OAuth 토큰이 필요해 `DirectApiAuthorizationRequired`로 거절됩니다. 설정을 바꾸면 URL도 바뀌므로 다시 복사합니다.
   - 메일 칸은 **식(fx)**으로 채웁니다. 받는 사람 `triggerBody()?['to']`, 제목 `triggerBody()?['subject']`, 본문 `triggerBody()?['body']`(편집기를 `</>`로 바꾼 뒤). 칸에 직접 타이핑하면 글자로 들어가므로, 작업의 "코드 보기"에서 값이 `@`로 시작하는지 확인합니다.
   - 운영 관리는 `{"to": "a@example.com;b@example.com", "subject": "[종류] 앱", "body": "<p>…</p>"}`를 보내고, 메일은 흐름의 Outlook 연결 계정이 보냅니다.
   - 테스트 알림은 요청한 관리자의 `member.email`로 갑니다. 로컬 시드 관리자는 `ops-admin@example.com`이므로 받아 볼 주소로 바꿔 둡니다.
4. 프론트엔드 `.env`에 `OPS_DEV_MEMBER_ID=1`을 넣고 `npm run dev`로 띄운 뒤, 왼쪽 메뉴의 「알림 보내기」에서 받는 사람 · 채널 · 제목 · 내용을 넣고 보냅니다(NOTI-05). 화면 위쪽에 채널별 결과가 보이고, 플랫폼 알림을 골랐으면 헤더 배지 수가 늘어납니다. 내 알림 목록은 배포 포털 `/notifications`에서 봅니다. Teams · Outlook은 커밋 뒤 비동기로 보내므로 실제 성공 여부는 백엔드 로그에서 확인합니다.

Teams · Outlook 연동을 결과와 함께 바로 확인하려면 Swagger(`/swagger-ui.html`)에서 `X-Member-Id: 1` 헤더를 붙여 테스트 알림 `POST /api/v1/admin/notifications/test`(NOTI-04, 재시도 없이 동기로 한 번)를 부릅니다. 운영 관리의 테스트 알림 화면은 없앴습니다.

## 공용 PostgreSQL 백업 (#126)

`OPS_BACKUP_MODE=shared-db`이면 중지 절차가 실제 `SharedDatabaseAppBackup`을 사용합니다. 기본 `fake`는 기존 로컬 동작을 유지합니다. 플랫폼 API·스키마 변경은 없습니다.

- 대상은 앱의 `app_data_source`에 연결된 `SHARED_RDBMS` 중 `PRIVATE_APP_TABLE` 권한이 있는 데이터 소스입니다. `granted_at`이 비어 있어도 재실행 때 조회합니다.
- `data_source.key`는 `table` 또는 `schema.table`로 받습니다. 스키마를 생략하면 `public`입니다. 식별자는 영문자·밑줄로 시작하는 영문자·숫자·밑줄·`$`(각 63자 이하)만 허용합니다. 따옴표·공백·와일드카드·패턴은 실패 처리합니다. 실제 제공 데이터의 명명 규약은 배포 전에 확인해야 합니다.
- PostgreSQL 16의 `pg_dump --format=custom --table-and-children`으로 명시한 테이블과 자식·파티션만 덤프합니다. 다른 공유 데이터 소스는 포함하지 않습니다. `--strict-names`로 없는 대상은 실패하며, 전체 DB 백업으로 대체하지 않습니다.
- 사전 점검은 대상의 스키마 덤프·검증과 S3 임시 객체 쓰기입니다. 임시 객체(`backup/.checks/`)는 지우지 않고 버킷 수명 주기가 하루 뒤 지웁니다. 본 백업은 파일 크기와 `pg_restore --list`를 확인한 후에만 S3로 전송하고, 저장된 크기도 확인합니다. 도구 실행은 기본 5분 제한이며, 실패해도 임시 덤프를 삭제합니다.
- 파일 키의 시각은 폐기 **시작 기록의 KST 시각**입니다. S3 객체의 `started-event-id` 메타데이터와 조건부 쓰기(`If-None-Match: *`)로 같은 작업의 재실행은 기존 백업을 사용합니다. 같은 초에 시작한 다른 작업과 키가 충돌하면 기존 백업을 덮어쓰지 않고 실패합니다. 객체 조회의 권한·통신 오류도 백업 없음으로 취급하지 않습니다.
- 폐기 절차가 데이터를 지우기 직전에 백업합니다(ADR 0033). 자원 제거·데이터 삭제가 실패해 다시 폐기할 때는 이번 중지 뒤 앞선 시도의 백업(`DISPOSE_FAILED.backup_key`)을 다시 씁니다. 태그는 달지 않고, 삭제는 테라폼의 버킷 수명 주기(`backup/` 만든 날부터 90일)가 합니다.
- `POD_DB`는 배포 플랫폼의 앱 백업 실행 API가 필요하므로 실제 모드에서는 명시적으로 실패합니다. 공용 DB 테이블 삭제는 아래의 별도 모드로 선택합니다.

실행 환경에 PostgreSQL 16 클라이언트 도구를 설치하고 `OPS_BACKUP_DB_*`, `OPS_BACKUP_S3_BUCKET`을 넣습니다. 도구가 PATH에 없으면 `OPS_BACKUP_PG_DUMP`, `OPS_BACKUP_PG_RESTORE`에 절대 경로를 지정합니다. DB 비밀번호는 명령줄에 넣지 않고 자식 프로세스의 `PGPASSWORD`로만 전달합니다. 환경 변수의 전체 설명은 [`.env.example`](.env.example)에 있습니다.

AWS에서는 `OPS_BACKUP_KMS_KEY_ID`를 넣으면 SSE-KMS, 비우면 SSE-S3를 요청합니다(운영 버킷 기본 암호화와 같음). AWS SDK는 배포 플랫폼과 같은 버전(`2.57.1`)을 사용하고 기본 자격 증명 체인(Pod Identity·환경변수·프로필)으로 인증합니다. 로컬 SeaweedFS 등은 `OPS_BACKUP_S3_ENDPOINT`를 지정해 경로 방식으로 접근하며 KMS 키를 생략할 수 있습니다. 운영 버킷의 수명 주기는 `infra/terraform/platform/s3.tf`에 있고, 운영 관리 역할에는 백업 삭제 권한을 주지 않습니다. 운영 EKS에서는 플랫폼 차트가 실제 모드와 `OPS_BACKUP_*` 값(같은 RDS, 앱 전용 계정 `gscode_app`, 운영 관리 버킷)을 넣습니다(S15P31A406-329, [운영 인프라 매뉴얼 10-3](../../docs/wiki/03-conventions/aws-infra-setup.md)).

### 백업 복구 (S15P31A406-373)

비활성 앱의 백업 복구(LC-04, 기능 명세 9.3.12)는 마지막 `DISPOSED` 기록의 백업 키로 S3 객체를 임시 파일에 받아, `pg_restore --clean --if-exists --no-owner --no-acl --single-transaction --exit-on-error`로 되살립니다. 덤프와 같은 `OPS_BACKUP_DB_*` 계정으로 접속하므로 되살린 테이블은 그 계정이 소유합니다. 한 트랜잭션이라 실패하면 아무것도 바뀌지 않고, 같은 백업으로 다시 실행해도 결과가 같습니다. 사전 점검은 S3 객체가 있는지(`HeadObject`)와 대상 테이블을 다른 앱이 쓰지 않는지를 봅니다. 운영 관리 역할에는 `backup/` 읽기(`s3:GetObject`)가 이미 있습니다. 기본 `fake` 모드는 로그만 남깁니다.

### 공용 DB 앱 전용 테이블 삭제

`OPS_SHARED_TABLES_MODE=jdbc`를 명시하면 폐기의 `DELETE_DATA` 단계에서 `JdbcSharedAppTables`가 실제 테이블을 삭제합니다. 기본 `fake`는 로그만 남깁니다. 백업 모드(`OPS_BACKUP_MODE`)와 독립적이므로 백업만 실제 모드로 바꿔도 삭제가 활성화되지는 않습니다. 삭제 대상 DB·계정·SSL 설정은 `OPS_BACKUP_DB_*`를 사용하며, 플랫폼 메타데이터용 DataSource와 별도 JDBC 연결을 엽니다. 비밀번호는 URL에 포함하지 않습니다.

- 대상은 백업과 같은 앱 전용 데이터 소스입니다. 이미 없는 테이블과 대상이 없는 앱은 성공하며 메타데이터 행은 지우지 않습니다.
- 삭제 대상에 배타 잠금을 잡고 자식·파티션을 조회합니다. 대상이나 그 자식이 다른 앱의 공용 DB 데이터 소스로 등록돼 있으면, 권한 종류·`granted_at`·데이터 소스 ID가 달라도 전체 삭제를 거절합니다. `public.table`과 `table`은 같은 테이블로 비교합니다.
- 모든 대상은 한 트랜잭션의 `DROP TABLE IF EXISTS … RESTRICT` 한 문장으로 지웁니다. 같은 앱의 테이블 사이 외래키는 함께 처리하고, 대상 밖의 뷰·외래키 의존성이나 권한·잠금 오류가 있으면 롤백합니다. `CASCADE`로 외부 객체를 지우지 않습니다.
- 삭제는 테이블·스키마 소유자 또는 해당 권한을 갖춘 관리 계정이 필요합니다. 잠금 대기는 최대 10초, 각 SQL 실행은 백업과 같은 기본 제한 시간 5분을 적용합니다. 실패는 기존 폐기 절차의 `DISPOSE_FAILED` / `DELETE_DATA`로 기록되며 다음 실행에서 다시 시도합니다.
- 다른 앱 참조 검사는 등록된 `data_source`·`app_data_source`에 근거합니다. 실제 대상 DB·계정 권한, 데이터 소스 등록의 정확성 및 배포 플랫폼과의 동시 변경 계약은 운영 연결 전에 검증해야 합니다. 이 변경은 플랫폼 ERD·스키마나 런타임 제어 API를 바꾸지 않습니다.

### Docker 없이 로컬 백업·삭제 테스트

PostgreSQL 16 서버·클라이언트 도구가 있으면 아래 명령으로 임시 DB를 만들고, 실제 덤프 → 로컬 HTTP S3 대역 → 덤프 복원과 앱 전용 테이블 삭제까지 검증합니다. 삭제 테스트는 앱 데이터용 별도 임시 DB를 사용합니다. S3 대역은 SDK의 HTTP 요청·본문·메타데이터·태그를 확인하며, 실제 AWS/SeaweedFS 호환성 검증을 대신하지 않습니다. 테스트 DB는 loopback에서만 열고 종료 시 서버와 데이터를 정리합니다. 운영 DB 환경 변수는 사용하지 않습니다.

```sh
# macOS의 Homebrew 기본 설치 위치를 기본값으로 사용합니다.
bash ops/backend/tools/test-shared-db-backup.sh
# 다른 설치 위치(Linux 포함)에서는 bin 경로를 지정합니다.
OPS_BACKUP_TEST_PG_BIN=/path/to/postgresql16/bin bash ops/backend/tools/test-shared-db-backup.sh
```

기본 테스트 포트는 `55439`이며 `OPS_BACKUP_TEST_PORT`로 바꿀 수 있습니다. 일반 `:ops:test`에서도 S3 HTTP·설정 전환·식별자·프로세스 실패 테스트는 실행됩니다. 임시 PostgreSQL을 사용하는 테스트는 위 스크립트의 환경 변수가 없으면 건너뜁니다. 기존 Testcontainers 통합 테스트는 Docker가 필요합니다.

## 실행 이미지와 CI 백업 검증

`Dockerfile`의 실행 단계는 공식 `postgres:16-bookworm` 이미지에 Temurin JRE 21을 복사합니다. PostgreSQL 16의 `pg_dump`·`pg_restore`와 공유 라이브러리를 함께 포함하며 PATH에서 바로 실행합니다. UID `10001`과 Java 엔트리포인트를 유지하고 PostgreSQL 서버 시작 명령은 사용하지 않습니다. 중지 신호는 Spring Boot가 처리하는 `SIGTERM`입니다. 대상 아키텍처의 공식 이미지 파일만 복사하므로 x86 Runner에서 arm64 이미지를 만들 때 대상 실행 단계의 에뮬레이션이 필요하지 않습니다.

GitLab CI의 `ops-backup-tests`는 기존 `ops-backend` 빌드와 별도로 실행됩니다.

- Ubuntu Noble JDK 21 잡에 PostgreSQL 16 서버·클라이언트와 Python 3을 준비합니다. 패키지 서비스 자동 시작은 막고 테스트 스크립트의 임시 서버만 사용합니다.
- root인 CI 사용자는 Gradle을 실행하고, `initdb`·`pg_ctl`만 `postgres` 계정으로 실행합니다. 로컬 일반 사용자는 기존 방식으로 실행합니다.
- Runner의 host 네트워크에서 테스트 포트가 겹치지 않도록 이 잡은 `resource_group`으로 직렬 실행합니다.
- 로컬과 같은 백업·삭제 테스트를 실행한 뒤 `check-backup-test-results.py`가 PostgreSQL 테스트 15개 이상의 보고서 존재와 skip·실패 없음을 확인합니다. 일반 빌드에서 해당 테스트가 건너뛰어져도 전용 잡에서는 건너뛰면 실패합니다.
- 백엔드 소스·빌드·Dockerfile·도구, 공통 백엔드 설정 또는 CI 정의 변경 시 실행합니다. JUnit 결과는 기존 CI 규칙대로 7일 보관합니다.
- `image-ops-backend`는 arm64 이미지 빌드에 더해 Runner 아키텍처 이미지에서 UID·Java 엔트리포인트·두 PostgreSQL 도구의 16 버전·Java 실행을 확인합니다.

로컬에서 보고서 누락 검사까지 실행하려면 다음 순서로 실행합니다. 일반 `:ops:build`는 테스트 보고서를 다시 쓰므로 보고서 검사는 전용 스크립트 바로 뒤에 실행합니다.

```sh
bash ops/backend/tools/test-shared-db-backup.sh
python3 ops/backend/tools/check-backup-test-results.py
python3 -m unittest discover -s ops/backend/tools -p 'test_*.py'
```

## 배포 플랫폼 런타임 제어

배포 플랫폼은 반대로 운영 관리 내부 API `GET /internal/v1/apps/{projectId}/logs`(INT-06)로 앱 로그를 묻습니다(S15P31A406-337, 팀 ADR 0036). 이 경로만 배포 플랫폼 내부 호출 JWT(`DEPLOYMENT_OPS_INTERNAL_TOKEN`)로 열고, Loki 주소가 없으면 503 `ERR-LOG-03`입니다.

중지·재시작·폐기는 배포 플랫폼 내부 API(`/internal/v1/projects/{projectId}/execution`·`resources`·`publish-requests/cancel`)를 `HttpDeploymentRuntimeClient`로 부릅니다(S15P31A406-237). `DEPLOYMENT_BASE_URL`과 `OPS_DEPLOYMENT_INTERNAL_TOKEN`을 모두 설정했을 때만 실제 클라이언트를 쓰고, 아니면(로컬) 아무것도 바꾸지 않는 가짜를 씁니다. 운영 차트는 `http://deployment-backend:8080`을 넣습니다.

- 앱 주소는 인증 서버가 정리 기록과 `app.status`로 닫으므로 서빙 전환·서빙 정합화는 없습니다.
- 데이터 볼륨·앱 설정 삭제는 앱 차트에 지울 것이 없어 부르지 않고 성공합니다.

로컬 검증은 실제 PostgreSQL(Testcontainers)과 기록용 배포 플랫폼 가짜로 진행합니다.

```sh
bash gradlew :ops:test --tests '*ProcedureIntegrationTests*' --tests '*HttpDeploymentRuntimeClientTest*'
```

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
| [ERD](docs/erd.md) | 다이어그램과 운영 관리 전용 테이블·함수 (DDL은 [`common/db/schema.sql`](../../common/db/schema.sql)) |
| [ADR](docs/adr/) | 백엔드 전용 기술 결정 |

```text
src/main/kotlin/kr/co/gscode/management/
├── OpsApplication.kt
├── global/config/       # 공통 설정 (OpenAPI 등)
└── <domain>/            # controller, service, repository, domain, dto
src/main/resources/
└── application.properties   # DDL은 두지 않음(공통 원본 common/db/schema.sql, 팀 ADR 0026)
```

공통 응답·예외 처리·로깅은 S15P31A406-24에서 추가합니다.
