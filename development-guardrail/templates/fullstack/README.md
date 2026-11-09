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

PC에 설치한 JDK와 Node.js로 백엔드·프론트엔드를 직접 실행합니다. 로컬 Docker는 필수가 아니며 AI가 저장·중복 차단 검증을 위해 자동 실행·복구하지 않습니다. 로컬 DB가 준비되지 않아도 가능한 화면·백엔드 실행·코드 검사는 진행하고, DB 연결이 필요한 저장·보존·중복 차단은 미확인으로 남겨 확인용 배포한 앱에서 검증합니다. 앱의 실제 코드·설정에 따라 백엔드 기동에 DB가 필요한 경우에는 그 실행만 차단으로 기록합니다. 로컬 미실행·차단과 확인용 앱의 검증 결과는 구분합니다.

JDK 21과 Node.js 24가 필요합니다. 터미널 두 개에서 각각 실행합니다. 로컬에서는 Vite 개발 서버가 `/api` 요청을 백엔드(`http://localhost:8080`)로 넘깁니다.

```bash
cd backend
./gradlew bootRun   # http://localhost:8080/actuator/health
```

```bash
cd frontend
npm ci
npm run dev         # http://localhost:5173
```

`sample` 패키지와 샘플 화면은 템플릿이 동작하는지 확인하는 예시입니다. 실제 기능을 만들면 지웁니다.

## 커밋 전에

```bash
cd frontend && npm run lint && npx vitest run && npm run build && npx playwright test && cd ..
cd backend && ./gradlew build && cd ..
```

`npx playwright test`는 `frontend/e2e/`의 E2E 테스트입니다. 백엔드·DB 없이 빌드한 화면을 PC의 Edge로 확인하고, API 응답은 테스트에서 `page.route`로 정합니다. 실제 저장은 확인용 주소에서 확인합니다. 배포 검사(CI)도 같은 테스트를 실행하므로 `@playwright/test` 버전은 바꾸지 않습니다.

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

로컬 개발에 Zonky Embedded PostgreSQL을 선택했다면 16 계열 바이너리와 앱별 고정 개발 경로를 사용합니다. 앱 재시작 후 데이터는 유지하고, DB 디렉터리는 Git·배포·Gradle clean·자동 테스트 정리에서 제외합니다. 같은 Flyway 파일로 구조를 맞추되 가상 데이터는 로컬 전용으로 둡니다. Zonky는 로컬에서만 실행하며 배포에서는 아래 플랫폼 DB를 사용합니다. 로컬 DB 파일·예약은 자동 업로드·동기화되지 않습니다. 이 안내는 구성을 선택한 경우의 기준이며 템플릿에 Zonky 실행 코드가 이미 포함됐다는 뜻은 아닙니다.

앱 전용 DB(PostgreSQL 16)는 포털에서 앱 DB를 켠 앱만 씁니다. 켜지 않은 앱은 DB 설정 없이 지금처럼 뜹니다.

- **접속 정보는 배포 플랫폼이 넣습니다.** `SPRING_DATASOURCE_URL`·`SPRING_DATASOURCE_USERNAME`(로컬 E2E는 `SPRING_DATASOURCE_PASSWORD`도)이고, 코드나 `application.yaml`에 적지 않습니다. 운영은 RDS IAM 인증(AWS JDBC Wrapper의 IAM 플러그인, pod의 Pod Identity 자격 증명)이라 비밀번호가 없습니다.
- `SPRING_DATASOURCE_URL`이 없으면 DataSource·JPA·Flyway 자동 구성을 끕니다(`global/db/AppDatabaseEnvironment`). 이 판단은 앱이 뜨기 전에 하므로, DB를 쓰는 테스트는 `@DynamicPropertySource`가 아니라 시작 인자나 `@SpringBootTest(properties = …)`로 URL을 넘깁니다(예: `global/db/WithDatabaseTest`).
- **스키마는 Flyway로만 바꿉니다.** `backend/src/main/resources/db/migration/V<번호>__<설명>.sql`에 두고, `spring.jpa.hibernate.ddl-auto`는 `none`으로 둡니다. 자세한 규칙은 회사 규칙(`get_rules`)에 있고, 배포 검사가 마이그레이션 파일과 설정을 읽어 확인합니다.
- **마이그레이션은 배포 때 따로 돕니다.** 앱이 뜰 때는 돌지 않고, 배포 플랫폼이 같은 이미지를 `GSCODE_DB_MIGRATE_ONLY=true`로 띄우면 웹 서버 없이 Flyway만 돌리고 끝납니다(성공 0, 실패 1). 대기 중인 마이그레이션은 한 트랜잭션으로 묶여, 하나라도 실패하면 모두 되돌아갑니다. `gscode.yaml`의 `capabilities: [app-db-migrate-only]`는 이 모드를 지원한다는 표시라 지우지 않습니다.
- 연결 풀은 pod마다 연결 하나입니다(`maximum-pool-size: 1`). 앱 계정의 연결 한도가 작으니 늘리지 않습니다.
- 로컬에서 DB를 붙여 실행하려면 PostgreSQL 16을 띄우고 URL을 `jdbc:aws-wrapper:postgresql://localhost:5432/<DB>?wrapperPlugins=`(플러그인을 끈 비밀번호 접속)로 넘깁니다. 마이그레이션만 돌릴 때는 `GSCODE_DB_MIGRATE_ONLY=true`를 함께 줍니다.

## 공용 데이터 DB

회사 데이터는 관리자가 공용 데이터 DB(PostgreSQL 16)에 테이블로 두고 데이터 소스(공용 PostgreSQL, 테이블명)로 등록합니다. 앱 전용 DB와는 다른 DB입니다.

- **공개 요청이 승인된 공개 pod만 씁니다.** 배포 플랫폼이 그 pod에만 `GSCODE_SHARED_DATA_URL`·`GSCODE_SHARED_DATA_USERNAME`(로컬 E2E는 `GSCODE_SHARED_DATA_PASSWORD`도)을 넣습니다. 확인용 배포와 로컬 실행에는 값이 없으므로, 그 화면은 「공개 승인 뒤에 쓸 수 있는 데이터」라고 안내합니다.
- 코드는 `global/db/SharedData`의 `jdbcClient()`로 조회합니다. 쓸 수 없는 pod에서는 `SharedDataUnavailableException`이니 `isAvailable`을 먼저 봅니다. JPA 엔티티로 매핑하지 않습니다(JPA는 앱 전용 DB용).
- **읽기 전용입니다.** 데이터 소스로 받은 테이블을 `SELECT`만 할 수 있고, `INSERT`·`UPDATE`·`DELETE`는 권한 오류(`42501`)입니다. 앱이 저장할 데이터는 앱 전용 DB에 둡니다. 테이블 이름은 데이터 소스의 테이블명 그대로이고, 컬럼은 데이터 소스의 데이터 모양(`get_data_source`)을 따릅니다.
- 연결은 pod마다 하나이고 처음 쓸 때 맺습니다. 늘리지 않습니다.

## Athena 테이블·오브젝트 스토리지

회사 데이터 중 Athena 테이블(데이터 레이크 SQL 조회)과 오브젝트 스토리지(S3 파일)는 관리자가 데이터 소스로 등록합니다.

- **공개 요청이 승인된 공개 pod만 씁니다.** 배포 플랫폼이 그 pod에만 `GSCODE_DATA_LAKE_REGION`·`GSCODE_DATA_LAKE_WORKGROUP`·`GSCODE_DATA_LAKE_DATABASE`·`GSCODE_DATA_LAKE_OUTPUT_LOCATION`을 넣고, AWS 자격은 pod의 Pod Identity로 받습니다. 비밀값이나 AWS 키를 코드·설정에 넣지 않습니다. 확인용 배포와 로컬 실행에는 값이 없으므로, 그 화면은 「공개 승인 뒤에 쓸 수 있는 데이터」라고 안내합니다.
- 코드는 `global/aws/DataLake`를 씁니다. Athena는 `query(sql)`(테이블명은 데이터 소스의 테이블명 그대로), 오브젝트 스토리지는 `s3()`입니다. 쓸 수 없는 pod에서는 `DataLakeUnavailableException`이니 `isAvailable`을 먼저 봅니다.
- **Athena 테이블은 읽기 전용**입니다. 오브젝트 스토리지는 데이터 소스의 세부 권한(읽기·생성·수정·삭제)대로, 받은 버킷·경로 안에서만 씁니다. 다른 경로는 권한 오류(`AccessDenied`)입니다.
- **Athena는 조회할 때마다 요금이 듭니다**(조회마다 최소 10MB). `query`는 같은 SQL의 결과를 5분 동안 기억합니다. 화면을 자주 새로 고쳐도 캐시를 지우거나 짧게 바꾸지 않고, 필요한 열·조건·`LIMIT`을 넣어 조회합니다. 조회 1회는 100MB까지만 스캔하고, 결과는 1만 줄까지 읽습니다.
- **업로드 한도가 있습니다.** 쓰기 권한을 받은 폴더 하나에 용량 1GB(지난 버전 포함)·하루 업로드 1,000건·파일 1만 개 중 하나라도 넘으면 그 폴더의 업로드가 막혀 `PutObject`가 권한 오류(`AccessDenied`)입니다. 읽기·삭제는 됩니다. 파일 하나는 10MB 이하로 올리고, 같은 파일을 반복해 올리지 않습니다.
- **하루 조회 한도가 있습니다.** 앱 하나가 하루(한국 시간) 5GB(약 500건)를 넘게 조회하면 다음 날 0시까지 조회가 막히고 `query`는 `AthenaQuotaExceededException`입니다. 그 화면은 「오늘 조회 한도를 넘었다」고 안내합니다.
- 사용자 입력을 SQL 문자열에 이어 붙이지 않습니다. 화면에서 고를 수 있는 값만 코드에서 정해 넣습니다.

## 로그

- 배포된 백엔드는 표준 출력에 Spring Boot logstash 형식의 JSON 한 줄 로그를 남깁니다. 배포 플랫폼이 백엔드 컨테이너에 `LOGGING_STRUCTURED_FORMAT_CONSOLE=logstash`를 주입하므로, `application.yaml`에 이 값을 넣지 않습니다. 로컬에서는 사람이 읽는 로그 형식을 유지합니다.
- 로그는 로거로만 남기고 파일을 만들거나 `println`·`printStackTrace()`를 사용하지 않습니다. 메시지에 토큰·비밀번호·연결 문자열과 개인정보를 넣지 않습니다.
- 프론트엔드 오류 수집은 기본으로 들어 있습니다. 화면(`frontend/src/lib/clientErrors.ts`)이 처리되지 않은 오류를 `/api/client-errors`로 보내고, 백엔드(`clienterror` 패키지)가 길이와 pod별 분당 건수를 다시 제한해 `source=FE`로 한 번 기록합니다. 지우거나 다른 주소로 보내지 않습니다. 자세한 입력 제한·전송량 제한과 로그 형식은 가드레일 규칙 G-11·G-12를 따릅니다.
