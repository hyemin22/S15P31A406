# 사용자·역할 관리와 권한 검사 개발 가이드

관련 이슈: S15P31A406-29(API), S15P31A406-31(관리 화면), S15P31A406-156(세션·접근 제어 수정 및 역할 변경 이력 제거). 인증 구현은 `auth/`, 다른 모듈의 업무 API 검사는 해당 모듈 담당자가 적용합니다.

## 역할 정책

사용자는 플랫폼 전체에서 하나의 역할을 가집니다. 프로젝트별 역할은 추가하지 않습니다.

| 작업 | DEVELOPER | REVIEWER (IT 승인 담당) | ADMIN (전체 운영 관리자) |
| --- | --- | --- | --- |
| 기본 기능·프로젝트 생성 | 허용 | 허용 | 허용 |
| 본인 프로젝트 수정·배포 요청 | 허용 | 허용 | 허용 |
| 다른 사람 프로젝트 수정·이관·삭제 | 불가 | 불가 | 허용 |
| 배포 승인·보완 요청 | 불가 | 허용 | 허용 |
| 사용자 목록·상세·역할 변경 | 불가 | 불가 | 허용 |
| 운영 관리 화면·`/api/v1/admin/**` 운영 관리 API | 불가 | 불가 | 허용 |

- 최초 SSO 로그인은 DEVELOPER로 등록합니다. SSO 부서·역할 속성으로 자동 승격하지 않습니다.
- 승인자는 요청마다 지정하지 않으며, REVIEWER·ADMIN 모두 본인 요청은 승인할 수 없습니다.
- ADMIN은 다른 사람의 프로젝트도 수정(PROJ-05)·이관(PROJ-10)·삭제(PROJ-09)하고 브랜치 목록(REPO-04)을 볼 수 있습니다(S15P31A406-252). 저장소 만들기(REPO-01)·개발 배포(DEP-01)·공개 요청(DEP-02)은 담당 현업자만, 공개 요청 취소(DEP-05)는 요청자만 할 수 있어 ADMIN도 대리로 하지 못합니다. 운영 명세에 따른 서비스 중지·관리는 별도 권한입니다.
- 자신의 역할 변경과 마지막 활성 ADMIN 제거를 금지합니다.
- 같은 역할로 변경하면 성공 응답을 반환하되 폐기 표식·세션은 변경하지 않습니다. 자기 변경 금지는 같은 역할 요청에도 적용합니다.
- 역할 변경은 회사 SSO 세션을 종료하지 않고 해당 회원의 모든 플랫폼 세션을 무효화합니다. 다시 로그인하면 새 역할로 발급합니다.

## 사용자 관리 API

네 API 모두 Bearer 플랫폼 JWT와 ADMIN 권한이 필요합니다. 요청 헤더의 사용자 ID·역할을 직접 신뢰하지 않습니다.

| Method | 경로 | 입력·응답 |
| --- | --- | --- |
| GET | `/api/v1/users` | keyword(이름·이메일 부분 검색, 최대 100자), role, page(기본 1), size(기본 20, 최대 100). `{data: [...], page, totalCount}` |
| GET | `/api/v1/users/{userId}` | `{data: 사용자}` |
| PATCH | `/api/v1/users/{userId}/role` | 본문 `{"role":"REVIEWER"}`. 변경 후 `{data: 사용자}` |
| PATCH | `/api/v1/users/{userId}/project-limit` | 본문 `{"projectLimit":10}`(0~100). 변경 후 `{data: 사용자}`. 로그인은 유지하며 자기 상한도 바꿀 수 있습니다 |

사용자 응답: `userId`, `name`, `email`, `role`, `status`, `identityProvider`, `projectLimit`, `createdAt`, `updatedAt`. `projectLimit`은 담당할 수 있는 폐기되지 않은 프로젝트 개수(기본 5)입니다. `identityProvider`는 로그인한 Entra 테넌트(`CORP`·`DEV`)로, 회원 식별자의 `tid`로 정하며 옛 형식이거나 지금 설정에 없는 테넌트면 `null`입니다(S15P31A406-366). 일시는 ISO 8601 `+09:00`이며 세션 폐기 표식·SSO 식별자·토큰은 노출하지 않습니다. 목록은 사용자 ID 오름차순이고 검색어의 `%`, `_`는 일반 문자입니다.

- 400: `ERR-COMMON-01` 요청 형식·페이지 오류·프로젝트 상한 범위 밖, `ERR-USER-02` 지원하지 않는 역할. 가능한 경우 `error.fields`에 필드와 사유를 제공합니다.
- 401: 미인증·만료·폐기된 세션. 역할 변경 잠금 대기 중 호출자의 권한이 회수되어도 401입니다.
- 403: `ERR-COMMON-03` 관리자 권한 없음, `ERR-USER-04` 자기 역할 변경.
- 404: `ERR-USER-01` 사용자 없음.
- 409: `ERR-USER-05` 마지막 관리자 제거.
- 503: `ERR-COMMON-08` 사용자 저장소 작업 실패, 트랜잭션 시작 실패 또는 제한 시간 초과. 실패한 역할 변경은 롤백합니다.

springdoc OpenAPI는 `/v3/api-docs`로 제공합니다. 현재 보안 설정상 인증이 필요하며 공개 문서 경로로 열지 않습니다. 세 백엔드(인증·배포·운영 관리)의 API 문서는 기본으로 꺼져 있고, `./gradlew :<모듈>:bootRun`으로 띄울 때만 빌드 스크립트가 `SPRINGDOC_APIDOCS_ENABLED=true`, `SPRINGDOC_SWAGGERUI_ENABLED=true`를 넣어 켭니다(S15P31A406-573). 운영(EKS) 차트는 같은 환경 변수를 `false`로 한 번 더 넣습니다. 문서는 bootRun으로 띄운 서버에서 봅니다.

## 다른 API 모듈에 적용할 계약

`PlatformAuthorization`은 검증된 Spring Security `Authentication`을 받아 기본 사용·승인·관리 권한을 판단합니다. `auth/`에서 메서드 보안을 활성화하고 사용자 서비스에 적용했습니다. 역할 타입·JWT 검증·사용자 정보는 `common/auth-token`을 재사용하며, 이 권한 정책 빈은 현재 `auth/`에 있습니다.

```kotlin
@PreAuthorize("@platformAuthorization.isAdmin(authentication)")
fun changeUserRole() { /* 관리자 기능 */ }

@PreAuthorize("@platformAuthorization.canReview(authentication)")
fun approve() { /* 업무 서비스에서 요청자와 현재 사용자도 비교 */ }
```

각 모듈 담당자는 인증 전달 방식 확정 후 동일한 정책 빈과 메서드 보안을 연결합니다. 프로젝트 소유권과 본인 승인 금지는 업무 데이터를 가진 서비스에서 추가 검사합니다. 클라이언트가 보낸 ownerId나 버튼 노출 여부로 권한을 판단하지 않습니다.

플랫폼 JWT에는 사용자 ID(`sub`), 단일 역할을 담은 배열(`roles`), 세션 ID(`sid`)가 있습니다. 서명·발급자·대상·만료뿐 아니라 Redis 세션과 사용자별 폐기 표식(epoch), 회원 활성 상태, 기존 개별 JWT 블랙리스트까지 확인해야 `auth/`와 같은 폐기 정책이 됩니다. JWT 서명만 검증하는 서비스에는 역할 회수가 즉시 반영되지 않습니다.

ALB·프록시의 사용자 정보 전달 계약과 쿠키 연결은 별도 설계입니다. 이번 변경이 다른 모듈이나 배포 앱의 전체 인증 연동을 완료했다는 의미는 아닙니다. 현업자는 플랫폼 인증 연동을 구현하지 않습니다.

## Redis 세션 폐기와 역할 변경 정합성

인증 상태는 Redis에서 관리합니다. PostgreSQL의 `member`에는 현재 역할·회원 상태를 저장하고 인증 버전 컬럼은 두지 않습니다. 결정과 실패 정책은 [ADR 0012](../02-architecture/adr/0012-redis-member-session-revocation.md)에 기록합니다.

### 사용자별 폐기 표식(epoch)

- `auth:member:{memberId}:epoch`에 무작위 UUID를 저장하고 로그인 세션의 `epoch`에도 같은 값을 저장합니다. 역할 변경 시 새 UUID로 교체하면 그 회원의 기존 세션을 모두 거부합니다.
- 액세스 검증·리프레시·회전에서 두 값을 비교합니다. 사용자 키가 없거나 세션에 `epoch`가 없으면 인증을 거부합니다. 새 로그인만 사용자 키를 초기화하며 매번 새 UUID를 써서 예전 세션이 되살아나지 않게 합니다.
- 사용자 키의 만료는 새 로그인 시 해당 세션의 절대 만료 이상으로만 연장하고 역할 변경 시 최대 세션 수명(8시간)을 적용합니다. 세션 자체의 8시간 만료는 갱신으로 연장하지 않습니다.
- 이 표식은 Redis 세션별 리프레시 회전 `version`과 별개입니다. DB에 인증 버전이나 역할 변경 이력을 저장하지 않습니다.

### DB 역할 변경과 로그인·갱신의 순서

역할 변경은 PostgreSQL 트랜잭션 advisory lock `290029`의 배타 잠금을 잡습니다. 로그인·리프레시는 같은 키의 공유 잠금을 잡고 회원 조회·Redis 세션 생성 또는 회전을 끝낸 뒤 해제합니다. 로그인·갱신끼리는 함께 실행할 수 있으며, 역할 변경 중에는 기다립니다. 이전 DB 역할과 새로운 Redis 표식을 섞어서 세션을 만드는 경합을 막기 위한 잠금이며 인증 상태를 DB에 저장하는 것은 아닙니다.

역할 변경은 잠금 획득 → 호출자의 관리자 권한·세션 재검사 → 자기 변경·마지막 관리자 보호 → DB 역할 UPDATE → Redis epoch 교체 → DB 커밋 순서입니다. 같은 역할 요청은 epoch도 바꾸지 않습니다. 로그인·갱신·역할 변경의 트랜잭션 제한은 10초, PostgreSQL 잠금 대기는 5초, 개별 SQL 제한은 10초입니다.

DB와 Redis를 하나의 분산 트랜잭션으로 묶지 않습니다. Redis 갱신이 실패하면 DB 역할 변경을 롤백하고 503을 반환합니다. Redis 폐기 이후 DB 커밋이 실패하거나 Redis 응답이 유실된 경우에는 역할이 유지돼도 기존 세션은 폐기될 수 있습니다. 이미 폐기한 표식을 되돌려 이전 세션을 복구하지 않으며 재로그인하도록 합니다. 서버에서 역할 변경을 자동 재시도하지 않습니다.

인증 서버(`auth/`)의 액세스 검증·갱신에 적용합니다. 서명·클레임만 확인하는 배포·운영 API까지 즉시 폐기하려면 같은 세션 검사 또는 앞단 인증 연동을 적용해야 합니다. 이미 검증을 마치고 실행 중인 요청은 소급 취소하지 않습니다.

## DB 적용과 최초 관리자

1. 신규 DB에는 공통 스키마 원본 `common/db/schema.sql`을 적용합니다. 인증 버전·이력 테이블은 만들지 않습니다.
2. 모든 인증 인스턴스를 Redis epoch 방식으로 전환합니다. 구버전과 혼합 운영하지 않습니다. `epoch`가 없는 기존 Redis 세션은 새 코드에서 거부되므로 재로그인해야 하며, 과거 키는 TTL 내 정리됩니다.
3. 기존 DB의 인증 버전 컬럼은 모든 인스턴스를 전환한 뒤 [remove-db-auth-version.sql](../../../auth/scripts/remove-db-auth-version.sql)을 수동 적용해 제거합니다. 현재 역할·회원 정보는 유지합니다.
4. 기존 역할 변경 이력 테이블은 [remove-role-history.sql](../../../auth/scripts/remove-role-history.sql)을 수동 적용해 제거합니다.
5. 최초 관리자가 될 회원은 SSO로 먼저 등록합니다. 인증 트래픽을 차단하거나 인증 서버를 중지한 상태에서 운영자가 대상 ID를 확인해 `auth/scripts/bootstrap-admin.sql`을 psql의 `member_id` 변수와 함께 실행합니다. 활성 ADMIN이 이미 있으면 중단합니다.
6. 같은 차단 구간에서 Redis의 `auth:member:<대상 회원 ID>:epoch` 키를 삭제한 뒤 인증 트래픽을 다시 허용합니다. 지정한 회원은 다시 로그인합니다. SQL만 실행해서는 기존 Redis 세션이 폐기되지 않습니다. 이후 역할 변경은 Redis 폐기를 함께 수행하는 API로만 합니다.

운영 DB·Redis에 대한 실행은 이 코드 변경에 포함되지 않습니다. 계정 삭제·비활성화는 별도 범위입니다. 역할을 바꾸면 그 회원의 AI 도구 연결(MCP)도 모두 끊겨 다음 연결부터 새 역할로 다시 동의받습니다([ADR 0020](../02-architecture/adr/0020-mcp-oauth-browser-consent.md)).

## 테스트

저장소 루트에서 JDK 21과 Docker를 준비한 뒤 `gradlew.bat :auth:build :auth-token:build`를 실행합니다. PostgreSQL 16·Redis Testcontainers로 권한 행렬, 다중 세션 무효화, 동시 강등·갱신과 로그인 잠금 대기, Redis 쓰기 실패 롤백, DB 커밋 실패 시 세션 폐기 유지, 폐기 표식 유실·재초기화, 기존 이력·인증 버전 컬럼 정리 SQL의 재실행·회원과 세션 보존, 이전 세션 거부와 기존 SAML·JWT 회귀를 검증합니다.

## 사용자 관리 화면 (ADM-01)

운영 관리 프론트 `ops/frontend`의 `/users`(메뉴 「사용자 · 역할」)에서 실제 인증 서버 API를 호출합니다. 배포 포털의 `/admin/users`에 있던 화면을 S15P31A406-267에서 옮겼고, 포털의 예전 주소는 `VITE_OPS_URL`의 `/users`로 보냅니다.
브라우저가 인증 서버(`VITE_AUTH_BASE_URL`)를 직접 부릅니다. 운영 관리가 로그인 토큰을 받는 방식과 같고, 인증 서버 CORS(`AUTH_ALLOWED_ORIGINS`)가 운영 관리 출처를 이미 허용합니다.
HTTPS 로컬 실행과 `VITE_AUTH_BASE_URL` 설정은 [SSO 개발 가이드](auth-sso-development.md)를 따릅니다.

- 배포 포털에서 로그인을 마치면 ADMIN은 운영 관리의 앱 관리(`VITE_OPS_URL`의 `/apps`, S15P31A406-306. 운영 관리 주소가 없으면 대시보드)로, 나머지 역할은 `/dashboard` 대시보드로 이동합니다. 본인 정보는 헤더의 이름을 누르면 사용자 정보 창으로 열고, `/account` 주소로도 볼 수 있습니다(S15P31A406-417). `/auth/callback`은 로그인 복원 후 이동하는 중간 경로입니다.
- 공유 세션이 Refresh 쿠키로 로그인을 복원합니다. Access JWT는 메모리에만 보관하고 업무 API에는 Bearer로 전달합니다. 미인증 사용자는 로그인 화면으로 이동합니다. 관리자 화면(사용자 · 역할, 앱 관리, 데이터 소스)은 운영 관리로 옮겨 배포 포털에 없고, 예전 주소(`/admin/users`, `/admin/apps`, `/admin/data-sources`)는 `VITE_OPS_URL`의 같은 화면으로 보냅니다(S15P31A406-267, S15P31A406-306). 승인 목록·상세(`/approvals`, `/approvals/:publishRequestId`)는 REVIEWER·ADMIN만 접근하며 DEVELOPER는 주소를 직접 입력해도 접근 제한 화면으로 이동합니다. 화면 이용 중 역할이 바뀌면 동일한 제한을 다시 적용합니다.
- 이름·이메일 검색, 역할 필터, 10명 단위 페이지 이동, 다시 불러오기를 지원합니다. 검색어·역할·페이지는 운영 관리의 다른 목록처럼 주소 쿼리에 둡니다. 이메일·역할·활성 상태·등록일은 실제 API 값을 표시합니다. API에 없는 부서와 마지막 로그인 시각은 임의 생성하지 않습니다.
- 역할 변경은 대상 계정과 변경 전후 역할을 확인한 뒤 적용합니다. 기존 로그인 종료를 안내하며 자신의 역할 변경은 비활성화합니다. 서버에서도 자기 변경·마지막 관리자 보호를 검증합니다.
- 변경 요청은 자동 재전송하지 않습니다. 실패하면 확인창에 오류를 남기고, 성공하면 목록을 다시 조회합니다. 마지막 관리자 보호(409)는 운영 관리의 409 규칙대로 확인창을 닫고 화면 위쪽에 알린 뒤 목록을 다시 조회합니다. 401은 배포 포털 로그인으로 보내며 403은 권한 오류로 표시합니다. 본인 계정은 USER-01의 `memberId`로 가립니다.
- 로그인 성공은 같은 출처의 다른 탭에 알리고, 각 탭은 공유 Refresh 쿠키로 세션을 복원합니다. 알림에는 JWT·개인정보를 넣지 않으며 수신한 로그인 알림은 재전파하지 않습니다. 로그아웃·무효화 전에 시작한 갱신 응답은 세션 상태를 다시 저장하지 않습니다.
- 메뉴 숨김과 라우터 검사는 UX용입니다. 실제 권한은 각 API 서버에서 검증해야 합니다. 배포 앱까지 자동 연결되는 것은 아닙니다. 운영 관리 화면은 아래 절을 따릅니다.

개발 DB에는 Azure 계정 없이 합성 회원을 넣어 목록과 역할 변경을 확인할 수 있습니다.
`테스트` 이름, `example.invalid` 이메일, Azure object ID와 겹치지 않는 `local-mock:` SSO 식별자를 사용합니다.
이 데이터는 MS 로그인 계정이 아니며 인증 우회 기능을 만들지 않습니다. 실제 로그인·세션 폐기는 앱에 할당된 테스트 계정으로 확인합니다.

프론트 검증: `ops/frontend`에서 `npm run build`, `npx vitest run`(`UserManagementView.spec.ts`)을, 배포 포털의 예전 주소 이동은 `deployment/frontend`에서 `npx vitest run`(`movedToOps.spec.ts`)을 실행합니다.
라우트 접근 제어, Bearer 전달과 401 처리, 검색·페이지·필터, 자기 역할 보호, 역할 변경 확인 및 실패 처리를 검증합니다.

## 운영 관리 화면·API (S15P31A406-262)

운영 관리(`ops/`)는 관리자(ADMIN) 전용입니다.

- 화면: `ops/frontend`의 라우터 검사(`checkAccess`)가 로그인을 확인한 뒤 플랫폼 JWT의 `roles`에 `ADMIN`이 없으면 권한 없음 화면(`/forbidden`)으로 보냅니다. 이 화면은 운영 관리 레이아웃 밖에 있어 메뉴를 그리지 않고 API도 부르지 않으며, 배포 포털(`VITE_PORTAL_URL`)로 가는 버튼만 있습니다. 로그인 확인을 끈 로컬 개발 서버(`VITE_AUTH_BASE_URL` 없음)는 역할도 확인하지 않습니다.
- API: 운영 관리 백엔드의 `SecurityConfig`가 `/api/v1/admin/**`을 `PlatformJwt.authenticationConverter()`로 바꾼 권한 중 `ROLE_ADMIN`에게만 엽니다. 토큰이 없으면 401 `ERR-COMMON-02`, 다른 역할은 403 `ERR-COMMON-03`이고, 서비스가 DB의 현재 역할을 한 번 더 확인합니다. 공개키가 없는 로컬 모드(`X-Member-Id` 헤더)는 서비스의 확인만 씁니다.
- 현업자가 MCP(`get_service_health`)·메일의 연장 링크·알림으로 부르는 `/api/v1/services/**`, `/api/v1/notifications/**`와 서비스 토큰으로 부르는 `/internal/**`은 보안 설정에서 역할로 막지 않고 각 서비스가 확인합니다. 권한 표는 [운영 관리 API 명세서](../../../ops/운영관리_API명세서_v0.7.md#api-목록)를 따릅니다.
- 앱 관리(`/apps`)·데이터 소스(`/data-sources`, S15P31A406-306): API(PROJ-11, DS-01~05)는 배포 플랫폼 백엔드에 있습니다. 운영 관리 주소의 그 경로만 Gateway가 배포 플랫폼 백엔드로 보내므로, 관리자 확인은 배포 플랫폼 백엔드의 보안 설정(`/api/v1/admin/**`은 `ADMIN`만, 다른 역할은 403 `ERR-COMMON-03`)과 서비스의 DB 역할 확인이 합니다. 화면은 403을 「권한이 없습니다.」로 알립니다.
- 검증: 저장소 루트에서 `./gradlew :ops:build`(`AdminApiAccessTests`), `ops/frontend`에서 `npx vitest run`(`adminOnly.spec.ts`, `auth.spec.ts`, `AppManagementView.spec.ts`, `DataSourceView.spec.ts`)을, 경로 나누기는 `node --test infra/helm/platform-apps/tests/admin-routes.test.mjs`를 실행합니다.
