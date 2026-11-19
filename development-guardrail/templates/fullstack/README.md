# GSCode 앱

GSCode 표준 템플릿 가운데 FE+BE+DB 앱(`type: fullstack`)으로 만든 앱입니다. 배포하면 화면 빌드 결과물을 백엔드(Spring Boot)에 담은 컨테이너 이미지 하나로 실행됩니다.

| 경로 | 내용 |
| --- | --- |
| `gscode.yaml` | 앱 형태, 앱 컨테이너의 CPU·메모리 한도, 지원하는 플랫폼 기능, 쓰는 데이터. 플랫폼이 읽습니다. |
| `AGENTS.md`, `CLAUDE.md` | AI 코딩 도구(Codex, Claude Code)가 읽는 안내. 코드를 고치기 전에 회사 규칙을 GSCode MCP(`get_rules`)로 확인하게 합니다. |
| `frontend/` | 화면 (Vue 3 + TypeScript, x- 컴포넌트. 디자인 기준은 `frontend/src/components/x/DESIGN.md`). 백엔드 API를 상대 경로 `/api`로 부릅니다. |
| `backend/` | API 서버 (Spring Boot + Kotlin, 포트 8080) |

프로젝트를 만든 뒤 기획 스킬(`gscode-plan`)을 쓰면 기획서 `PLAN.md`가 저장소 루트에 생깁니다. 템플릿에는 들어 있지 않습니다.

## 로컬에서 실행

Docker Desktop의 WSL2 Linux 엔진을 사용합니다. 앱별 Compose 또는 기존 개발 구성을 확인하고 프론트엔드·백엔드와 필요한 PostgreSQL 16을 로컬 컨테이너에서 실행합니다. 템플릿에는 공통 Compose 파일이 아직 포함되지 않았으므로, AI가 승인된 PLAN에 맞는 로컬 구성을 준비한 뒤 실제 파일·서비스 이름과 실행 명령을 이 문서에 기록합니다. 호스트 Node.js·JDK 설치를 필수로 요구하지 않습니다.

가상 샘플데이터로 조회·입력 등 주요 기능을 직접 쓸 수 있게 보여 줍니다. 회사 실데이터·비밀값을 복제하지 않고 샘플임을 표시합니다. 저장 기능은 로컬 API와 PostgreSQL을 연결해 새로고침·컨테이너 재시작 후에도 유지되는지 확인합니다. 로컬 시드와 데이터는 배포에 자동 반영하지 않습니다.

## 커밋 전에

아래 명령은 개발·검사 컨테이너 안에서 실행합니다. 실제 서비스 이름과 작업 폴더는 앱별 로컬 구성을 따릅니다.

```bash
cd frontend && npm run lint && npx vitest run && npm run build && npx playwright test && cd ..
cd backend && ./gradlew build && cd ..
```

`npx playwright test`는 `frontend/e2e/`의 화면 E2E입니다. 모의 API로 빌드한 화면을 검사하며, 템플릿 설정에 맞는 기존 호스트 Edge 또는 브라우저 검사 컨테이너에서 실행합니다. 컨테이너에서 CI 경로를 사용할 때는 `CI=true`와 표준 파이프라인에 고정된 Playwright 이미지의 Chromium을 사용합니다. 로컬 샘플 앱의 실제 조회·저장 검증도 별도로 수행합니다. `@playwright/test` 버전과 검사 설정은 유지합니다.

## 바꾸지 않는 것

- `gscode.yaml`의 `type`, `resources`, `capabilities`
- 폴더 구조 (`frontend/`, `backend/`)와 백엔드 포트 8080
- 헬스체크 주소 `/actuator/health`와 지표 주소 `/actuator/prometheus`. 운영 관리가 이 두 주소로 앱의 상태와 TPS·응답 시간·CPU·메모리를 확인합니다. 지표 이름을 바꾸거나 지표를 끄지 않습니다.
- 지표의 공통 태그(`management.metrics.tags`)는 pod 이름(`pod`) 하나만 둡니다. 지우거나 다른 공통 태그를 더하지 않습니다.
- 화면에서 백엔드를 부를 때는 상대 경로 `/api`만 씁니다. API 주소를 코드에 적지 않습니다.
- 백엔드 호출은 `frontend/src/lib/api.ts`를 거칩니다. 로그인이 끝나 401을 받으면 화면을 다시 열어 GSCode 로그인으로 보내고 같은 주소로 돌아옵니다(`src/lib/session.ts`). 직접 `fetch`를 쓸 때도 응답을 `reloginOnUnauthorized`에 먼저 넘깁니다.
- 비밀번호, API 키, 서버용 토큰은 화면 코드와 `VITE_` 환경 변수에 넣지 않습니다. 키가 필요한 외부 API는 백엔드가 환경 변수로 키를 받아 호출합니다. 값은 포털 「환경 변수·비밀정보」에 등록합니다(아래 「환경 변수」).

## 환경 변수

외부 API 키나 외부 시스템 주소는 코드에 쓰지 않고 **백엔드가 환경 변수로 읽습니다.** 값은 포털의 앱 상세 「환경 변수」에 등록하면, 배포된 백엔드 컨테이너가 **실행할 때** 받습니다(빌드에는 들어가지 않음).

```yaml
# backend/src/main/resources/application.yaml
weather:
  api-key: ${WEATHER_API_KEY:}          # 로컬에서 값이 없으면 빈 값
  base-url: ${WEATHER_BASE_URL:https://api.example.com}
```

```kotlin
@ConfigurationProperties("weather")
data class WeatherProperties(val apiKey: String = "", val baseUrl: String = "")
// 또는 System.getenv("WEATHER_API_KEY")
```

- 이름은 대문자·숫자·밑줄(`WEATHER_API_KEY`)이고, 플랫폼이 쓰는 `SPRING_`·`SERVER_`·`MANAGEMENT_`·`LOGGING_`·`JAVA_`·`AWS_`·`GSCODE_`로 시작하는 이름은 등록할 수 없습니다.
- 비밀번호·키·토큰은 「비밀정보」로 등록합니다. 저장하면 다시 볼 수 없고, AI 도구에도 값을 알려 주지 않습니다. AI 도구는 일반 값만 등록할 수 있습니다.
- 값을 바꾸면 확인용·공개 주소의 앱이 1~2분 안에 새 값으로 다시 시작됩니다. 확인용과 공개는 같은 값을 쓰고, 값만 바꿀 때는 다시 공개 요청하지 않아도 됩니다.
- 화면(`frontend/`)은 이 값을 읽지 못합니다. **`VITE_`로 시작하는 환경 변수에 비밀값을 넣지 않습니다.** `VITE_` 값은 빌드할 때 화면 파일에 그대로 들어가 브라우저에서 누구나 볼 수 있습니다. 키가 필요한 호출은 백엔드 API를 거칩니다.
- 로컬에서는 터미널 환경 변수로 넣고 실행합니다(예: `WEATHER_API_KEY=... ./gradlew bootRun`). 값을 파일로 커밋하지 않습니다.

## 앱 전용 DB

로컬 개발은 Docker의 PostgreSQL 16과 앱별 영속 볼륨을 사용합니다. 브라우저가 사용하는 로컬 API도 이 DB에 연결하고, 같은 Flyway 파일로 구조를 맞춥니다. 가상 시드는 명시적인 로컬 개발 실행에서만 적용하며 기존 입력을 덮어쓰지 않습니다. 컨테이너 재시작 후 개발 데이터는 유지하고, 볼륨·덤프·개발 데이터가 Git·배포 이미지·테스트 정리 대상에 포함되지 않게 합니다. 배포는 아래 플랫폼 DB를 사용합니다.

앱 전용 DB(PostgreSQL 16)는 포털에서 앱 DB를 켠 앱만 씁니다. 켜지 않은 앱은 DB 설정 없이 지금처럼 뜹니다.

- **접속 정보는 배포 플랫폼이 넣습니다.** `SPRING_DATASOURCE_URL`·`SPRING_DATASOURCE_USERNAME`(로컬 E2E는 `SPRING_DATASOURCE_PASSWORD`도)이고, 코드나 `application.yaml`에 적지 않습니다. 운영은 RDS IAM 인증(AWS JDBC Wrapper의 IAM 플러그인, pod의 Pod Identity 자격 증명)이라 비밀번호가 없습니다.
- `SPRING_DATASOURCE_URL`이 없으면 DataSource·JPA·Flyway 자동 구성을 끕니다(`global/db/AppDatabaseEnvironment`). 이 판단은 앱이 뜨기 전에 하므로, DB를 쓰는 테스트는 `@DynamicPropertySource`가 아니라 시작 인자나 `@SpringBootTest(properties = …)`로 URL을 넘깁니다(예: `global/db/WithDatabaseTest`).
- **스키마는 Flyway로만 바꿉니다.** `backend/src/main/resources/db/migration/V<번호>__<설명>.sql`에 두고, `spring.jpa.hibernate.ddl-auto`는 `none`으로 둡니다. 자세한 규칙은 회사 규칙(`get_rules`)에 있고, 배포 검사가 마이그레이션 파일과 설정을 읽어 확인합니다.
- **마이그레이션은 배포 때 따로 돕니다.** 앱이 뜰 때는 돌지 않고, 배포 플랫폼이 같은 이미지를 `GSCODE_DB_MIGRATE_ONLY=true`로 띄우면 웹 서버 없이 Flyway만 돌리고 끝납니다(성공 0, 실패 1). 대기 중인 마이그레이션은 한 트랜잭션으로 묶여, 하나라도 실패하면 모두 되돌아갑니다. `gscode.yaml`의 `capabilities: [app-db-migrate-only]`는 이 모드를 지원한다는 표시라 지우지 않습니다.
- 연결 풀은 pod마다 연결 하나입니다(`maximum-pool-size: 1`). 앱 계정의 연결 한도가 작으니 늘리지 않습니다.
- 로컬에서 DB를 붙여 실행하려면 PostgreSQL 16을 띄우고 URL을 `jdbc:aws-wrapper:postgresql://localhost:5432/<DB>?wrapperPlugins=`(플러그인을 끈 비밀번호 접속)로 넘깁니다. 마이그레이션만 돌릴 때는 `GSCODE_DB_MIGRATE_ONLY=true`를 함께 줍니다.

## 공용 데이터 DB

회사 데이터는 관리자가 공용 데이터 DB(PostgreSQL 16)에 테이블로 두고 데이터 소스(공용 PostgreSQL, 테이블명)로 등록합니다. 앱 전용 DB와는 다른 DB입니다.

- **공개 요청이 승인된 공개 pod만 실데이터를 씁니다.** 배포 플랫폼이 그 pod에 `GSCODE_SHARED_DATA_URL`·`GSCODE_SHARED_DATA_USERNAME`(로컬 통합 테스트는 `GSCODE_SHARED_DATA_PASSWORD`도)을 넣습니다.
- **확인용 배포는 개발용 샘플 DB를 씁니다.** 관리자가 데이터 소스마다 같은 테이블 이름으로 넣은 지어낸 값이고, 배포 플랫폼이 같은 환경 변수와 `GSCODE_SHARED_DATA_SAMPLE=true`를 넣습니다. 코드는 그대로 돌고, 화면에는 `isSample`로 「샘플 데이터」라고 표시합니다. 샘플이 아직 없는 테이블은 조회가 권한 오류(`42501`)이니 그 화면은 「샘플 준비 중」으로 안내합니다.
- **로컬 개발은 GSCode MCP `get_data_source_sample`로 받은 샘플을 씁니다.** 응답의 `columns`로 로컬 PostgreSQL에 같은 이름의 테이블을 만들고 `download.url`의 CSV를 로컬 전용 시드로 넣은 뒤, 로컬 실행에서만 `GSCODE_SHARED_DATA_URL`·`USERNAME`·`PASSWORD`·`GSCODE_SHARED_DATA_SAMPLE=true`를 그 DB로 줍니다. 내려받기 주소(15분)와 내려받은 파일은 커밋하지 않습니다. 샘플이 없으면(`available: false`) 등록된 스키마로 가상 샘플을 만들고 그렇게 알립니다. 값이 없는 실행에서는 `SharedDataUnavailableException`이니 「확인용 배포·공개 승인 뒤에 쓸 수 있는 데이터」라고 안내합니다.
- 코드는 `global/db/SharedData`의 `jdbcClient()`로 조회합니다. 쓸 수 없는 pod에서는 `SharedDataUnavailableException`이니 `isAvailable`을 먼저 봅니다. JPA 엔티티로 매핑하지 않습니다(JPA는 앱 전용 DB용).
- **읽기 전용입니다.** 데이터 소스로 받은 테이블을 `SELECT`만 할 수 있고, `INSERT`·`UPDATE`·`DELETE`는 권한 오류(`42501`)입니다. 앱이 저장할 데이터는 앱 전용 DB에 둡니다. 테이블 이름은 데이터 소스의 테이블명 그대로이고, 컬럼은 데이터 소스의 데이터 모양(`get_data_source`)을 따릅니다.
- 연결은 pod마다 하나이고 처음 쓸 때 맺습니다. 늘리지 않습니다.

## Athena 테이블·오브젝트 스토리지

회사 데이터 중 Athena 테이블(데이터 레이크 SQL 조회)과 오브젝트 스토리지(S3 파일)는 관리자가 데이터 소스로 등록합니다.

- **공개 요청이 승인된 공개 pod만 실데이터를 씁니다.** 배포 플랫폼이 그 pod에 `GSCODE_DATA_LAKE_REGION`·`GSCODE_DATA_LAKE_WORKGROUP`·`GSCODE_DATA_LAKE_DATABASE`·`GSCODE_DATA_LAKE_OUTPUT_LOCATION`을 넣고 AWS 자격은 pod의 Pod Identity로 받습니다.
- **확인용 배포는 개발용 샘플을 씁니다.** `GSCODE_DATA_LAKE_DATABASE`가 샘플 Glue DB이므로 SQL에 DB 이름을 적지 않으면(`FROM station_sales`) 같은 코드로 샘플을 조회합니다. 오브젝트 스토리지는 `GSCODE_DATA_LAKE_SAMPLE_BUCKET`이 있어 `isSample`이 true입니다. 읽을 때는 `objectLocation(버킷, 키)`, 올리거나 고치거나 지울 때(올린 파일을 다시 읽을 때 포함)는 `uploadLocation(버킷, 키)`가 준 버킷·키를 씁니다. 공개 pod에서는 둘 다 받은 값 그대로라 코드를 나누지 않습니다. 확인용 pod가 올린 파일은 앱별 공간에 있고 7일 뒤 지워집니다. 앱별 공간은 용량 200MB(지난 버전 포함)·하루 업로드 500건·파일 2,000개 중 하나라도 넘으면 업로드가 막혀 `PutObject`가 권한 오류(`AccessDenied`)입니다. 확인용 배포에서는 작은 파일로 시험합니다.
- **로컬 개발은 GSCode MCP `get_data_source_sample`로 받은 샘플을 씁니다.** `download.url`의 zip(Athena 테이블 데이터 파일 또는 오브젝트 스토리지 파일)을 로컬 전용 폴더나 로컬 PostgreSQL에 넣고, 명시적인 로컬 실행에서만 그 샘플을 읽는 경로를 씁니다. 회사 데이터·AWS 키를 복제하지 않고, 내려받은 파일은 커밋하지 않습니다. 배포에서 연결이 실패했다고 로컬 샘플로 자동 대체하지 않습니다.
- 코드는 `global/aws/DataLake`를 씁니다. Athena는 `query(sql)`(테이블명은 데이터 소스의 테이블명 그대로), 오브젝트 스토리지는 `s3()`입니다. 값이 없는 실행에서는 `DataLakeUnavailableException`이니 `isAvailable`을 먼저 봅니다.
- **Athena 테이블은 읽기 전용**입니다. 오브젝트 스토리지는 데이터 소스의 세부 권한(읽기·생성·수정·삭제)대로, 받은 버킷·경로 안에서만 씁니다. 다른 경로는 권한 오류(`AccessDenied`)입니다.
- **Athena는 조회할 때마다 요금이 듭니다**(조회마다 최소 10MB). `query`는 같은 SQL의 결과를 5분 동안 기억합니다. 화면을 자주 새로 고쳐도 캐시를 지우거나 짧게 바꾸지 않고, 필요한 열·조건·`LIMIT`을 넣어 조회합니다. 조회 1회는 100MB까지만 스캔하고, 결과는 1만 줄까지 읽습니다.
- **같은 SQL은 동시에 들어와도 한 번만 조회합니다.** 첫 요청만 Athena에 조회하고, 그동안 들어온 같은 SQL 요청은 그 결과를 같이 받습니다. 실패하면 기다리던 요청 모두 같은 오류를 받고 실패는 기억하지 않습니다. 사용자·필터마다 SQL이 다르면 각자 조회되므로, 여러 사람이 보는 화면은 같은 SQL로 조회하고 고르는 값의 가짓수를 줄입니다.
- 만료 30초 전부터는 기억한 결과를 바로 주면서 뒤에서 한 번 새로 조회해, 만료 순간 화면이 기다리지 않습니다. 새 결과는 이전 만료 시각부터 5분 동안 쓰므로 조회 수는 늘지 않고, 화면의 값은 최대 5분 30초 전 조회일 수 있습니다. 기억하는 결과는 모두 합쳐 약 32MB까지이고, 넘으면 가장 오래 쓰지 않은 결과부터 지웁니다. 이 동작은 `DataLake`가 하므로 앱 코드에서 캐시·잠금을 따로 만들지 않습니다.
- **업로드 한도가 있습니다.** 쓰기 권한을 받은 폴더 하나에 용량 1GB(지난 버전 포함)·하루 업로드 1,000건·파일 1만 개 중 하나라도 넘으면 그 폴더의 업로드가 막혀 `PutObject`가 권한 오류(`AccessDenied`)입니다. 읽기·삭제는 됩니다. 파일 하나는 10MB 이하로 올리고, 같은 파일을 반복해 올리지 않습니다.
- **하루 조회 한도가 있습니다.** 앱 하나가 하루(한국 시간) 5GB(약 500건)를 넘게 조회하면 다음 날 0시까지 조회가 막히고 `query`는 `AthenaQuotaExceededException`입니다. 그 화면은 「오늘 조회 한도를 넘었다」고 안내합니다.
- 사용자 입력을 SQL 문자열에 이어 붙이지 않습니다. 화면에서 고를 수 있는 값만 코드에서 정해 넣습니다.

## 로그

- 배포된 백엔드는 표준 출력에 Spring Boot logstash 형식의 JSON 한 줄 로그를 남깁니다. 배포 플랫폼이 백엔드 컨테이너에 `LOGGING_STRUCTURED_FORMAT_CONSOLE=logstash`를 주입하므로, `application.yaml`에 이 값을 넣지 않습니다. 로컬에서는 사람이 읽는 로그 형식을 유지합니다.
- 로그는 로거로만 남기고 파일을 만들거나 `println`·`printStackTrace()`를 사용하지 않습니다. 메시지에 토큰·비밀번호·연결 문자열과 개인정보를 넣지 않습니다.
- 프론트엔드 오류 수집은 기본으로 들어 있습니다. 화면(`frontend/src/lib/clientErrors.ts`)이 처리되지 않은 오류를 `/api/client-errors`로 보내고, 백엔드(`clienterror` 패키지)가 길이와 pod별 분당 건수를 다시 제한해 `source=FE`로 한 번 기록합니다. 지우거나 다른 주소로 보내지 않습니다. 자세한 입력 제한·전송량 제한과 로그 형식은 가드레일 규칙 G-11·G-12를 따릅니다.
