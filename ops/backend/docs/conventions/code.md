# 백엔드 코드 컨벤션

> 운영 관리 백엔드(Kotlin / Spring Boot)의 코드 작성 규칙입니다.
> 패키지·계층 구조는 [`../architecture/overview.md`](../architecture/overview.md), API 경로·오류 규칙은 [`api.md`](api.md)를 봅니다.
> 저장소 공통 규칙은 [팀 코드 컨벤션](../../../../docs/wiki/03-conventions/code-convention.md)이 우선합니다. 단, 기본 패키지는 예외로 `kr.co.gscode.management`를 씁니다([`overview.md`](../architecture/overview.md#1-패키지-구조) 참고).

---

## 1. DTO

- **원칙**: 엔티티를 직접 반환하지 않고 항상 DTO를 씁니다. 요청 DTO와 응답 DTO를 나눕니다.
- **형태**: `val`만 가진 `data class`로 씁니다. 상태를 바꾸는 DTO는 만들지 않습니다.

### JSON 역직렬화 시 null 처리

- **규칙**: 요청 본문(`@RequestBody`)과 외부 API 응답을 받는 DTO의 필드는 **nullable 타입**으로 선언합니다. 필수 값은 `@field:NotNull`, `@field:NotBlank` 등으로 검증합니다.
- **이유**: Jackson 3(`tools.jackson`)과 Kotlin 모듈은 non-null 필드가 JSON에서 빠지면 검증 전에 역직렬화 예외(`HttpMessageNotReadableException`)를 던집니다. 그러면 `error.fields`에 어떤 필드가 문제인지 담지 못합니다. nullable로 받고 Bean Validation이 걸러야 `ERR-COMMON-01` + `error.fields`로 응답할 수 있습니다.
- **기본값으로 누락을 숨기지 않습니다.** 예를 들어 `val enabled: Boolean = false`는 "보내지 않음"과 "false"를 구분하지 못합니다. 생략을 허용하는 값은 판정 메서드로 의미를 드러냅니다.

```kotlin
data class ServiceStopRequest(
  @field:NotBlank
  val reason: String?,
  val notifyOwner: Boolean?,
) {
  fun shouldNotifyOwner(): Boolean = notifyOwner == true
}
```

- **검증 애너테이션은 `@field:`를 붙여 대상을 명시합니다.** 생략하면 생성자 파라미터에만 붙어 검증이 동작하지 않을 수 있습니다.

### 데이터 변환

- **요청 DTO → 엔티티**: DTO의 `toEntity()` 메서드.
- **엔티티 → 응답 DTO**: 응답 DTO의 `companion object`에 `from()` 팩토리 함수.
- **수정 요청**: DTO를 엔티티로 바꾸지 않고, Service에서 엔티티의 도메인 메서드를 호출해 바꿉니다.
- **복잡한 변환**: 별도 Mapper 클래스(예: `ServiceUsageMapper`)로 분리합니다. `toDto`, `convert`, `map`처럼 무엇을 바꾸는지 모호한 이름은 쓰지 않습니다.

---

## 2. 엔티티와 JPA

- **기본 생성자**: Kotlin JPA 플러그인(`kotlin("plugin.jpa")`)이 만들어 주므로 직접 쓰지 않습니다.
- **상태 변경**: 프로퍼티는 `val` 또는 `var ... protected set`으로 두고, `changeXxx()`처럼 의도가 드러나는 도메인 메서드로만 바꿉니다.
- **`data class` 금지**: 엔티티에 `data class`를 쓰지 않습니다. 자동 생성되는 `equals`·`hashCode`·`toString`이 지연 로딩 프록시와 양방향 연관관계에서 문제를 일으킵니다.
- **연관관계**: `FetchType.LAZY`를 기본으로 합니다. N+1은 `fetch join` 또는 `@EntityGraph`로 막습니다.
- **트랜잭션**: Service 클래스에 `@Transactional(readOnly = true)`를 두고, 생성·수정·삭제 메서드에만 `@Transactional`을 붙입니다.
- **`open-in-view=false`**: 지연 로딩은 트랜잭션 안에서만 동작하므로, 엔티티 → DTO 변환은 Service 안에서 끝냅니다.

### 테이블 매핑 규칙

엔티티는 [ERD](../erd.md)의 테이블마다 하나씩, 도메인 패키지의 `domain/`에 둡니다(`member`, `template`, `datasource`, `app`, `publish`, `notification`, 운영 관리 전용 `lifecycle`, `health`). 배포 플랫폼(`deployment/backend`)과 같은 DB를 쓰므로 매핑 방식도 맞춥니다.

- **쓰는 열만 `var`**: 운영 관리가 직접 바꾸는 열(`app.status`의 정리 단계, `last_accessed_at`, `expires_at`, `app_data_source.granted_at`, `app_health`의 상태 열, `notification.checked_at`)만 `var ... protected set`으로 둡니다. 추가만 하는 `lifecycle_event`는 모든 열을 `val`로 두고 `@Immutable`을 붙입니다. 다른 모듈이 관리하는 열(담당자, 배포 산출물, 공개 요청 등)은 `val`로 두고, 바꿀 때는 그 모듈의 API를 부릅니다([기능 명세서](../../../운영관리_기능명세서_v0.7.md) 9.4.4 모듈 경계).
- **ID**: `@GeneratedValue(strategy = GenerationType.IDENTITY)`, 프로퍼티는 `var id: Long? = null` + `protected set`.
- **ENUM**: PostgreSQL ENUM 타입 컬럼은 `@Enumerated(EnumType.STRING)`과 `@JdbcType(PostgreSQLEnumJdbcType::class)`를 함께 붙입니다. Kotlin enum 이름과 값은 DB 타입과 똑같이 둡니다(`app_status` → `AppStatus`). DB 기본값이 있는 컬럼은 Kotlin에도 같은 기본값을 줍니다.
- **ENUM 배열**(`data_source.permission`): `List<Enum>`에 `@Enumerated(EnumType.STRING)`, `@JdbcTypeCode(SqlTypes.ARRAY)`, `@ColumnTransformer(write = "?::<타입>[]")`를 붙입니다. Hibernate가 문자열 배열로 보내서, 형 변환이 없으면 저장할 때 PostgreSQL 오류가 납니다.
- **시각**: `timestamptz` 컬럼은 `OffsetDateTime`으로 받습니다.
- **DB가 채우는 시각**: DB 기본값·트리거가 정하는 `created_at`·`updated_at`은 `insertable = false, updatable = false`와 `@Generated`를 붙여 저장 후 다시 읽습니다.
- **연관관계**: 외래키는 `@ManyToOne(fetch = FetchType.LAZY)`로만 매핑합니다. `@OneToMany`·cascade는 필요한 기능이 생길 때 추가합니다.
- **복합 키**: `@EmbeddedId` + `@MapsId`로 매핑하고, 키 클래스는 `@Embeddable data class ... : Serializable`로 둡니다. 키 비교에 `equals`·`hashCode`가 필요해 `data class` 금지 규칙의 예외입니다.
- **검증**: 엔티티를 추가·변경하면 `EntityMappingTests`에 저장·조회 테스트를 더합니다. `ddl-auto=validate`는 열 존재와 타입 계열만 보므로, ENUM 값 불일치나 배열 형 변환 오류는 저장해 봐야 드러납니다.

---

## 3. Kotlin 스타일

- **포맷·Lint**: ktlint가 기준입니다. `./gradlew :ops:ktlintCheck`(빌드에 포함), 자동 수정은 `./gradlew :ops:ktlintFormat`. 저장소 루트에서 실행합니다.
- **의존성 주입**: 주 생성자의 `private val`로 받습니다. 필드 주입(`@Autowired lateinit var`)은 테스트 코드에서만 씁니다.
- **불변 우선**: `val`을 기본으로 하고, 꼭 필요할 때만 `var`를 씁니다.
- **`!!` 금지**: 값이 없을 수 있으면 타입(`?`)으로 표현합니다. 없으면 안 되는 경우는 `?: throw BusinessException(...)`으로 처리합니다.
- **`lateinit`**: 프레임워크가 주입하는 테스트 필드 외에는 쓰지 않습니다.

---

## 4. 검증과 예외 처리

- **검증 분리**: 형식 검증은 DTO의 `@Valid` + Bean Validation이, 비즈니스 검증(권한, 중복, 존재 여부, 상태 전이)은 Service가 맡습니다.
- **Controller에서 `try-catch` 금지**: 예외는 전역 예외 처리(`global.exception`, S15P31A406-24)가 오류 응답으로 바꿉니다.
- **오류 식별**: HTTP 상태 코드 + 오류 코드(`ERR-{분류}-{번호}`)입니다. 운영 관리가 쓰는 코드 목록은 [API 명세서의 오류 코드](../../../운영관리_API명세서_v0.7.md#오류-코드)가 기준입니다. 새 코드는 [API 규칙 §2](api.md#2-오류와-상태-코드)대로 명세에 먼저 추가합니다.
- **보안**: 외부 응답에 stack trace와 내부 구현 정보를 담지 않습니다. 자세한 내용은 서버 로그에만 남깁니다.

---

## 5. 로깅

- **로거**: SLF4J를 씁니다. `println`은 쓰지 않습니다.

```kotlin
class ServiceHealthChecker {
  private val log = LoggerFactory.getLogger(javaClass)
}
```

- **예외 로깅**: 예외 객체를 마지막 인자로 넘겨 stack trace가 남게 합니다.

```kotlin
log.error("서비스 헬스체크에 실패했습니다. projectId={}", projectId, e)
```

- **보안**: 토큰(플랫폼 토큰, 개인 액세스 토큰), 비밀번호, SAML 응답 원문, 비밀값은 로그에 남기지 않습니다.
- **추적**: 오류 응답의 `traceId`로 서버 로그를 찾을 수 있어야 합니다.

---

## 6. 응답 구조

형식의 기준은 [API 명세의 공통 응답](../../../../docs/wiki/02-architecture/api-spec.md#공통-응답)입니다. 구현 클래스는 `kr.co.gscode.management.global.response`에 둡니다(S15P31A406-24).

| 경우 | 형식 |
| --- | --- |
| 성공 (단건) | `{ "data": { ... } }` |
| 성공 (페이징 목록) | `{ "data": [ ... ], "page": 1, "totalCount": 10 }` (`page`는 1부터) |
| 성공 (페이징하지 않는 목록) | `{ "data": [ ... ] }` |
| 204 No Content | 본문 없음 (응답 래퍼를 쓰지 않습니다) |
| 실패 | `{ "error": { "code": "ERR-...", "message": "...", "traceId": "...", "fields": [ ... ] } }` (`fields`는 검증 실패 시만) |

- 필드 이름은 camelCase, ID는 숫자형 `{자원}Id`, 일시는 ISO 8601 + `+09:00`, 열거형은 대문자 스네이크로 씁니다. 값이 없는 필드는 생략하지 않고 `null`로 반환합니다.

---

## 7. 인증과 외부 연동

- **인증**: SAML SSO 로그인 후 발급되는 플랫폼 토큰 또는 개인 액세스 토큰을 `Authorization: Bearer` 헤더로 받습니다.
- **권한**: 역할은 `DEVELOPER`(현업자), `REVIEWER`(승인자), `ADMIN`(관리자)입니다. 역할·소유 여부 확인은 서버 공통 인터셉터에서 하고, 권한이 없으면 403(`ERR-COMMON-03`)으로 막습니다.
- **요청한 회원**은 `global/auth`의 `CurrentMemberProvider`로 얻습니다. JWT 공개키(`AUTH_JWT_PUBLIC_KEY_LOCATION`)를 설정하면 토큰의 `sub`를, 설정하지 않은 로컬에서는 `X-Member-Id` 헤더를 씁니다. 헤더 방식은 누구나 다른 회원으로 행세할 수 있으므로 `OPS_LOCAL_AUTH=true`(`gscode.auth.local-header-auth`)로 명시해야 켜지고, 공개키도 명시도 없으면 기동하지 않습니다. `bootRun`만 로컬 개발용으로 기본으로 켭니다.
- **리더 판단**은 `global/leader/LeaderElection`으로만 합니다. 운영 관리는 1대로 띄우지만 배포 교체 중 옛·새 인스턴스가 잠깐 겹치므로 주기 실행을 리더에서만 합니다. 구현 `AdvisoryLockLeaderElection`이 커넥션 풀과 따로 연 전용 DB 연결로 PostgreSQL advisory lock(`gscode.leader.lock-key`, 1610161)을 잡고, 확인 주기(`gscode.leader.check-interval`, 5초)마다 연결과 잠금을 확인합니다. 주기 실행은 실행할 때마다 `isLeader()`를 보고, 리더가 바뀌어 다시 실행돼도 안전하게 만듭니다. 통합 테스트는 리더가 아닌 것으로 둡니다(`OpsIntegrationTest.NotLeader`).
- **알림**은 `notification/service/NotificationSender`로만 보냅니다. 호출한 트랜잭션 안에서 플랫폼 알림을 남기고, 외부 채널(Teams·Outlook)은 커밋 뒤 비동기로 보냅니다. 수신자는 `NotificationRecipients`(담당자, 관리자 포함 여부, 퇴사 담당자를 관리자에게 돌릴지)로 정합니다.
- **헬스 상태**(`app_health`)는 `health/service/AppHealthService`로만 바꾸고 읽습니다. 헬스체크 결과는 30초 주기 실행기가 `record`로 남기고, 재시작·복구는 실행을 다시 켠 뒤 `markStarting`으로 기동 중으로 바꾸고 `healthOf`로 기동을 확인합니다. 헬스체크 대상과 앱 단위 헬스 판정은 DB 함수 `ops_app_health_checked`·`ops_app_health`에 두고, 헬스체크·헬스 조회(OPS-02)·앱 목록·요약(OPS-01·09)이 같이 씁니다. 검사 주소는 `HEALTH_DEV_URL`·`HEALTH_PROD_URL`(`{domain}`을 앱 도메인으로 바꿈)로 정하고, 앱 URL 인증을 통과하는 헬스체크 토큰은 `HEALTH_CHECK_TOKEN`(비밀값)으로 넣습니다.
- **지표 수집 대상 목록**(`GET /internal/v1/metrics/targets`)은 플랫폼 JWT가 아니라 지표 수집 토큰(계측 전용 JWT)으로만 엽니다. `SecurityConfig`가 이 경로의 체인을 먼저 두고, `global/auth/MetricsTargetsTokenDecoder`가 인증 서버와 같은 공통 검증 코드(`common/auth-token`의 `InstrumentationJwt`, 용도 `METRICS_TARGETS`)로 서명·발급자·만료·`aud`·`scope`·`sub`·`token_use`를 확인하고 등록 토큰 `METRICS_TARGETS_TOKEN`과 비교합니다. 검증 규칙을 운영 관리에 따로 두지 않습니다. 이 디코더는 빈으로 두지 않습니다(플랫폼 JWT 디코더와 섞이지 않게). 대상 규칙은 헬스체크와 같아 `HealthCheckTargetRepository`를 씁니다.
- **성능 지표**(OPS-03)는 `metrics/client/PrometheusClient`로만 Prometheus를 부릅니다. 주소와 기본 인증은 `PROMETHEUS_URL`·`PROMETHEUS_USERNAME`·`PROMETHEUS_PASSWORD`(비밀값)이고, 주소가 없으면 부르지 않고 데이터 없음으로 답합니다. 실패는 502(`ERR-COMMON-07`)입니다. Prometheus를 기다리는 동안 DB 연결을 잡지 않도록 `ServiceMetricsService`에는 트랜잭션을 두지 않습니다. 통합 테스트는 `FakePrometheus`(로컬 HTTP 서버)로 응답을 정합니다.
- **배포 정보**(마지막 배포 시각·리소스 상한)는 `app/client/DeploymentInfoClient`로만 배포 플랫폼 내부 API(`GET /internal/v1/projects/deploy-info?projectIds=`)에 묻습니다. 여러 앱을 한 번에(최대 100개) 묻고, 주소는 `DEPLOYMENT_BASE_URL`, 토큰은 `OPS_DEPLOYMENT_INTERNAL_TOKEN`(비밀값, ADR 0021)입니다. 둘 중 하나가 없거나 호출이 실패하면 빈 결과를 주고, 쓰는 쪽(OPS-10 `lastDeployedAt`, OPS-03 `limits`)은 그 값만 null로 두고 200으로 답합니다. 앱 상세는 읽기 트랜잭션 안에서 부르므로 타임아웃이 짧습니다(연결 1초·읽기 2초). 통합 테스트는 `FakeDeploymentPlatform`(로컬 HTTP 서버)으로 응답을 정합니다.
- **앱 목록 사용률**(OPS-01 `cpuPercent`·`memoryPercent`)은 `service/service/ServiceResourceUsageService`로만 채웁니다. 목록 조회 트랜잭션이 끝난 뒤 컨트롤러가 부르고, 페이지 앱들을 배포 정보 호출 한 번과 `PrometheusClient.query`(현재 값) 두 번으로 가져옵니다. 실패하면 그 값만 null이고 목록은 200입니다. 통합 테스트는 `FakePrometheus.respondInstant`로 현재 값 응답을 정합니다.
- **오류**(OPS-04)는 5xx 건수를 `PrometheusClient`로, 오류 로그를 `metrics/client/LokiClient`로 가져옵니다. Loki 주소와 기본 인증은 `LOKI_URL`·`LOKI_USERNAME`·`LOKI_PASSWORD`(비밀값)이고, 주소가 없으면 부르지 않고 로그 없음으로 답합니다. 한쪽만 실패하면 `warnings`로 부분 응답하고, 조회한 쪽이 모두 실패하면 502입니다. `ServiceErrorsService`는 권한·앱 확인만 `TransactionTemplate` 안에서 하고 외부 조회 중에는 DB 연결을 잡지 않습니다. Loki 로그 줄이 logstash JSON이면 `message`와 `stack_trace` 첫 줄만 응답에 담습니다. 통합 테스트는 `FakePrometheus`·`FakeLoki`로 응답을 정합니다.
- **담당 현업자 변경**(OPS-12)은 `service/service/ServiceOwnerService`로만 합니다. 담당자 열은 배포 플랫폼 것이라 `service/client/DeploymentProjectClient`(PROJ-06)로 바꾸고, 배포 플랫폼도 앱 행을 잠그므로 잠금을 두 번 잡습니다(확인 후 풂 → PROJ-06 → 다시 잠그고 기록·알림). 배포 플랫폼 주소(`DEPLOYMENT_BASE_URL`)와 내부 호출 토큰(`OPS_DEPLOYMENT_INTERNAL_TOKEN`)을 설정하면 `HttpDeploymentProjectClient`가 내부 경로 `PATCH /internal/v1/projects/{id}/owner`를 부르고, 설정하지 않은 로컬에서는 `FakeDeploymentProjectClient`가 로그만 남깁니다.
- **접속 반영**은 `usage/service/AccessSyncService`로만 합니다. 정리 배치(00:30)가 첫 단계로 `sync(today)`를 부르고, 결과의 `autoCleanupAllowed`가 false면(실패 또는 수집 공백일) 현업자 알림·자동 중지를 건너뜁니다. 실패 알림은 `sync`가 보냅니다. 접속 기록 테이블(`app_daily_access`)은 `usage/repository/AppDailyAccessRepository`로만 읽고 지우며, 관리자·승인자는 질의에서 `member.role`로 뺍니다. 활용도 조회(OPS-05)는 `usage/service/ServiceUsageService`가 같은 저장소로 조회할 때 계산하고, 일별 값을 따로 저장하지 않습니다.
- **정리 배치**(00:30)는 `lifecycle/service/CleanupBatch`로만 합니다. 리더가 10분마다 확인해 00:30 뒤 그날 한 번 실행하고(놓친 날은 그날 따라잡음) 접속 반영 → 현업자 알림 → 관리자 알림 → 자동 중지 → 보관 → 폐기 → 100일 지난 접속 기록 삭제 순서입니다. 대상은 `LifecycleStateRepository.findUndisposed`로 한 번 고르고, 알림은 앱 행을 잠근 뒤 다시 확인해 기록과 함께 남깁니다. 중지·보관·폐기는 `OperationStarter`로 시작 기록만 남기고 실행기가 진행합니다. 한 앱이 실패해도 나머지는 계속하고, 같은 날 다시 실행해도 중복되지 않습니다. 접속 기록 삭제(기능 명세서 9.2.1)는 `AccessSyncService.deleteExpired`가 하고, 실패해도 예외를 던지지 않아 다음 날 다시 지웁니다.
- **가짜 구현**: 실제 연동이 생기기 전의 대체 구현(`Fake*`)에는 `global/fake/FakeImplementation`(실제 구현을 만들 작업)을 붙입니다. `FakeImplementationGuard`가 기동할 때 확인해, 플랫폼 JWT를 검증하는 환경에서는 `OPS_ALLOW_FAKES=true`가 없으면 기동하지 않고 로컬 모드는 경고만 남깁니다. 가짜는 외부 시스템을 바꾸지 않고 성공한 것처럼 기록하므로, 표시 없이 가짜를 추가하지 않습니다.
- 인증·권한의 구현 규칙(토큰 저장, 쿠키 속성, CSRF 등)은 SSO 연동(S15P31A406-28)과 권한 검사(S15P31A406-29)를 구현하면서 이 절에 추가합니다.
- **외부 연동**: GitLab, Jenkins, Prometheus, IdP 등 외부 호출에는 타임아웃을 지정합니다. 호출이 실패하면 502(`ERR-COMMON-07`)로 응답하고, 원인은 서버 로그에 남깁니다.

---

## 8. 테스트

- **이름**: 백틱 함수명으로 한국어 문장을 씁니다. `@DisplayName`은 쓰지 않습니다.

```kotlin
@Test
fun `이미 중지된 서비스를 중지하면 ERR-SVC-01을 반환한다`() { ... }
```

- **단위**: 테스트 하나는 시나리오 하나만 검증합니다. 같은 대상은 `@Nested`로 묶습니다.
- **목 객체**: 팀 컨벤션에 따라 MockK를 씁니다. 처음 쓰는 MR에서 의존성을 추가합니다.
- **통합 테스트**: PostgreSQL이 필요한 테스트는 `TestcontainersConfiguration`을 `@Import`하고 `@Testcontainers(disabledWithoutDocker = true)`를 붙입니다. Docker가 없는 PC에서는 건너뛰고, CI에서는 Docker로 실행합니다.
- **컨텍스트 공유**: 컨테이너는 Spring 빈이라 **Spring 컨텍스트마다 새로 뜹니다.** 설정 속성·`@Import`·웹 환경 중 하나라도 다르면 컨텍스트가 갈라져 테스트가 느려집니다. 같은 환경을 검증하는 테스트는 이 셋을 똑같이 둡니다. 설정 차이 자체를 검증하는 테스트만 따로 둡니다.
- **실행**: `./gradlew :ops:test`(전체 테스트), `./gradlew :ops:build`(컴파일 + ktlint + 테스트). 저장소 루트에서 실행하고, 커밋 전에 `./gradlew :ops:build`를 통과시킵니다.

---

## 9. KDoc

- **대상**: `public`·`protected` 함수와 클래스. 단순 프로퍼티, `override`, 테스트 코드는 생략합니다.
- **태그 순서**: `@param` → `@return` → `@throws`. 설명은 한국어 평서문으로 씁니다.

```kotlin
/**
 * 서비스를 중지하고 담당 현업자에게 알린다.
 *
 * @param projectId 중지할 서비스의 프로젝트 ID
 * @param request 중지 사유와 알림 여부
 * @throws BusinessException 이미 중지된 서비스일 때 (409, ERR-SVC-01)
 */
fun stop(projectId: Long, request: ServiceStopRequest) { ... }
```

---

## 10. DB 스키마

- 팀 합의(2026-10-16)에 따라 **마이그레이션 도구(Flyway)는 쓰지 않습니다.**
- **방식**: 인증·배포·운영 관리 공통 스키마 원본 [`common/db/schema.sql`](../../../../common/db/schema.sql) + `spring.jpa.hibernate.ddl-auto=validate`([팀 ADR 0026](../../../../docs/wiki/02-architecture/adr/0026-shared-db-schema-source-and-versioned-changes.md))
  - 앱은 기동할 때 DDL을 실행하지 않습니다(`spring.sql.init.mode=never`). 로컬 compose와 Testcontainers는 DB 컨테이너를 처음 만들 때 원본을 실행합니다(테스트는 Gradle이 원본을 테스트 리소스 `db/schema.sql`로 복사).
  - Hibernate는 테이블을 만들지 않고, 엔티티와 테이블이 맞는지만 검사합니다. 다르면 앱이 뜨지 않습니다.
- **스키마를 바꾸면** 같은 MR에서 원본을 고치고, [DB 변경 이력](../../../../docs/wiki/02-architecture/db-changes/README.md)에 버전 문서(이미 있는 DB에 실행할 up SQL, down SQL, 운영 적용 상태)를 더하고, [ERD](../erd.md)와 팀 ERD를 고칩니다.
  - 원본은 빈 DB에 한 번 실행하는 파일입니다(`CREATE TYPE`, 외래키 `ADD CONSTRAINT`를 그대로 씁니다).
  - 버전 문서의 up은 가능하면 다시 실행해도 안전하게 씁니다. 테이블·인덱스는 `IF NOT EXISTS`, 컬럼은 `ADD COLUMN IF NOT EXISTS`, 외래키는 `DROP CONSTRAINT IF EXISTS` 다음에 `ADD CONSTRAINT`(PostgreSQL은 `ADD CONSTRAINT IF NOT EXISTS`가 없음), ENUM 타입은 `DO $$ ... EXCEPTION WHEN duplicate_object THEN NULL; END $$`, 값 추가는 `ALTER TYPE ... ADD VALUE IF NOT EXISTS`, 트리거는 `DROP TRIGGER IF EXISTS` 다음에 `CREATE TRIGGER`를 씁니다.
  - 이미 있는 로컬 DB에는 버전 문서의 up SQL을 직접 실행하거나 `docker compose down -v`로 지우고 다시 만듭니다. 운영 RDS는 사람이 버전 문서의 절차로 적용합니다.
- **여러 기능이 같은 판정 규칙을 쓰면 DB 함수로 둡니다.** 원본에 `CREATE OR REPLACE FUNCTION`으로 두고(버전 문서의 up에서 반환 열이 바뀌는 함수는 `DROP FUNCTION IF EXISTS` 후 `CREATE`), 코드에서는 `JdbcClient`로 호출합니다. ERD에는 함수 목록과 설명만 적고 본문은 복사하지 않습니다. 목록 SQL은 함수를 조인해 거르거나 정렬합니다. 예: 정리 판정 `ops_app_lifecycle(today)`, 진행 중 작업 `ops_app_current_operation(app_id)`, 헬스 판정 `ops_app_health(app_id)`([ERD](../erd.md#운영-관리-전용-정리-판정-함수)).
- 테이블·컬럼 이름 규칙은 [팀 코드 컨벤션의 Database 절](../../../../docs/wiki/03-conventions/code-convention.md#database-postgresql)을 따릅니다.
