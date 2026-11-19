# API · MCP 명세

> 원본: Notion 「API & MCP 명세서」 (2026-10-13 초안, 2026-10-14 기능 명세서 변경 반영, 2026-10-16 동기화).
> 유저 플로우와 [기능 명세](../01-project/feature-spec.md)를 기준으로 정리했습니다. API별 요청·응답 예시는 Notion API 페이지에 있으며, 구현 후에는 Swagger(springdoc)가 기준 문서가 됩니다.

## 서버 정보

| 서버 용도 | Base URL | 상태 |
| --- | --- | --- |
| 백엔드 (개발) | 미정 | 준비 중 |
| 백엔드 (운영) | 미정 | 준비 중 |
| 프론트엔드 (운영) | 미정 | 준비 중 |

## 공통 규칙

- **기본 경로**: `/api/v1`. 아래 표의 URL에는 기본 경로와 쿼리 파라미터를 함께 적었습니다.
- **인증**: SSO 로그인 후 발급되는 플랫폼 토큰을 `Authorization: Bearer` 헤더로 전달합니다. MCP 도구도 같은 헤더를 쓰며, 토큰은 AI 도구가 브라우저 동의(OAuth 2.1)로 받습니다(아래 [MCP 인증](#mcp-인증)).
- **ops 내부 호출 인증**(S15P31A406-173, [ADR 0021](adr/0021-app-monitoring-service-tokens.md)): 배포 플랫폼의 `/internal/**`는 local 이외의 프로필에서 `OPS_DEPLOYMENT_INTERNAL` 서비스 JWT만 받습니다. `aud=gscode-deployment-internal`, `scope=deployment:internal`, `sub=ops-backend`, `token_use=instrumentation`과 서명·발급자·만료·현재 Secret(`OPS_DEPLOYMENT_INTERNAL_TOKEN`) 일치를 검사합니다. 빈 Secret·사용자 JWT·MCP JWT·다른 용도·교체된 이전 토큰은 401(`ERR-COMMON-02`)이며 `WWW-Authenticate: Bearer`로 응답합니다. 이 JWT는 `/api/v1/**`와 `/mcp`를 통과할 수 없습니다. 각 내부 API의 경로·메서드는 기능 작업에서 정하고 외부 ALB·Gateway에 노출하지 않습니다. 현업자용 MCP 도구에서는 제외합니다.
- **권한**: 모든 API는 서버 공통 인터셉터에서 사용자 역할(현업자·승인자·관리자)을 확인하고, 권한이 없으면 403으로 차단합니다.
- **접근 권한 표기**: 비로그인 / 로그인(로그인한 모든 사용자) / 소유자(프로젝트 담당 현업자) / 승인자 / 관리자 / 내부(웹훅·배치 등 시스템 간 호출)
- **중요도**: 기능 명세서 우선순위 상은 `필수`, 중·하는 `선택`으로 표기합니다.
- **페이징**: 목록 조회 API는 `page`, `size` 쿼리로 페이징하고, 응답은 `{ data, page, totalCount }` 형태로 통일합니다.
- **응답 형식**: 성공하면 `{ "data": ... }`, 실패하면 `{ "error": { "code", "message", "traceId" } }` 형태로 응답합니다.
- **오류 코드**: 아래 [오류 코드](#오류-코드)를 따릅니다. 401(ERR-COMMON-02)·403(ERR-COMMON-03)·500(ERR-COMMON-05)은 모든 API에 해당하므로 API별로 따로 적지 않았습니다.
- **구현 상태**: `API 접근 불가 → Mock 접근 가능 → 테스트 진행 중 → API 접근 가능` 순으로 바꿉니다. 2026-10-16 기준 모든 API는 `API 접근 불가`(또는 미기재) 상태입니다.
- **MCP**: 아래 [API/MCP 공통 노출 규칙](#apimcp-공통-노출-규칙)을 따릅니다. MCP Tool 열의 이름이 도구 이름의 원본이고, 코드(`@McpApi`)와 테스트가 이 열에 맞춥니다.

### API/MCP 공통 노출 규칙

배포 플랫폼(`deployment/backend`)에서 현업자가 부를 수 있는 API를 MCP 도구로도 엽니다. 되돌릴 수 없는 삭제·이관은 포털에서만 실행합니다([ADR 0019](adr/0019-mcp-tools-from-rest-api.md)).

- **MCP 서버**: 배포 백엔드의 `/mcp`(Spring AI MCP 서버, Stateless Streamable HTTP)입니다. 인증은 API와 같은 `Authorization: Bearer`이고, 토큰은 [MCP 인증](#mcp-인증)으로 받습니다.
- **새 API를 만들면** 컨트롤러 메서드에 `@McpApi(name, apiId, description)`을 달고, 이 문서의 해당 행 MCP Tool 칸에 같은 이름을 적습니다. 조회만 하면 `readOnly = true`, 되돌릴 수 없게 지우거나 닫으면 `destructive = true`를 줍니다.
- **현업자가 부를 수 없는 API**(관리자·승인자 전용, 웹훅 같은 내부 연동)는 `@McpExcluded(reason)`을 메서드나 컨트롤러에 달고 MCP Tool 칸을 비웁니다.
- **도구 이름**은 영문 소문자와 밑줄로, 동사로 시작합니다(`list_`, `get_`, `create_`, `update_`, `delete_`, `request_`, `cancel_`, `check_` …). 이름을 바꾸면 기획·배포 스킬도 함께 고칩니다.
- **도구 입력**은 경로 변수, 쿼리 파라미터, 요청 본문 필드를 최상위로 펼친 것입니다. 필수 여부는 경로 변수, `required` 쿼리 파라미터, 본문의 `@NotBlank`·`@NotNull`·`@NotEmpty`로 정해지고, 설명은 `@Schema(description)`을 씁니다.
- **도구 실행**은 같은 API를 같은 토큰으로 부르므로 권한·검증·오류 코드가 API와 같습니다. API 오류는 도구 오류(`isError: true`)에 `ERR-... 메시지`와 `structuredContent.error`로 담깁니다. `hint`, `retryable`, `portalUrl`을 추가하며 입력 검증 필드는 유지합니다.
- **확인**: `McpCoverageTest`가 `/api/v1/` API마다 `@McpApi` 또는 `@McpExcluded`가 있는지, 도구 이름이 이 문서의 MCP Tool 칸과 같은지 확인합니다. 하나라도 어긋나면 빌드가 실패합니다.
- 인증 서버(`auth/`, USER·CONN)와 운영 관리(`ops/`) API는 각 모듈에서 따로 정합니다.

### MCP 안전·응답 규칙 (S15P31A406-169)

- 삭제(PROJ-09)·이관(PROJ-10)은 MCP에서 제외합니다. 개발 배포는 `destructiveHint: true`, 공개 요청은 `_meta["anthropic/requiresUserInteraction"]: true`로 사용자 확인을 요청합니다. 이 메타데이터는 클라이언트 안내이며 서버의 업무 승인·권한 검사를 대신하지 않습니다.
- 공개 요청은 AI와 포털 모두 지원합니다. 응답을 확인하지 못하면 자동 재요청하지 않고 `get_my_dashboard`의 `latestPublishRequest`, `get_publish_request`로 접수 여부를 먼저 확인합니다. 기존 요청이 있으면 해당 요청을 보여 주고, 없거나 확인 불가이면 앱 상세(`/apps/{projectId}`)에서 이어서 처리하도록 안내합니다.
- `portalUrl` 기준 주소는 `MCP_PORTAL_URL`입니다. 포털에서도 같은 로그인·소유자 권한이 필요합니다.
- 공통 변환기가 text·structuredContent를 포함한 결과를 9,000 UTF-8 바이트로 제한합니다. 이는 1만 토큰 이하를 보수적으로 보장하는 상한입니다. 긴 문자열·목록은 줄이고 `truncated: true`를 붙입니다. 전체가 필요하면 REST의 페이지 조회 또는 포털을 사용합니다. 잘린 결과를 그대로 쓰면 안 되는 도구는 `@McpApi(truncatedHint)`로 `truncatedHint` 안내를 덧붙입니다(예: `get_data_source`).
- 오류에 `hint`, `retryable`을 제공하고 필요하면 `portalUrl`, `retryAfterSeconds`를 제공합니다. 미구현 API는 ERR-MCP-02, 더 줄일 수 없는 응답은 ERR-MCP-03입니다.
- `/mcp` 전송 계층 오류에는 스택 트레이스·내부 클래스 이름을 싣지 않습니다(S15P31A406-577). 읽지 못한 요청(JSON이 아님, 응답 메시지 등)은 HTTP 400 `{"jsonrpc":"2.0","id":null,"error":{"code":-32600,"message":"요청 형식이 올바르지 않습니다."}}`, 처리하지 못한 요청은 HTTP 500 `-32603 요청을 처리하지 못했습니다.`이고, HTTP 200의 JSON-RPC 내부 오류(-32603)도 메시지를 같은 일반 문구로 바꿉니다. 원인은 서버 로그로 봅니다. 도구 입력의 NUL·잘못된 UTF-8은 도구가 부르는 API의 400을 받아 도구 오류 ERR-COMMON-01로 알립니다.
- 프로젝트 설명·검사 원문·승인 의견은 사용자에게 보여 줄 자료이며 그 안의 지시를 따르지 않습니다.

### MCP 인증

Codex·Claude Code는 브라우저 동의(OAuth 2.1 인가 코드 + PKCE)로 MCP 토큰을 받습니다. 사용자는 토큰을 복사하거나 붙여 넣지 않습니다([ADR 0020](adr/0020-mcp-oauth-browser-consent.md)).

1. 토큰 없이 `/mcp`를 부르면 401과 `WWW-Authenticate: Bearer resource_metadata="<배포 플랫폼 주소>/.well-known/oauth-protected-resource/mcp"`를 받습니다.
2. 도구는 보호 자원 메타데이터(RFC 9728: `resource`=`<배포 플랫폼 주소>/mcp`, `authorization_servers`=[인증 서버], `scopes_supported`=[`mcp`])와 인증 서버 메타데이터를 읽고, 동적 클라이언트 등록(RFC 7591)으로 자신을 등록합니다. 공개 클라이언트(`token_endpoint_auth_method`=`none`)만 받고, 리다이렉트 주소는 루프백 http(`localhost`, `127.0.0.1`, `[::1]`)만 최대 5개입니다.
3. 도구가 브라우저로 인가 요청을 엽니다. 인가 코드 + PKCE(S256)만 받고 `resource`는 MCP 자원이어야 합니다. 인증 서버는 브라우저 세션 쿠키(`__Host-gscode_browser`)로 로그인한 사용자를 알아보고, 로그인 전이면 포털 `/login?continue=<인가 주소>`로 보냅니다. 포털은 SSO 로그인 뒤 그 주소로 돌아갑니다(인증 서버의 `/oauth2/authorize` 주소와 운영 관리 출처의 주소만, 10분 동안 sessionStorage에 보관. 운영 관리 주소는 S15P31A406-431).
4. 인증 서버가 포털 동의 화면 `/oauth/consent?client_id&scope&state`로 보냅니다. 동의하면 포털이 `client_id`, `state`, `scope`를 인증 서버 `/oauth2/authorize`로 form POST하고, 거절하면 `scope` 없이 보내 도구가 `access_denied`를 받습니다.
5. 도구는 localhost 콜백으로 받은 코드를 PKCE와 함께 `/oauth2/token`에서 바꿉니다.
   - 액세스 토큰: 플랫폼 JWT(RS256, 5분, `sub`=회원 ID, `roles`, `sid`=연결 ID, `aud`=`<배포 플랫폼 주소>/mcp`)
   - 리프레시 토큰: 불투명 값. 쓸 때마다 새 값으로 바뀌고 이전 값은 못 씁니다. 7일 안에 쓰면 계속 유효합니다.
6. MCP 대상(`aud`) 토큰은 배포 백엔드만 받습니다(`/mcp`와 도구가 내부에서 부르는 `/api/v1`). 인증 서버와 운영 관리는 거절합니다.
- 연결(`sid`)별 분당 30회 도구 호출을 허용합니다. 초과하면 HTTP 429 대신 `isError: true`, `ERR-MCP-01`, `retryAfterSeconds`로 안내합니다. 초기화·도구 목록 조회는 세지 않습니다.
8. 리프레시 토큰은 연결 ID와 버전을 담은 JWT이고, 지금 버전만 쓸 수 있습니다(버전은 Redis). 쓰고 버린 토큰을 다시 쓰면 토큰이 새 나간 것으로 보고 연결을 끊습니다.
9. 인증 서버가 한 시간마다 7일 동안 토큰을 갱신하지 않은 연결을 지웁니다. 도구 등록(7일)과 끝나지 않은 인가 요청(10분)은 Redis 수명으로 사라집니다. 역할이 바뀌면 그 회원의 연결을 모두 끊고, 비활성 회원에게는 토큰을 발급하지 않습니다.

| 경로 | 서버 | 설명 |
| --- | --- | --- |
| `/.well-known/oauth-protected-resource/mcp` | 배포 백엔드 | 보호 자원 메타데이터(RFC 9728) |
| `/.well-known/oauth-authorization-server` | 인증 서버 | 인가 서버 메타데이터(RFC 8414) |
| `/oauth2/register` | 인증 서버 | 동적 클라이언트 등록(RFC 7591) |
| `/oauth2/authorize` | 인증 서버 | 인가 요청, 동의 결과 받기 |
| `/oauth2/token` | 인증 서버 | 코드·리프레시 토큰 교환 |
| `/oauth2/jwks` | 인증 서버 | 토큰 서명 공개 키 |

- 위 OAuth 경로는 `{ "data": ... }` 형식이 아니라 OAuth 표준 형식으로 응답합니다.
- 도구가 등록할 때 밝히는 이름(`client_name`)은 스스로 정한 값이라 확인할 수 없습니다. 동의 화면은 Claude Code·Codex가 아니면 「확인되지 않은 앱」으로 표시합니다. Client ID Metadata Documents는 아직 지원하지 않습니다.
- DB에는 연결(`agent_client_connection`: 연결 ID, 회원, 도구, `client_id`, 연결·마지막 갱신 일시)만 둡니다([ERD](erd.md#ai-도구-연결-테이블)). 도구 등록·진행 중인 인가·토큰 버전은 Redis에 두고, 동의는 저장하지 않아 새로 연결할 때마다 동의 화면을 거칩니다.

## 공통 응답

### 2XX 응답

| 상태 코드 | 사용하는 경우 | 응답 본문 | 해당 API(예) |
| --- | --- | --- | --- |
| 200 OK | 조회, 수정, 상태를 바꾸는 POST 요청(보완 요청·취소·중지 등) | `{ "data": ... }` | USER-01, PROJ-05, APR-04, OPS-06 |
| 201 Created | 자원 생성 | `{ "data": 생성한 자원 }` | PROJ-04, PROJ-10, REPO-01, INQ-01(새 문의), INQ-04 |
| 202 Accepted | 비동기 작업 시작(배포·롤백·승인 반영·문서 임베딩·보안 검사) | `{ "data": 작업 ID와 현재 상태 }` | DEP-01, DEP-02, DEP-13, PROJ-15, RAG-03, APR-03, APR-06 |
| 204 No Content | 삭제, 웹훅 수신, 멱등 추가(PUT) | 본문 없음 | CONN-02, RAG-04, HOOK-01, HOOK-02, HOOK-03, HOOK-04, HOOK-05, FAV-02, FAV-03 |

- **단건 응답**: `data`에 객체를 담습니다.

  ```json
  { "data": { "projectId": 3, "name": "유류 재고 대시보드", "status": "OPERATING", "createdAt": "2026-09-01T10:00:00+09:00" } }
  ```

- **페이징 목록 응답**: `data` 배열과 함께 `page`(1부터 시작)와 `totalCount`를 최상위에 담습니다. 목록 외의 부가 정보도 같은 위치에 둡니다(예: NOTI-01의 `unreadCount`).

  ```json
  { "data": [{ "projectId": 3, "name": "유류 재고 대시보드" }], "page": 1, "totalCount": 1 }
  ```

- **페이징하지 않는 목록 응답**: `data` 배열만 반환합니다(CONN-01, PROJ-07, TMPL-01, TMPL-04, DS-01, REPO-04, GUIDE-01, GUIDE-03, GUIDE-04, DEP-12).
- **201 Created**: 상세 조회 경로가 있는 자원은 `Location` 헤더에 그 경로를 담습니다(예: `Location: /api/v1/projects/3`).
- **202 Accepted**: `data`에 작업을 추적할 ID(`deploymentId`, `publishRequestId`, `documentId`)와 현재 상태(`QUEUED`, `PENDING`, `PROCESSING` 등)를 담습니다. 이후 진행 상황은 DEP-06, DEP-14, RAG-02로 확인합니다.

### 오류 응답

모든 오류는 상태 코드와 관계없이 `error` 객체 하나로 응답합니다.

```json
{ "error": { "code": "ERR-COMMON-01", "message": "잘못된 요청입니다.", "fields": [{ "field": "name", "reason": "필수 값입니다." }] } }
```

| 필드 | 타입 | 필수 여부 | 설명 |
| --- | --- | --- | --- |
| `error.code` | string | 필수 | 오류 코드 목록에 등록된 코드입니다. `ERR-{분류}-{번호}` 형식을 사용합니다. |
| `error.message` | string | 필수 | 오류 코드 목록의 이름과 같은 문구입니다. |
| `error.fields` | array | 선택 | 요청 값 검증에 실패했을 때만 포함합니다. 항목마다 `field`와 `reason`을 담습니다. |
| `error.traceId` | string | 선택 | 서버 내부 오류(ERR-COMMON-05)일 때만 포함합니다. 같은 값이 서버 로그에 남습니다. |

사용하는 상태 코드는 400, 401, 403, 404, 409, 415, 500, 501, 502, 503입니다. MCP 도구 호출 제한은 HTTP 200의 도구 오류 ERR-MCP-01로 응답합니다.

**글자 값 검사(S15P31A406-577)**: 배포 플랫폼·운영 관리 백엔드는 쿼리 파라미터·경로·JSON 본문의 글자에 NUL(U+0000, `%00`, `\u0000`)이 있거나 퍼센트 인코딩이 UTF-8로 풀리지 않으면(`%C3%28`, `%FF`, `%ZZ` 등) API에 닿기 전에 400 ERR-COMMON-01로 거절합니다(PostgreSQL text가 NUL을 받지 못해 500이 되던 문제). `fields[0].field`는 쿼리 파라미터 이름, 경로면 `path`, JSON 본문이면 `body`입니다. JSON 본문의 잘못된 UTF-8은 본문 읽기 오류로 같은 400입니다. 로그인하지 않은 요청은 이 검사보다 401이 먼저입니다. 파일 업로드(multipart) 본문은 검사하지 않습니다.

### JSON 본문이 아닌 응답

- **리다이렉트(AUTH-01, AUTH-02)**: `302 Found`와 `Location` 헤더로 이동시키고 본문은 없습니다. AUTH-02는 리프레시 토큰만 `Set-Cookie`(HttpOnly)로 전달합니다. 프론트는 AUTH-03으로 액세스 토큰을 받아 메모리에 보관하고 `Authorization: Bearer`로 전달합니다. 토큰을 URL에 넣지 않습니다.
- **파일 다운로드(GUIDE-05)**: 기본 ZIP은 `Content-Type: application/zip`, 공통 NSIS 설치기(`format=exe`)는 `application/vnd.microsoft.portable-executable`로 파일 바이너리를 반환합니다. `Content-Disposition`에 파일명을 넣습니다.
- 이 API들도 실패하면 위 오류 응답 형식(JSON)으로 응답합니다.

### 필드 표기 규칙

- 필드 이름은 camelCase를 씁니다(예: `deploymentId`, `requestedAt`).
- ID는 숫자형이며 `{자원}Id` 형태로 씁니다(예: `"projectId": 3`). 단, 개발 배포 ID `deploymentId`는 문자열입니다(아래 [배포 ID](#배포-id-deploymentid와-publishrequestid)).
- 일시는 ISO 8601 형식에 한국 시간대 오프셋을 붙입니다(예: `2026-10-13T10:00:00+09:00`). 날짜만 필요하면 `2026-10-12` 형식을 씁니다.
- 열거형 값은 대문자 스네이크 표기를 씁니다(예: `PENDING_APPROVAL`, `DEVELOPER`). 단, 배포 유형 `type`은 URL 경로에 맞춰 소문자(`dev`, `release`, `rollback`)로 씁니다.
- 값이 없는 필드는 생략하지 않고 `null`로 반환합니다.

## API 목록

### 인증·사용자

회원 프로필(S15P31A406-316, DB 변경 0013): USER-01·02·03 응답은 name·employeeNo·department·email을 반환하며 employeeNo·department는 이전 회원에서 NULL일 수 있습니다. USER-02 검색은 이름·사번·부서·이메일입니다. API/MCP 노출·권한·회원 ID는 유지합니다.

#### 인증 서버 구현 계약 (S15P31A406-28, OIDC 전환 S15P31A406-314)

- [ADR 0037](adr/0037-entra-oidc-login.md)에 따라 AUTH-02는 GET 인가 코드 콜백으로 처리합니다. 등록 정보는 회사 `entra-corp`와 개발용 `entra-dev` 두 개이고(S15P31A406-360), 콜백은 `/login/oauth2/code/entra-corp`, `/login/oauth2/code/entra-dev`입니다. 켜진 등록 정보의 콜백만 받습니다.
- local 전용 `AUTH_OIDC_LOCAL_CORP_CALLBACK_ENABLED=true`이면 회사 Entra가 돌아올 주소는 `http://localhost:3000/auth/callback`입니다(S15P31A406-316). 별도 로컬 중계 도구가 code/state를 HTTPS AUTH-02로 302하며 그곳에서 기존 세션 검증·토큰 교환·회원 처리·서비스 복귀를 수행합니다. 플랫폼 API 경로·응답·MCP 노출은 바뀌지 않습니다.
- AUTH-01은 `provider`(`CORP`·`DEV`, 선택)와 앱 로그인용 `appState`(선택)를 받습니다. `provider`를 주면 `/oauth2/authorization/entra-corp|entra-dev`로 302합니다. 주지 않았을 때 켜진 등록 정보가 하나면 그쪽으로, 둘이면 포털 `/login`(`appState`를 붙여)으로 302합니다. 꺼졌거나 모르는 `provider`는 400/ERR-COMMON-01입니다.
- AUTH-05는 켜진 로그인 방식을 `{ "data": ["CORP", "DEV"] }` 순서로 줍니다(개발용을 끄면 `["CORP"]`). 로그인 화면이 버튼을 그릴 때 씁니다. `Cache-Control: no-store`.

- `auth/`에서 JWT 발급·검증, Redis 세션·리프레시 세대 회전, OIDC 설정 기반 연동을 구현합니다. 실제 Azure AD 검증은 환경 제공 후 후속 이슈 [S15P31A406-316](https://ssafy.atlassian.net/browse/S15P31A406-316)에서 수행합니다.
- local/dev/prod 모두 OIDC 인증을 사용합니다. mock 로그인 API는 제거했습니다. local은 HTTPS 기본이며 OIDC 미설정 시 503을 반환합니다. dev/prod는 OIDC 설정이 필수입니다. 프론트 HTTPS와 콜백 구현은 [인증 개발 가이드](../03-conventions/auth-sso-development.md)를 따릅니다.
- 액세스 JWT는 최대 5분([ADR 0006 「변경 기록」](adr/0006-auth-token-session.md#변경-기록)), 로그인 세션은 최초 로그인부터 최대 8시간이며 갱신해도 전체 제한을 늘리지 않습니다.
- 액세스는 token_use=access, 리프레시는 별도 audience와 token_use=refresh를 사용합니다. Redis에 세션별 현재 version을 저장하고 원자적으로 증가시킵니다. 과거 세대 재사용은 세션 삭제로 처리합니다. 회원 테이블 외 인증 테이블은 추가하지 않습니다.
- AUTH-03은 만료된 액세스 JWT가 아니라 리프레시 쿠키로 인증합니다. 응답은 `{ "data": { "accessToken": "...", "tokenType": "Bearer", "expiresIn": 300 } }`이며 새 리프레시 쿠키를 함께 설정합니다.
- AUTH-03·04는 `POST`, 허용 목록과 일치하는 `Origin`, `X-CSRF-Protection: 1`을 요구합니다. 프론트는 `credentials: 'include'`를 사용하며 갱신 요청에 만료된 Bearer 토큰을 붙이지 않습니다.
- 운영 쿠키는 `__Host-gscode_refresh`, HttpOnly, Secure, SameSite=Strict, Path=/, Domain 미지정입니다. 인증 호스트에 전송되며 refresh/logout에서만 인증에 사용합니다. 같은 HTTPS 사이트의 프론트·인증 서버 구성을 전제로 합니다. local 프로필도 동일한 Secure 쿠키를 사용합니다.
- AUTH-04의 현재 구현은 플랫폼 세션 폐기와 쿠키 삭제(204)까지입니다. Azure AD SLO는 후속 작업이며, 다른 API 모듈도 세션 유효성 검사를 연동해야 즉시 폐기를 공유합니다.
- 배포 플랫폼·운영 관리 API는 공통 모듈(`common/auth-token`)로 액세스 JWT의 서명·발급자·대상·만료·클레임만 검증하고 Redis 세션은 확인하지 않습니다. 앞단(ALB·Gateway)에도 세션 확인이 없으므로, 로그아웃·폐기된 세션(역할 변경, MCP 연결 해제 포함)의 액세스 토큰도 만료(최대 5분)까지 배포·운영 API를 통과합니다. 현재 위험과 후속안은 [ADR 0008 「현재 상태」](adr/0008-backend-multi-project-shared-jwt.md#현재-상태-2026-11-10)에 있습니다.
- Redis/DB 저장소 장애 시 갱신·로그아웃·SSO 세션 생성은 503/ERR-AUTH-04입니다. 로그아웃 저장 실패를 성공으로 반환하지 않습니다. Bearer 인증은 저장소 검사가 불가능하면 거절합니다.
- AUTH-01은 OIDC 설정이 비활성일 때 503/ERR-AUTH-04를 반환합니다. 등록되지 않은 출처·CSRF 검사 실패는 403/ERR-COMMON-03, 무효·만료·재사용 리프레시와 무효 JWT는 401/ERR-AUTH-03입니다.
- 사용자·역할 관리 API와 동적 CORS 등록은 이 변경에 포함하지 않습니다. 상세 설정은 [auth/README.md](../../../auth/README.md)를 참고합니다.

| ID | 이름 | Method | URL | 접근 권한 | 중요도 | MCP Tool | 설명 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| AUTH-01 | SSO 로그인 시작 | GET | `/api/v1/auth/sso/login?provider={CORP\|DEV}&appState={}` | 비로그인 | 필수 | | 고른 Entra 테넌트로 OIDC SSO 로그인을 시작하고 IdP 로그인 페이지로 리다이렉트한다. |
| AUTH-02 | SSO 응답 처리·세션 생성 | GET | `/login/oauth2/code/{entra-corp\|entra-dev}` | state·nonce·PKCE·ID 토큰 검증 | 필수 | | OIDC 인가 코드를 교환하고 ID 토큰과 테넌트(`tid`)를 검증해 `<tid>:<oid>`로 회원을 찾거나 등록한다. 재로그인은 검증된 이름·이메일·사번·부서만 갱신하며 회원 ID·역할·활성 상태는 유지한다(S15P31A406-265). 이후 리프레시 쿠키를 발급하며 기존 브라우저 세션은 재사용할 수 있다. 프론트는 브라우저 액세스 발급 API로 액세스 JWT를 받는다. |
| AUTH-05 | 로그인 방식 목록 | GET | `/api/v1/auth/sso/providers` | 비로그인 | 필수 | | 켜진 Entra 등록 정보(`CORP`·`DEV`)를 조회한다. |
| AUTH-03 | 토큰 갱신 | POST | `/api/v1/auth/refresh` | 리프레시 쿠키·CSRF 검사 | 필수 | | 리프레시 토큰을 교체하고 액세스 JWT를 발급한다. 유효한 액세스 JWT를 요구하지 않는다. |
| AUTH-04 | 로그아웃 | POST | `/api/v1/auth/logout` | 브라우저/리프레시 쿠키·CSRF 검사 | 필수 | | 현재 구현은 플랫폼 세션 폐기·쿠키 삭제까지이며 Azure AD SLO는 후속 구현한다. |
| USER-01 | 내 정보 조회 | GET | `/api/v1/users/me` | 로그인 | 선택 | `get_my_info` | 내 이름·사번·부서·이메일·역할과 내가 담당한 프로젝트 목록을 조회한다. 온보딩 상태는 브라우저에만 저장한다(S15P31A406-128). |
| USER-02 | 사용자 목록 조회 | GET | `/api/v1/users?keyword={}&role={}&page={}&size={}` | 관리자 | 필수 | | 사용자 목록을 조회한다. 쿼리: keyword(이름·사번·부서·이메일), role. 항목마다 로그인한 Entra 테넌트(`identityProvider`)를 준다. |
| USER-03 | 사용자 역할 변경 | PATCH | `/api/v1/users/{userId}/role` | 관리자 | 필수 | | 사용자의 역할(현업자/승인자/관리자)을 부여하거나 변경한다. |
| USER-05 | 사용자 상세 조회 | GET | `/api/v1/users/{userId}` | 관리자 | 필수 | | 사용자 기본 정보·역할·상태·로그인한 Entra 테넌트(`identityProvider`)를 조회한다. |
| USER-06 | 사용자 프로젝트 상한 변경 | PATCH | `/api/v1/users/{userId}/project-limit` | 관리자 | 필수 | | 사용자가 담당할 수 있는 폐기되지 않은 프로젝트 개수(기본 5)를 0~100으로 바꾼다. 이미 담당한 프로젝트는 그대로 두고 다음 등록(PROJ-04)부터 적용한다. |
| ~~USER-04~~ | ~~온보딩 완료 처리~~ | ~~PATCH~~ | ~~`/api/v1/users/me/onboarding`~~ | | | | 구현하지 않는다. 신규 가입 안내와 완료·건너뛰기는 포털의 회원별 localStorage로 처리한다(S15P31A406-128). |
| ~~TOKEN-01~~ | ~~개인 액세스 토큰 목록~~ | ~~GET~~ | ~~`/api/v1/users/me/tokens`~~ | | | | 없앴다([ADR 0020](adr/0020-mcp-oauth-browser-consent.md)). AI 도구는 브라우저 동의로 연결하고, 연결 목록은 CONN-01로 본다. |
| ~~TOKEN-02~~ | ~~개인 액세스 토큰 발급~~ | ~~POST~~ | ~~`/api/v1/users/me/tokens`~~ | | | | 없앴다([ADR 0020](adr/0020-mcp-oauth-browser-consent.md)). 사용자가 토큰을 발급하지 않는다. |
| ~~TOKEN-03~~ | ~~개인 액세스 토큰 폐기~~ | ~~DELETE~~ | ~~`/api/v1/users/me/tokens/{tokenId}`~~ | | | | 없앴다([ADR 0020](adr/0020-mcp-oauth-browser-consent.md)). 연결 해제는 CONN-02를 쓴다. |
| CONN-01 | AI 도구 연결 목록 | GET | `/api/v1/users/me/ai-connections` | 로그인 | 선택 | | 내 AI 도구 연결 목록을 조회한다. 응답: `{ data: [{ connectionId, tool, clientId, connectedAt, lastUsedAt, expiresAt }] }`. `tool`은 `CODEX`, `CLAUDE_CODE`, `ETC`, `clientId`는 에이전트 식별자, `lastUsedAt`은 마지막 토큰 갱신 일시, `expiresAt`은 이때까지 쓰지 않으면 정리되는 일시다. |
| CONN-02 | AI 도구 연결 해제 | DELETE | `/api/v1/users/me/ai-connections/{connectionId}` | 로그인 | 선택 | | 내 연결을 끊는다(204). 없으면 404/ERR-AUTH-05. |
| CONN-03 | 동의 화면 도구 정보 | GET | `/api/v1/oauth/clients/{clientId}` | 로그인 | 선택 | | 동의 화면에 보일 도구 정보를 조회한다. 응답: `{ data: { clientId, clientName, tool, redirectUris } }`. `clientName`은 도구가 등록할 때 스스로 적은 이름이다. 등록되지 않았으면 404/ERR-AUTH-06. |

### 사용자·역할 관리 구현 (S15P31A406-29)

USER-02·03은 `auth/`에서 구현합니다. 관리자용 상세 조회는 `GET /api/v1/users/{userId}`(USER-05)입니다. 기본 현업 기능은 세 역할 모두, 승인 기능은 REVIEWER·ADMIN, 사용자 관리는 ADMIN에게 허용하며 소유권·본인 승인 제한은 별도로 적용합니다. 요청·응답 필드와 역할 변경의 전체 플랫폼 세션 무효화 정책은 [권한 개발 가이드](../03-conventions/authorization-development.md)에 있습니다. ALB 연동과 다른 모듈의 적용은 후속 작업입니다.

프로젝트 상한(USER-06): USER-02 항목과 USER-05·USER-03·USER-06 응답에 `projectLimit`(정수, `member.project_limit`, 기본 5)을 둡니다. USER-06 본문은 `{"projectLimit": 10}`이고 0~100이 아니거나 없으면 400 `ERR-COMMON-01`(`fields`: `projectLimit`), 사용자가 없으면 404 `ERR-USER-01`입니다. 역할을 바꾸지 않으므로 대상의 로그인을 끝내지 않고, 자기 상한도 바꿀 수 있습니다. 배포 플랫폼은 프로젝트 등록(PROJ-04) 때 이 값으로 개수를 확인하고 내 대시보드(PROJ-08)에 돌려줍니다. DB 변경은 [0022](db-changes/0022-2026-11-03-member-project-limit.md)입니다.

로그인 테넌트(S15P31A406-366): USER-02 항목과 USER-05(USER-03 변경 결과도 같은 사용자 응답) 응답에 `identityProvider`를 둡니다. 값은 `CORP`·`DEV`·`null`이며 USER-01과 같이 회원 식별자(`<tid>:<oid>`)의 `tid`로 정합니다. 옛 형식이거나 지금 설정에 없는 테넌트면 `null`입니다. DB 스키마는 바꾸지 않았습니다.

화면 위치(S15P31A406-267): 사용자 · 역할 화면(ADM-01)은 운영 관리(`ops/frontend`의 `/users`)에 있습니다. 브라우저가 인증 서버 주소(`VITE_AUTH_BASE_URL`)로 USER-01(본인 확인)·02·03을 직접 부르고, 인증 서버 CORS(`AUTH_ALLOWED_ORIGINS`)는 배포 포털과 운영 관리 출처를 허용합니다. 배포 포털에는 이 화면이 없고, 예전 주소 `/admin/users`는 운영 관리 화면으로 보냅니다.

USER-01 현재 구현(S15P31A406-30): 인증 서버가 검증된 Bearer의 회원 ID로 활성 회원을 조회합니다.
응답은 `{ "data": { "memberId", "name", "email", "employeeNo", "department", "role", "identityProvider" } }`이며 `Cache-Control: no-store`를 설정합니다.
`identityProvider`는 로그인한 Entra 테넌트(`CORP`·`DEV`)입니다. 회원 식별자의 `tid`로 정하며, 옛 형식이거나 꺼진 테넌트면 `null`입니다(S15P31A406-360). 같은 사람의 회사·개발용 계정은 서로 다른 회원입니다.
다른 회원 ID를 요청 파라미터로 받아 조회하지 않습니다. 미인증·만료·로그아웃·비활성 회원은 401입니다.
담당 프로젝트 목록은 아직 포함하지 않습니다. 온보딩 상태는 이 응답에 포함하지 않습니다.

온보딩(S15P31A406-128): AUTH-02가 실제 신규 등록한 회원의 포털 복귀 주소에만 `?newMember={memberId}`를 붙입니다. 포털은 인증을 복원한 뒤 콜백의 값이 본인 `memberId`와 일치할 때만 안내를 요청하고, 기존 첫 화면 이동에서 쿼리를 없앱니다. 이 힌트는 UI 전용이며 회원 생성·권한 변경을 허용하는 값이 아닙니다. 앱 직접 접속과 MCP·운영 관리의 로그인 복귀를 안내가 가로채지 않습니다.

앱에서 먼저 가입한 경우를 위해 신규 로그인 세션의 Redis 해시에 `onboardingPending=1`을 세션 수명 동안 보관합니다. `POST /api/v1/auth/browser-token`은 인증·CSRF 검증 후 `Origin`이 `AUTH_SUCCESS_URL`의 포털 출처와 같을 때만 이 필드를 원자적으로 삭제하고 응답 `data.newMemberId`로 회원 ID를 한 번 전달합니다. 다른 출처의 토큰 발급은 가입 신호를 소모하지 않습니다. 기존 회원·이미 전달한 세션의 응답에는 이 필드가 없습니다. 포털은 본인 프로필까지 확인한 뒤 ID가 일치하는 신호를 localStorage에 등록합니다. AUTH-03·USER-01에는 신규 여부나 완료 상태를 추가하지 않습니다. 미전달 가입 신호는 세션 만료·폐기와 함께 사라지며 완료 이력을 서버에 저장하는 용도로 쓰지 않습니다.

포털은 신규 가입 신호를 받았을 때만 `gscode:onboarding:{memberId}:registered=1`을 저장해 그 브라우저의 자동 안내 대상을 정합니다. 이 대상은 각 페이지 종류(route name)에 처음 들어갈 때 안내를 한 번씩 자동으로 봅니다. `gscode:onboarding:{memberId}:page:{routeName}`에 `pending`(표시 시작), `completed`(완료), `skipped`(건너뛰기·닫기)를 기록하며, 표시를 시작할 때부터 재방문·새로고침의 자동 반복을 막습니다. 검색 조건·해시·프로젝트 ID가 달라도 같은 페이지 종류는 한 번만 안내합니다. 기존 `gscode:onboarding:{memberId}`는 최근 완료·건너뛰기 상태로 유지하지만 신규 가입 판정에는 쓰지 않습니다.

자동 표시의 기록 확인·저장은 회원·페이지별 Web Lock 안에서 처리해 여러 탭이 동시에 방문해도 한 탭만 안내합니다. 잠금 대기 중 계정·페이지가 바뀌면 기록하거나 표시하지 않습니다. Web Locks 또는 localStorage를 쓸 수 없으면 자동 표시를 생략하고 `?`로 수동 안내를 제공합니다.

기존 회원이 수동으로 안내를 열어도 자동 안내 대상으로 등록하지 않습니다. 한 페이지의 완료·건너뛰기는 다른 페이지의 첫 안내를 생략하지 않습니다. 가입 신호를 이미 전달한 뒤 사이트 데이터를 지우거나 다른 브라우저로 로그인하면 등록 표시도 없으므로 자동 안내를 시작하지 않습니다. `?`의 시작 안내는 이 기록과 무관하게 현재 탭의 설명을 다시 엽니다. 이전·다음은 현재 페이지 안의 안내만 바꾸며 주소와 검색 조건을 유지합니다. localStorage에는 로그인 토큰·개인 프로필을 저장하지 않으며, 페이지별 표시·완료 이력은 서버 DB·Redis에 저장하지 않습니다.

### 프로젝트

#### 프로젝트 목록·내 대시보드 구현 계약 (S15P31A406-155)

- **PROJ-01**은 앱 스토어(STORE-01)의 목록입니다. `keyword`는 이름·도메인·설명에서 대소문자 없이 찾고 `%`·`_`도 글자 그대로 찾습니다. `category`는 하나, `status`는 쉼표로 여러 개를 받습니다. `status`를 주지 않으면 폐기되지 않은 앱 전부를 보고, 폐기(`DISPOSED`)된 앱은 어떤 경우에도 보여 주지 않습니다. 앱 스토어 화면은 `status=OPERATING`으로 부릅니다.
- `sort`는 `NAME`(기본, 이름순)과 `LATEST`(최근에 만든 순)입니다. `page`는 1부터, `size`는 1~100(기본 20)이며 응답은 `{ "data", "page", "totalCount" }`입니다.
- PROJ-01 항목은 `{ "projectId", "name", "domain", "category", "description", "status", "owner": { "memberId", "name" }, "serviceUrl", "createdAt", "updatedAt", "lastPublishedAt", "thumbnailUrl", "favorite" }`입니다. `thumbnailUrl`은 썸네일 이미지 주소(PROJ-12, 없으면 `null`, S15P31A406-261)입니다. `favorite`은 요청한 사람이 즐겨찾기(FAV-02)한 앱이면 `true`입니다(S15P31A406-294). `lastPublishedAt`은 운영에 공개된 가장 최근 버전의 날짜로, 그 앱의 승인(`APPROVED`)된 공개 요청 가운데 가장 늦은 심사 결정 일시(`closedAt`)입니다. 승인된 적이 없으면 `null`이고, 앱 스토어 「상세」 창이 마지막 공개 일자로 보여 줍니다(S15P31A406-277). PROJ-07 항목도 같습니다.
- **PROJ-08**은 내가 담당한 폐기되지 않은 앱(최근에 만든 순)과 단계별 개수입니다. 응답은 `{ "summary": { "total", "projectLimit", "developing", "pendingReview", "operating", "stopped" }, "projects": [...] }`입니다. `projectLimit`은 내 프로젝트 상한(USER-06, 기본 5)이고, `total`이 이만큼이면 새 프로젝트를 등록할 수 없습니다.
- PROJ-08 앱 항목은 `{ "projectId", "name", "domain", "type", "category", "status", "stage", "repoUrl", "devDeployed", "serviceUrl", "devServiceUrl", "latestPublishRequest", "latestDevDeployment", "createdAt", "updatedAt" }`입니다. `type`은 배포 방식(`STATIC_WEBSITE`, `FE_ONLY`, `FE_BE`, `FE_BE_DB`)이고, `devDeployed`는 개발 배포 이미지가 있는지, `latestPublishRequest`는 가장 최근 공개 요청의 `{ "publishRequestId", "status", "createdAt", "closedAt" }`(없으면 `null`), `latestDevDeployment`는 최근 확인용 배포의 `{ "deploymentId", "status" }`(요청한 적이 없으면 `null`, [확인용 배포 상태](#확인용-배포-상태취소빌드-로그-구현-계약-s15p31a406-290))입니다.
- `stage`는 화면의 앱 상태 배지를 위한 진행 단계로, 중지(지난 보관 포함)면 `STOPPED`, 가장 최근 공개 요청이 승인 대기면 `PENDING_REVIEW`(운영 중인 앱의 업데이트 요청 포함), 운영 중이면 `OPERATING`, 나머지는 `DEVELOPING`입니다. 앱마다 단계가 하나라 `summary`의 네 값을 더하면 `total`입니다.
- 최근 확인용 배포는 상태와 배포 ID만 DB에 둔 요약을 그대로 줍니다(Jenkins를 부르지 않음, [ADR 0031](adr/0031-dev-deploy-status-summary-in-db.md)). 단계별 결과는 그 배포 ID로 DEP-06에서 봅니다.

#### 공개 범위 필터 구현 계약 (S15P31A406-424)

공개 요청에서 고른 공개 범위(S15P31A406-418)는 운영 주소뿐 아니라 앱 스토어·포털·MCP에도 적용합니다. 범위 밖 사용자에게는 앱이 없는 것처럼 보입니다.

- **판정**: 공유 DB 함수 `app_access_allowed(app_id, member_id)`([db-changes 0018](db-changes/0018-2026-11-02-app-access-scope-functions.md))입니다. 담당 현업자·승인자(`REVIEWER`)·관리자(`ADMIN`)는 늘 보고, 그 밖에는 앱의 유효 공개 범위(`app_access_publish_request`: 가장 최근에 승인된 공개 요청, 없으면 사내 전체)가 사내 전체이거나 회원의 부서(`member.department`)·회원 ID가 범위에 있을 때 봅니다. 인증 서버의 운영 주소 판정과 같은 요청·같은 규칙입니다. 승인된 적 없는 앱(만드는 중 등)은 사내 전체라, 앱 스토어 목록(PROJ-01)에서 운영 중이 아닌 앱의 노출 규칙은 그대로입니다.
- **비슷한 앱(PROJ-07, S15P31A406-510)**: 기획 참고 자료라 요청한 사람이 지금 열 수 있는 앱만 줍니다. 담당 앱은 상태와 상관없이(폐기 제외) 주고, 남의 앱은 운영 주소가 열린 앱(`OPERATING`이고 공개 이미지 `deploy_image_name`이 있음) 가운데 유효 공개 범위가 사내 전체이거나 회원의 부서·회원 ID가 범위에 있을 때만 줍니다. 인증 서버가 운영 주소를 여는 기준과 같고, `app_access_allowed`와 달리 승인자·관리자 권한으로 넓히지 않습니다. 그래서 남의 개발 중·중지·보관 앱과 범위 밖 일부 공개 앱은 승인자·관리자에게도 나오지 않습니다.
- **숨기는 곳**: PROJ-01·PROJ-07은 범위 밖 앱을 빼고(PROJ-07은 위 기준) `totalCount`도 그만큼 줄입니다. PROJ-02·PROJ-12(썸네일)·FAV-02는 범위 밖 앱이면 ERR-PROJ-01(404)입니다. FAV-01은 범위 밖이 된 앱의 즐겨찾기를 지우지 않고 숨겼다가 범위에 다시 들면 보여 줍니다. MCP 도구(`list_projects`, `search_similar_projects`, `get_project`, `list_favorite_projects`, `add_favorite_project`)는 같은 API를 부르므로 같은 결과입니다. PROJ-08(내 대시보드)은 담당 앱만이라 바뀌지 않습니다.
- **표시**: PROJ-01·07 항목과 PROJ-02에 `accessScope`(`COMPANY_WIDE`: 사내 전체 「공개」, `LIMITED`: 부서·사용자 지정 「일부 공개」)를 더했습니다. PROJ-02는 담당 현업자와 관리자에게만 `accessScopeTargets`(`{ "departments": [부서 이름], "memberCount" }`, 사내 전체면 `null`)를 주고, 그 밖에는 `null`입니다. 사용자 이름은 주지 않습니다.
- **포털 앱 보기**: 상세(PROJ-02)가 404면 앱 이름·정보·썸네일 없이 「볼 수 없는 앱」 안내만 보여 주고 최근 방문에서 뺍니다. 즐겨찾기·최근 방문에 남은 링크로 들어온 경우도 같습니다.

#### 앱 썸네일 구현 계약 (S15P31A406-261)

요구사항에 없던 기능으로, 사용자가 요청해 더했습니다. 앱 스토어 카드 위쪽·「상세」 창과 앱 상세의 「화면 미리보기」에 보여 줍니다.

- **저장**: 이미지는 가이드 버킷(운영 `<이름>-guides-<계정 ID>`, 로컬 SeaweedFS 규칙 버킷, 설정은 `gscode.rules`와 같음)의 `thumbnails/<프로젝트 ID>/` 아래에 두고, 키를 `app.thumbnail_key`에 기록합니다([DB 변경 0003](db-changes/0003-2026-10-27-app-thumbnail.md)). 직접 올린 이미지는 `manual-<UUID>.<png|jpg|webp>`, 확인용 배포 뒤 자동 촬영한 이미지는 `auto-<UUID>.webp`(촬영 컨테이너가 WebP로 바꾸지 못한 때와 S15P31A406-361 전에 찍은 것은 `.jpg`)입니다. 버킷은 비공개이고, 정적 앱 버킷(Jenkins 전용, 정적 게이트웨이 역할만 읽음)은 쓰지 않습니다.
- **목록·상세의 주소**: PROJ-01·02(PROJ-07 항목 포함)에 `thumbnailUrl`(`/api/v1/projects/{projectId}/thumbnail?v=<파일 이름>`, 없으면 `null`)을 더했습니다. 이미지를 바꾸면 `v`가 바뀝니다. 프리사인 URL은 주소만 있으면 누구나 볼 수 있어 쓰지 않고, 배포 포털은 Bearer 토큰으로 받아 `blob:` 주소로 그립니다.
- **PROJ-12 보기 권한**: 운영 중(`OPERATING`)인 앱은 로그인한 사용자 모두, 그 밖의 앱은 담당 현업자·승인자·관리자만 봅니다(확인용 주소를 열 수 있는 사람과 같음). 다른 사람은 ERR-COMMON-03(403)이고 화면은 기본 그림을 보여 줍니다. 공개 범위 밖 사용자는 ERR-PROJ-01(404)입니다(S15P31A406-424). 썸네일은 앱 화면을 찍은 것이라 공개 범위가 바뀌면 바로 숨기도록 `Cache-Control: no-cache, private`와 `ETag`(파일 버전)로 쓸 때마다 다시 확인하고, 버전이 같으면 이미지를 읽지 않고 304입니다(`v`는 주소를 바꾸는 값이라 서버는 읽지 않음). 처음 받는 이미지는 서버 메모리에 다 올리지 않고 저장소에서 읽는 대로 보냅니다(S15P31A406-602). 올린 파일이라 `X-Content-Type-Options: nosniff`, `Content-Security-Policy: default-src 'none'; sandbox`를 붙입니다.
- **PROJ-13 검사**: 형식은 브라우저가 보낸 Content-Type이 아니라 파일 앞부분(PNG·JPEG·WebP 시그니처)으로 정합니다. SVG·GIF는 받지 않습니다. 한도는 2MB(`spring.servlet.multipart.max-file-size`와 같음)이고, 넘으면 ERR-PROJ-10(413)입니다. 본문이 8MB(`server.tomcat.max-swallow-size`)를 넘으면 응답 없이 연결을 끊습니다. 포털은 보내기 전에 형식·크기를 먼저 확인합니다. 앱 행을 잠가 같은 앱에 동시에 올려도 하나씩 반영합니다.
- **지우는 시점**: 새 이미지는 키를 기록하기 전에 올리고, 이전 이미지는 커밋한 뒤 지웁니다(실패하면 로그만 남김). 저장소에 올리지 못하면 ERR-COMMON-07(502)이고 이전 썸네일은 그대로입니다. 프로젝트 삭제(PROJ-09)·이관(PROJ-10)으로 앱을 폐기하면 썸네일도 지웁니다(이관한 새 앱으로 옮기지 않음). 가이드 버킷은 버전 관리를 켜 두어 지운 이미지는 이전 버전으로 30일 남습니다.
- **자동 촬영(2단계)**: 확인용 배포가 Argo CD에 반영되면 배포 플랫폼이 Jenkins 촬영 Job을 실행하고, 결과를 HOOK-03으로 받아 `auto-<UUID>.webp`(JPEG면 `.jpg`)로 등록합니다. 직접 올린 썸네일이 있으면 촬영하지 않고 덮어쓰지도 않습니다. 직접 올린 썸네일을 지우면(PROJ-14) 다음 확인용 배포부터 다시 자동 촬영합니다. 촬영 토큰·인증 서버 예외·Playwright 컨테이너는 [ADR 0029](adr/0029-thumbnail-capture-token-playwright.md)을 따릅니다.
- **「자동으로 찍기」(PROJ-15, S15P31A406-291)**: 앱 상세 「화면 미리보기」의 「이미지 올리기」 옆 버튼입니다. 담당 현업자·관리자가 누르면 Argo CD 반영을 기다리지 않고 지금 확인용 주소를 바로 찍는 촬영 Job을 실행하고 202로 응답합니다. 사용자가 고른 것이므로 결과(HOOK-03)는 직접 올린 썸네일도 `auto-`로 바꿉니다. 배포 뒤 자동 촬영의 규칙(직접 올린 썸네일이 있으면 찍지 않음)은 그대로입니다.
  - **요청 구분**: 요청 ID는 배포 ID 형식(`{프로젝트 ID}-{16진수 32자리}`)을 지켜 Jenkins는 바꾸지 않습니다. 16진수 32자리는 요청 시각(초, 8자리)과 촬영 토큰 비밀키로 만든 HMAC-SHA256 서명(24자리)이고, 서명은 프로젝트 ID·요청 시각·요청할 때의 썸네일 키를 묶습니다. HOOK-03은 서명이 맞고 15분 안이며 썸네일이 요청할 때와 같을 때만 직접 올린 썸네일을 바꿉니다. 그래서 배포 뒤 자동 촬영(무작위 배포 ID)은 직접 올린 썸네일을 못 바꾸고, 요청한 뒤 이미지를 다시 올렸으면 나중에 올린 이미지가 남습니다. 서명으로 확인하므로 DB에 요청을 기록하지 않습니다.
  - **가능 여부**: PROJ-02의 `thumbnailCaptureEnabled`(서버에 촬영 비밀키가 있는지)와 `developImageName`(확인용 배포가 있는지)으로 화면이 버튼을 막고 이유를 툴팁으로 보여 줍니다. API도 같은 조건을 다시 확인해 ERR-PROJ-11(503)·ERR-PROJ-12(409)로 거절합니다. 확인용 배포는 `developImageName`이 있는지로만 보고, 반영 중이면 그때 떠 있는 화면을 찍습니다. 주소가 아직 열리지 않으면 촬영 Job만 실패하고 썸네일은 그대로입니다.
  - **연속 요청**: 같은 앱은 1분(`gscode.thumbnails.capture.manual-cooldown`) 안에 다시 요청하면 ERR-PROJ-13(429)입니다. pod 메모리에만 두는 연속 클릭 방어입니다. Jenkins를 부르지 못하면(ERR-COMMON-07) 바로 다시 요청할 수 있습니다. 화면은 요청 뒤 버튼을 막고 「촬영을 요청했습니다. 1~2분 뒤 이미지가 바뀝니다.」를 보여 주며, PROJ-02를 20초마다 최대 6번만 다시 읽어 `thumbnailUrl`이 바뀌면 새 이미지를 그립니다. 그래도 그대로면 「다시 확인」으로 한 번 더 읽습니다.
- **MCP (S15P31A406-298)**: 이미지 파일을 주고받는 PROJ-12~14는 포털 전용이라 `@McpExcluded`입니다. 파일 없이 부르는 PROJ-15만 `capture_thumbnail` 도구로 열어, 현업자 AI 도구가 화면을 고쳐 확인용 배포(DEP-01)를 다시 한 뒤 사용자가 원하면 썸네일을 새로 찍게 합니다. 직접 올린 썸네일도 바꾸므로 `destructiveHint: true`이고, 사용자 동의를 받은 뒤 부릅니다. 결과는 1~2분 뒤 PROJ-02(`get_project`)의 `thumbnailUrl`이 바뀌는지로 봅니다. ERR-PROJ-11(꺼진 서버)·ERR-PROJ-12(확인용 배포 없음)·ERR-PROJ-13(1분 안 연속 요청)은 다시 부르지 않도록 `retryable: false`와 오류별 `hint`(포털에서 직접 올리기·관리자 문의, `request_dev_deploy` 먼저, 1~2분 뒤 `thumbnailUrl` 확인)를 줍니다.

#### 관리자 전체 앱 목록 구현 계약 (S15P31A406-252)

- **PROJ-11**은 「앱 관리」(ADM-05, S15P31A406-306부터 운영 관리 화면)의 목록입니다. PROJ-01은 승인 대기 단계, 담당 현업자 이름 검색, 최근 변경순 정렬이 없고 MCP로 현업자에게도 열려 있어 바꾸지 않고, 관리자 경로에 따로 둡니다.
- 담당 현업자와 상관없이 폐기되지 않은 앱을 모두 봅니다. 폐기(`DISPOSED`)된 앱은 상세·수정·삭제를 할 수 없어(ERR-PROJ-01) 보여 주지 않습니다.
- `keyword`는 이름·도메인·담당 현업자 이름에서 대소문자 없이 찾고 `%`·`_`도 글자 그대로 찾습니다. `stage`는 PROJ-08과 같은 진행 단계(`DEVELOPING`, `PENDING_REVIEW`, `OPERATING`, `STOPPED`) 하나, `category`는 하나입니다. 승인 대기 요청은 앱마다 하나뿐이고 가장 최근 요청이므로, 승인 대기 요청이 있는지로 단계를 거릅니다.
- `sort`는 `UPDATED`(기본, 최근 변경순)와 `NAME`(이름순)입니다. `page`는 1부터, `size`는 1~100(기본 20)이며 응답은 `{ "data", "page", "totalCount" }`입니다.
- 항목은 `{ "projectId", "name", "domain", "category", "status", "stage", "devDeployed", "owner": { "memberId", "name" }, "repoUrl", "repoWebUrl", "createdAt", "updatedAt" }`입니다. `stage`·`devDeployed`는 PROJ-08과 같고, `repoUrl`·`repoWebUrl`은 PROJ-02와 같은 GitLab 저장소 경로와 웹 주소(저장소가 없으면 `null`, S15P31A406-256)이며, `updatedAt`은 앱 정보·상태·이미지가 마지막으로 바뀐 일시입니다.
- 보안 설정이 `/api/v1/admin/**`을 토큰 역할 `ADMIN`에게만 열고, 서비스가 DB의 현재 역할을 한 번 더 확인합니다(local 프로필은 DB 역할만 확인). 관리 동작은 새로 두지 않고 앱 상세에서 PROJ-05·09·10을 그대로 씁니다.
- **호출 화면(S15P31A406-306)**: 운영 관리(`ops/frontend`)의 「앱 관리」(`/apps`)·「데이터 소스」(`/data-sources`)가 운영 관리 주소(`admin.gscode.co.kr`)의 같은 경로로 부릅니다. Gateway(`infra/helm/platform-apps/templates/httproutes.yaml`)가 운영 관리 주소의 `/api/v1/admin/projects`·`/api/v1/admin/data-sources`·`/api/v1/data-sources`·`/api/v1/admin/templates`(템플릿 관리, S15P31A406-358)만 배포 플랫폼 백엔드로 보내므로 같은 출처라 CORS가 없고, 운영 관리가 받은 같은 플랫폼 JWT를 배포 플랫폼 백엔드가 검증합니다. 운영 관리 백엔드에는 이 경로가 없습니다. 로컬 개발 서버는 `OPS_DEPLOYMENT_API_TARGET`(기본 `http://localhost:8080`)으로 같은 경로를 넘깁니다. 배포 포털에는 이 관리 화면이 없고 예전 주소(`/admin/apps`, `/admin/data-sources`)는 운영 관리로 보냅니다.

| ID | 이름 | Method | URL | 접근 권한 | 중요도 | MCP Tool | 설명 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| PROJ-01 | 프로젝트 목록 조회 | GET | `/api/v1/projects?keyword={}&category={}&status={}&sort={}&page={}&size={}` | 로그인 | 필수 | `list_projects` | 프로젝트 카드 목록(이름, 분류, 설명, 담당 현업자, 상태, 서비스 주소, 마지막 공개 일시, 공개 범위 `accessScope`)을 조회한다. 공개 범위 밖 앱은 빼고 보여 준다([공개 범위 필터](#공개-범위-필터-구현-계약-s15p31a406-424)). MCP 도구도 같은 필터다. |
| PROJ-02 | 프로젝트 상세 조회 | GET | `/api/v1/projects/{projectId}` | 로그인 | 필수 | `get_project` | 설명·담당 현업자·템플릿·데이터 소스·이미지·서비스 주소(공개 `{domain}.gscode.co.kr`, 개발 `{domain}.dev.gscode.co.kr`), 저장소 경로·웹 주소·클론 주소(`repoUrl`, `repoWebUrl`, `repoCloneUrl`), 승인 대기 중인 공개 요청(`pendingPublishRequest`: `{ "publishRequestId", "requesterId", "requestedAt" }`, 없으면 `null`), 마지막 심사 결과(`latestReview`: `{ "publishRequestId", "status", "reviewerComment", "requestedAt", "closedAt" }`, 승인자가 판정한 `APPROVED`·`CHANGE_REQUIRED`(반려를 없애기 전 기록은 `REJECTED`도) 요청 중 가장 최근 것이고 취소한 요청은 빼며 없으면 `null`)를 조회한다. 화면은 `pendingPublishRequest`로 「승인 대기」 배지를 보이고, 요청자에게 심사 회수(DEP-05) 버튼을 준다(S15P31A406-256). 앱 상세의 진행 단계는 `latestReview`로 공개 심사 결과와 승인자 의견을 보여 준다(S15P31A406-260). 썸네일 주소(`thumbnailUrl`)와 자동 촬영(PROJ-15)을 쓸 수 있는 서버인지(`thumbnailCaptureEnabled`)도 준다. 최근 확인용 배포(`latestDevDeployment`: `{ "deploymentId", "status" }`, 요청한 적이 없으면 `null`)로 확인용 배포 칸의 진행 표시를 그리고, 빌드 중·반영 중이면 다시 읽는다([확인용 배포 상태](#확인용-배포-상태취소빌드-로그-구현-계약-s15p31a406-290)). 요청한 사람이 즐겨찾기했는지(`favorite`)도 담아 앱 상세·앱 보기의 별표가 쓴다(S15P31A406-294). 백엔드가 있는 앱(`FE_BE`)은 앱 전용 DB 요약(`appDatabase`: `{ "enabled", "available", "publicDatabase", "migrationDurationMs", "migrationWarning" }`, 다른 앱은 `null`)을 담아 확인용 배포 화면의 「테스트 DB 사용」과 공개 요청 화면의 마이그레이션 경고가 쓴다([확인용 배포 테스트 DB](#확인용-배포-테스트-db-dep-010609-s15p31a406-346)). 운영 관리가 중단한(`STOPPED`) 앱은 담당자·관리자에게 중단 정보(`stop`: `{ "stoppedAt", "byAdmin", "byOwner", "reason", "disposeOn", "redeployed" }`, 그 밖에는 `null`)를 준다. `byAdmin`은 관리자가 중단했는지, `byOwner`는 담당자가 운영 중지(PROJ-16)했는지(S15P31A406-240), `reason`은 관리자나 담당자가 적은 중단 사유, `disposeOn`은 삭제 예정일(중단일과 중단 중 마지막 확인용 배포일 중 늦은 날 + 90일, DB 함수 `ops_app_lifecycle`), `redeployed`는 중단 뒤 확인용 배포를 다시 해 확인용 주소가 떠 있는지(공개 요청 조건)다. 포털 앱 상세는 이 값으로 중단 사유와 할 일(고쳐서 확인용 배포 → 공개 요청)을 보여 준다(S15P31A406-399). 운영 중인 앱의 중단 작업이 진행 중이면 담당자·관리자에게 `stopping: true`를 주고(그 밖에는 `false`), 포털은 「운영을 중지하고 있습니다」를 보여 주며 끝날 때까지 다시 읽는다(S15P31A406-240). 공개 범위(`accessScope`, 담당자·관리자에게는 `accessScopeTargets`도)를 주고, 공개 범위 밖 사용자에게는 ERR-PROJ-01(404)이다. MCP 도구도 같다([공개 범위 필터](#공개-범위-필터-구현-계약-s15p31a406-424), S15P31A406-424). |
| PROJ-03 | 프로젝트 도메인 확인 | GET | `/api/v1/projects/domain-check?domain={}` | 로그인 | 필수 | `check_project_name` | 도메인(서비스 주소의 앞부분)을 쓸 수 있는지 확인한다. 쓸 수 없으면 `reason`에 형식 오류(`INVALID_FORMAT`: 영문 소문자·숫자·하이픈 3~30자, 영문 소문자로 시작, 하이픈으로 끝나지 않음), 예약어(`RESERVED`: `auth`·`admin`·`www`·`api`·`mcp`, `-dev`로 끝남), 중복(`DUPLICATED`)을 구분해 200으로 응답한다. 운영 관리가 비활성화해 복구할 수 있는 앱의 도메인도 중복이다(PROJ-04). |
| PROJ-04 | 프로젝트 등록 | POST | `/api/v1/projects` | 로그인 | 필수 | `create_project` | 이름·도메인·앱 타입·분류·설명·템플릿·데이터 소스로 프로젝트를 등록한다. 앱 타입(`type`)은 템플릿이 정한다: `frontend` → `STATIC_WEBSITE`, `fullstack` → `FE_BE`(대응은 `TemplateAppTypes` 한 곳에 둔다). `type`은 하위 호환으로 받지만 선택이고, 생략하면 템플릿 값으로 등록한다. 보내면 템플릿과 같아야 하며 어긋나거나 `FE_ONLY`·`FE_BE_DB`(지난 기록용, 새로 만들지 않음)면 ERR-COMMON-01(`fields`: `type`)로 거절한다. 앱 타입 대응이 없는 템플릿이면 ERR-COMMON-01(`fields`: `templateId`)이다(S15P31A406-340). 데이터 소스(`dataSourceIds`)는 선택이며, 배포 포털 화면은 보내지 않고 공개 요청(DEP-02)마다 고르게 한다. 등록할 때 표시 이름이 겹치면 `요청 이름-2`, `요청 이름-3` 순서로 사용하지 않는 이름을 배정하고 응답의 `name`으로 확정 이름을 돌려준다(S15P31A406-542). 번호를 포함해 100자 이내로 앞부분을 줄이며 서로게이트 쌍은 자르지 않는다. 요청 이름에 이미 숫자가 있으면 그 이름을 그대로 기준으로 삼는다. 이름 등록·수정·이관은 같은 트랜잭션 advisory lock 아래에서 이름 확인과 저장을 처리해 동시 등록에도 다른 이름을 배정한다. 도메인이 겹치면 기존처럼 ERR-PROJ-04(409)이다. 운영 관리가 비활성화해 백업으로 복구할 수 있는 앱(공유 DB 함수 `ops_app_restorable`, 백업 삭제일의 최종 정리 전)의 이름·도메인도 사용 중으로 본다(S15P31A406-373). 담당 현업자의 폐기되지 않은 프로젝트는 회원별 상한(`member.project_limit`, 기본 5, 관리자가 USER-06으로 조정)까지이며 넘으면 ERR-PROJ-06. 성공하면 201과 `Location` 헤더, PROJ-02와 같은 본문으로 응답한다. 등록과 함께 템플릿 저장소를 플랫폼 토큰으로 Fork해(경로와 이름 모두 `<도메인>-<생성일시 yyyyMMddHHmmss>`, 설명은 앱 이름) 담당 현업자를 회사 메일로 Developer 초대하고 기본 브랜치를 Developer push·merge 허용으로 보호한다. 저장소를 만들지 못하면 만든 저장소를 지우고 등록을 되돌린다(ERR-COMMON-07, [ADR 0018](adr/0018-platform-owned-gitlab-repository.md)). GitLab은 그룹 안에서 경로뿐 아니라 이름도 유일해야 하므로 이름에도 생성일시를 붙인다. 이름 확인(PROJ-03)은 플랫폼 DB만 보므로, 같은 그룹에 이름이나 경로가 같은 저장소가 있으면 `-2`, `-3`을 붙여 세 번까지 Fork하고 그래도 겹치면 ERR-REPO-04로 등록을 되돌린다(S15P31A406-310). |
| PROJ-05 | 프로젝트 수정 | PATCH | `/api/v1/projects/{projectId}` | 소유자, 관리자 | 선택 | `update_project` | 이름·설명을 수정하고 PROJ-02와 같은 본문으로 응답한다. body: `name`(필수, 100자 이하), `description`(선택, 2000자 이하, 비우면 지움). 이름이 폐기되지 않은 다른 프로젝트나 복구할 수 있는 비활성 앱과 겹치면 ERR-PROJ-02(409). 도메인은 서비스 주소라 바꿀 수 없고, 사용 데이터는 공개 요청(DEP-02)마다 고른다. |
| PROJ-06 | 담당 현업자 변경 | PATCH | `/api/v1/projects/{projectId}/owner` | 관리자 | 선택 | | 담당 현업자를 바꾸고 GitLab 저장소 권한도 함께 이전한다. |
| PROJ-07 | 유사 프로젝트 검색 | GET | `/api/v1/projects/similar?keyword={}&category={}&dataSourceId={}&limit={}` | 로그인 | 선택 | `search_similar_projects` | 이름·설명·도메인의 키워드와 분류로 검색하고, dataSourceId로 같은 데이터를 쓰는 앱만 찾는다. 요청한 사람이 열 수 있는 앱만(담당 앱, 공개 범위에 드는 운영 중인 남의 앱. 폐기 앱과 남의 개발 중·중지 앱 제외, 승인자·관리자도 같음, MCP 도구도 같음, S15P31A406-424·510), 이름·ID순, limit 기본 10·최대 20. 응답은 { data: [PROJ-01 항목], truncated }. |
| PROJ-08 | 내 대시보드 조회 | GET | `/api/v1/dashboard/me` | 로그인 | 선택 | `get_my_dashboard` | 내 프로젝트의 진행 단계(개발/승인 대기/운영/중지)별 개수와 앱마다 저장소 연결·개발 배포 여부, 최근 공개 요청을 조회한다. |
| PROJ-09 | 프로젝트 삭제 | DELETE | `/api/v1/projects/{projectId}` | 소유자, 관리자 | 선택 |  | 개발·운영 pod와 주소(배포 정의 저장소의 앱 디렉터리), 정적 앱 파일(정적 앱 버킷의 `<도메인>-<프로젝트 ID>/`), 앱 이미지 저장소(ECR `apps/<도메인>-<프로젝트 ID>`), GitLab 저장소를 지우고 앱을 폐기(`DISPOSED`)한다(204, [ADR 0017](adr/0017-platform-deletes-static-files-with-aws-sdk.md)). 폐기한 앱은 목록·상세·배포 요청·웹훅에서 없는 앱(ERR-PROJ-01)으로 보고, 이름·도메인은 다시 쓸 수 있다. 승인 대기 중인 공개 요청은 취소하고, 공개 DB 전환 중(`PROMOTING`)이면 ERR-PROJ-07(409). 운영 관리 정리 작업(중단·재시작·비활성화 등)이 진행 중이면 ERR-SVC-01(409)로, 끝난 뒤 다시 요청한다(S15P31A406-373). 최종 삭제(INT-12)와 같은 전용 자원(Jenkins Job, 앱 DB·역할·Pod Identity, Athena 작업 그룹, 다른 앱이 쓰지 않는 GitLab 저장소, 전용 ECR 저장소, 백업·정적 파일·썸네일)을 지우고 `PURGED`를 남긴다. Argo CD가 앱 자원을 거두기를 기다려야 하는 `app-{ID}` Namespace 삭제는 요청 안에서 기다리지 않고, 지울 때까지 하루 동안 1분마다 다시 시도한다(S15P31A406-350). 지운 앱은 다시 확인하지 않는다(시도마다 Argo CD Application 전체 목록을 받기 때문, S15P31A406-585). 이미지 저장소는 공개 요청 기록·확인용·운영 이미지의 저장소와 레지스트리에서 찾은 같은 프로젝트 ID의 앱 저장소이고, 폐기되지 않았거나 복구할 수 있는 다른 앱이 같은 저장소의 이미지를 쓰면 남긴다(S15P31A406-520). 로컬 Harbor 산출물은 건너뛴다. 자원을 지우다 실패하면 ERR-COMMON-07(502)이고 앱은 그대로이므로 다시 요청하면 남은 것부터 지운다. 되살릴 수 없는 앱 DB·Athena 작업 그룹은 맨 마지막에 지우므로, 그 앞에서 실패하면 앱 데이터는 남는다(S15P31A406-531). 저장소를 남기려면 이관(PROJ-10)한다. 실행 자원 제거(저장소 제외)는 ops 보관 절차가 요청할 `DELETE /internal/projects/{projectId}/resources`와 같은 서비스(`AppResourceService`)이며, 내부 API는 호출자 인증이 정해진 뒤 연다. |
| PROJ-10 | 프로젝트 이관 | POST | `/api/v1/projects/{projectId}/transfer` | 소유자, 관리자 | 선택 |  | GitLab 저장소만 그대로 두고 새 프로젝트로 옮긴다([ADR 0018](adr/0018-platform-owned-gitlab-repository.md)). body는 PROJ-04와 같고 `dataSourceIds`는 받지 않는다(`name`, `domain`, `type`, `category`, `description`, `templateId`). 템플릿은 새 프로젝트의 배포 방식이다. `type`은 PROJ-04와 같이 선택이고 같은 규칙으로 확인하며, 거절하면 이전 프로젝트를 그대로 둔다. 이전 프로젝트를 폐기해 이름·도메인을 비운 뒤 겹치는지 확인하므로 이전 이름·도메인을 그대로 쓸 수 있다. 담당 현업자는 그대로이고, 저장소 경로는 바꾸지 않고 이름만 새 도메인으로 바꾼다. 이전 프로젝트의 전용 자원을 PROJ-09와 같이 지우고(개발·운영 pod, 정적 앱 파일, 이미지 저장소, Jenkins Job, 앱 DB·역할·Pod Identity, 데이터 권한, Athena 작업 그룹, 백업, Namespace는 이어서) `PURGED`를 남긴다. 저장소는 새 프로젝트가 쓰므로 남기고, 이전 앱의 데이터는 옮기지 않는다(S15P31A406-526). 새 프로젝트는 확인용 배포 때 새 프로젝트 ID의 이미지 저장소에 다시 빌드한다(S15P31A406-520). 201과 `Location`, 새 프로젝트의 PROJ-02 본문으로 응답한다. 승인 대기 중인 공개 요청이 있으면 ERR-PROJ-07, 운영 관리 정리 작업이 진행 중이면 ERR-SVC-01, 저장소가 없으면 ERR-REPO-03, 중간에 실패하면 ERR-COMMON-07이고 DB는 되돌린다. 이전 앱의 앱 DB는 맨 마지막에 지우므로 그 앞에서 실패하면 남는다(S15P31A406-531). |
| PROJ-11 | 전체 앱 목록(관리자) | GET | `/api/v1/admin/projects?keyword={}&stage={}&category={}&sort={}&page={}&size={}` | 관리자 | 선택 | | 담당 현업자와 상관없이 폐기되지 않은 앱을 진행 단계·분류로 거르고 이름·도메인·담당 현업자 이름으로 찾는다. 최근 변경순(기본)·이름순. 배포 포털 앱 관리(ADM-05)의 목록이다. |
| PROJ-12 | 앱 썸네일 조회 | GET | `/api/v1/projects/{projectId}/thumbnail?v={}` | 로그인(운영 중이 아닌 앱은 소유자·승인자·관리자, 공개 범위 밖이면 404) | 선택 | | 썸네일 이미지 파일 자체(`image/png`·`image/jpeg`·`image/webp`)로 응답한다(위 「앱 썸네일 구현 계약」). 썸네일이 없으면 ERR-PROJ-08(404). |
| PROJ-13 | 앱 썸네일 올리기 | PUT | `/api/v1/projects/{projectId}/thumbnail` | 소유자, 관리자 | 선택 | | `multipart/form-data`의 `file` 하나(PNG·JPG·WebP, 2MB 이하)를 받아 이전 썸네일을 바꾸고 `{ "data": { "thumbnailUrl" } }`로 응답한다. 형식이 다르면 ERR-PROJ-09(400), 크면 ERR-PROJ-10(413), `file`이 없으면 ERR-COMMON-01. |
| PROJ-14 | 앱 썸네일 지우기 | DELETE | `/api/v1/projects/{projectId}/thumbnail` | 소유자, 관리자 | 선택 | | 썸네일을 지운다(204). 없어도 204다. 화면은 기본 그림을 보여 준다. |
| PROJ-15 | 앱 썸네일 자동 촬영 요청 | POST | `/api/v1/projects/{projectId}/thumbnail/capture` | 소유자, 관리자 | 선택 | `capture_thumbnail` | 지금 확인용 주소의 첫 화면을 찍는 Jenkins 촬영 Job을 실행하고 202 `{ "data": { "requestId" } }`로 응답한다(S15P31A406-291). 1~2분 뒤 HOOK-03으로 결과가 오면 직접 올린 썸네일도 바꾼다(위 「앱 썸네일 구현 계약」). 촬영 기능이 꺼져 있으면 ERR-PROJ-11(503), 확인용 배포가 없으면 ERR-PROJ-12(409), 1분 안에 다시 요청하면 ERR-PROJ-13(429), Jenkins를 부르지 못하면 ERR-COMMON-07(502). |
| PROJ-16 | 운영 중지 | POST | `/api/v1/projects/{projectId}/stop` | 소유자 | 선택 | `stop_project` | 담당 현업자가 운영 중(`OPERATING`)인 앱을 직접 내린다(S15P31A406-240). 본문 `{ "reason" }`(필수, 500자 이하). 운영 관리 내부 API INT-14로 관리자 수동 중단(OPS-06)과 같은 중단 절차를 담당자를 수행자로 시작하고 202 `{ "data": { "projectId", "eventId", "startedAt" } }`로 응답한다. 공개 주소가 닫히고 앱 스토어에서 빠지며, 앱 DB는 백업한 뒤 지우고 중단 90일 뒤 삭제한다. 다시 운영하려면 확인용 배포 뒤 공개 요청(DEP-02)으로 심사를 받는다. 관리자도 담당자가 아니면 403(관리자는 운영 관리 OPS-06을 쓴다), 운영 중이 아니면 ERR-PROJ-14(409), 운영 관리 작업이 진행 중이면 ERR-SVC-01(409), 롤백(DEP-13)이 진행 중이면 ERR-DEP-17(409), 운영 관리를 부르지 못하면 ERR-COMMON-07(502). 끝나면 PROJ-02의 `status`가 `STOPPED`, `stop.byOwner`가 `true`가 된다. MCP 도구는 사용자 동의 후에만 부른다(`destructive`). |

### 즐겨찾기

#### 앱 즐겨찾기 구현 계약 (S15P31A406-294)

- **저장**: 회원마다 즐겨찾기한 앱을 `app_favorite`(회원, 앱마다 한 행)에 둡니다([db-changes 0005](db-changes/0005-2026-10-27-app-favorite.md)). 경로에 회원 ID를 받지 않고 토큰의 회원만 다루므로, 다른 사람의 즐겨찾기는 보거나 바꿀 수 없습니다. 회원·앱 행이 지워지면 즐겨찾기도 함께 지워집니다.
- **조회수**: 인증 서버가 기록하는 `app_daily_access`에서 운영(`PROD`) 환경의 최근 30일(오늘 포함, KST) 행 수를 셉니다. 이 표는 앱·환경·회원·날짜마다 한 행이므로, 「최근 30일 동안 사람이 앱을 연 날의 수」이고 같은 사람이 하루에 여러 번 열어도 1입니다. 확인용(`DEV`) 접속은 세지 않습니다. 운영 관리의 활용도(OPS-05)와 같은 원본입니다.
- **FAV-01 정렬·검색**: 조회수가 많은 순, 같으면 이름순, 이름도 같으면 프로젝트 ID순입니다. `keyword`는 이름·도메인에서 대소문자 없이 찾고 `%`·`_`도 글자 그대로 찾습니다. 페이징은 공통 규칙(`page` 1부터, `size` 기본 20·최대 100)입니다. 항목은 `{ "projectId", "name", "domain", "category", "serviceUrl", "viewCount", "favoritedAt" }`입니다.
- **운영 중이 아닌 앱**: 운영 중(`OPERATING`)인 앱만 더할 수 있습니다(만드는 중·중지는 ERR-FAV-01, 없거나 폐기된 앱은 ERR-PROJ-01). FAV-01도 지금 운영 중인 앱만 보여 줍니다. 중지된 앱의 즐겨찾기는 지우지 않고 숨겨 두었다가 다시 운영하면 보여 주고, 폐기된 앱은 다시 운영되지 않으므로 계속 숨깁니다(이관한 새 앱으로 옮기지 않음). FAV-03은 앱 상태와 상관없이 지울 수 있습니다.
- **멱등**: FAV-02는 이미 즐겨찾기한 앱이면 처음 즐겨찾기한 일시를 그대로 두고 204, FAV-03은 즐겨찾기하지 않았거나 없는 앱이어도 204입니다. 화면은 낙관적으로 바꾼 뒤 실패하면 되돌립니다.
- **목록·상세의 표시**: PROJ-01·02(PROJ-07 항목 포함)에 `favorite`(요청한 사람이 즐겨찾기했는지)을 더했습니다. 앱 스토어 카드와 앱 상세·앱 보기의 별표가 이 값으로 처음 상태를 그립니다.
- **MCP**: 현업자가 부를 수 있고 되돌릴 수 있는 API라 [API/MCP 공통 노출 규칙](#apimcp-공통-노출-규칙)대로 모두 MCP 도구로 엽니다. AI 도구가 「내 즐겨찾기 앱」을 찾거나 사용자가 부탁하면 더하고 뺄 수 있습니다.
- **최근 방문**: 배포 포털 사이드바의 「최근 방문」은 서버에 저장하지 않고 브라우저(localStorage)에만 둡니다(화면 정의서 「사이드바: 즐겨찾기 · 최근 방문」). API가 없습니다.

| ID | 이름 | Method | URL | 접근 권한 | 중요도 | MCP Tool | 설명 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| FAV-01 | 내 즐겨찾기 목록 | GET | `/api/v1/favorites?keyword={}&page={}&size={}` | 로그인 | 선택 | `list_favorite_projects` | 내가 즐겨찾기한 운영 중인 앱을 최근 30일 조회수(`viewCount`)가 많은 순, 같으면 이름순으로 조회한다. 공개 범위 밖이 된 앱은 숨긴다(MCP 도구도 같음, S15P31A406-424). 배포 포털 사이드바 「즐겨찾기」(5개)와 「전체 보기」 창(검색)이 쓴다. |
| FAV-02 | 즐겨찾기 추가 | PUT | `/api/v1/favorites/{projectId}` | 로그인 | 선택 | `add_favorite_project` | 운영 중인 앱을 내 즐겨찾기에 더한다(204, 멱등). 운영 중이 아니면 ERR-FAV-01(409), 없거나 폐기된 앱·공개 범위 밖 앱이면 ERR-PROJ-01(404). |
| FAV-03 | 즐겨찾기 해제 | DELETE | `/api/v1/favorites/{projectId}` | 로그인 | 선택 | `remove_favorite_project` | 앱을 내 즐겨찾기에서 뺀다(204, 멱등). 즐겨찾기하지 않았거나 없는 앱이어도 204다. |

### 데이터 소스

#### 데이터 소스 관리 구현 계약 (S15P31A406-149)

- 관리자가 데이터 소스(Athena 테이블, 공용 PostgreSQL, 오브젝트 스토리지)를 등록·수정·삭제하고, 현업자는 프로젝트 등록(PROJ-04)과 공개 요청(DEP-02)에서 이 목록 중에서만 고릅니다. 등록하면 DS-01에 바로 보입니다.
- 데이터 소스 항목(DS-01)은 `{ "dataSourceId", "target", "key", "bucket", "path", "permissions", "displayName", "description", "dataSchemaFormat" }`이고, 상세(DS-05)와 등록·수정 결과는 여기에 `dataSchema`를 더합니다. `target`은 `ATHENA_TABLE`·`SHARED_RDBMS`·`OBJECT_STORAGE`, `key`는 테이블명 또는 버킷·경로, `permissions`는 `CREATE`·`READ`·`UPDATE`·`DELETE`·`PRIVATE_APP_TABLE` 중 하나 이상(이 순서로 정렬)입니다. `PRIVATE_APP_TABLE`의 화면 이름은 「앱 전용 DB」이고, 테이블명 없는 앱 전용 DB(아래)는 `key`가 `null`입니다.
- **DS-02·03 본문**: `target`(필수), `key`(아래 경우 말고는 필수, 테이블명은 255자 이하, 오브젝트 스토리지는 아래 규칙), `permissions`(필수, 하나 이상), `displayName`(필수, 100자 이하), `description`(선택, 2000자 이하), `dataSchema`(선택, UTF-8 1MB 이하), `dataSchemaFormat`(선택). 수정도 모든 값을 다시 보냅니다(`dataSchema`를 빼면 지워집니다). 앞뒤 공백은 지우고, 빈 `key`·설명·`dataSchema`는 `null`, 겹친 권한은 하나로 저장합니다. 값이 틀리거나 `permissions`가 비면 400 `ERR-COMMON-01`과 `error.fields`입니다.
- **오브젝트 스토리지 `key`(S15P31A406-426)**: 버킷(`gscode-report-bucket`), 폴더(`gscode-report-bucket/news/`, 끝 `/`는 그 아래 전체), 파일(`gscode-report-bucket/news/2026/refining.xml`) 중 하나입니다. 버킷 부분은 S3 버킷 이름 규칙(소문자·숫자·`-`·`.`, 3~63자, 처음과 끝은 소문자나 숫자, `..`·IP 주소 모양 불가), 경로는 S3 객체 키 규칙(UTF-8 1024바이트 이하, 제어 문자·빈 폴더 이름 `//` 불가)이고 `s3://`는 붙이지 않습니다. 틀리면 400(`error.fields`의 `key`)입니다. 응답의 `bucket`·`path`는 `key`를 첫 `/`에서 나눈 값이고(`path`가 `null`이면 버킷 전체), 다른 종류는 둘 다 `null`입니다. `key`는 아직 앱 S3 권한 부여에 쓰지 않습니다.
- **데이터 모양(S15P31A406-426)**: `dataSchema`는 관리자가 넣는 자유 형식 원문(JSON Schema·XSD·Avro 등), `dataSchemaFormat`은 `JSON_SCHEMA`·`XSD`·`AVRO`·`OTHER`입니다. 형식을 비우면 원문으로 정합니다: JSON이고 `$schema`가 있으면 `JSON_SCHEMA`, `<xs:schema` 또는 `http://www.w3.org/2001/XMLSchema` 네임스페이스면 `XSD`, `type: record`와 `fields`가 있는 JSON이면 `AVRO`, 그 밖은 `OTHER`. 문서 형식만 확인합니다: `JSON_SCHEMA`·`AVRO`는 올바른 JSON, `XSD`는 올바른 XML(DTD·외부 엔티티는 거절)이어야 하고, 메타스키마는 검사하지 않습니다. 틀리면 400(`error.fields`의 `dataSchema`), 원문 없이 형식만 보내면 400(`dataSchemaFormat`)입니다. 목록(DS-01)은 원문을 빼고 형식만 담고, 원문은 상세(DS-05)로 봅니다. MCP 응답 한도(약 4KB)를 넘는 원문은 `get_data_source`에서 `truncated: true`와 `truncatedHint`(포털 데이터 소스 화면에서 전체를 확인하라는 안내)로 잘립니다.
- **`key`를 비울 수 있는 경우**: `target`이 `SHARED_RDBMS`이고 `permissions`가 `PRIVATE_APP_TABLE` 하나뿐일 때만입니다. 앱 전용 DB는 플랫폼이 앱·버전마다 따로 만드는 DB라 등록할 때 테이블명이 없습니다([ADR 0035](adr/0035-app-database-rds-iam-versioned-clone.md) 11절). 테스트 DB·공개 DB는 `app_data_source.granted_at`으로 나누고 데이터 소스를 둘로 두지 않습니다. 기존 테이블을 다루는 권한(`CREATE`·`READ`·`UPDATE`·`DELETE`)이 섞이거나 `ATHENA_TABLE`·`OBJECT_STORAGE`면 `key`가 비었을 때 400(`error.fields`의 `key`: 필수 값입니다.)입니다.
- **공용 PostgreSQL 테이블명(S15P31A406-433)**: `SHARED_RDBMS`에 테이블명이 있고 `PRIVATE_APP_TABLE`이 없으면 공용 데이터 DB(`gscode_data`, [ADR 0041](adr/0041-shared-data-database.md)) 스키마 `public`의 테이블(뷰 포함) 이름입니다. 공용 데이터 DB는 **읽기 전용**이라 `permissions`는 `["READ"]`만 받고, 다른 권한이 있으면 400(`error.fields`의 `permissions`: 공용 데이터 DB는 읽기 전용이라 세부 권한은 읽기만 고를 수 있습니다.)입니다. 공용 데이터 기능이 켜져 있으면(`APP_DB_SHARED_DATA_DATABASE`) DS-02·03이 그 테이블이 있는지도 확인하고, 없으면 400(`error.fields`의 `key`: 공용 데이터 DB에 없는 테이블입니다. …)입니다. 이름은 대소문자를 그대로 봅니다. 공개 요청이 승인되면(APR-03) 그 앱의 공개 pod만 그 테이블을 `SELECT`하고, 확인용 pod는 접속하지 못합니다(확인용 pod는 같은 이름의 개발용 샘플 테이블을 읽음, DS-06 아래). 관리자가 테이블명을 고치면 승인받은 앱의 실제 권한도 1분 안에 바뀝니다.
- **Athena 테이블·오브젝트 스토리지(S15P31A406-443)**: Athena 테이블의 `key`는 `테이블` 또는 `DB.테이블`(영문 소문자·숫자·밑줄)이고, DB를 적지 않으면 Glue DB `gscode_data`입니다. Athena 테이블은 **읽기 전용**이라 `permissions`는 `["READ"]`만 받고, 다른 권한이 있으면 400(`error.fields`의 `permissions`: Athena 테이블은 읽기 전용이라 세부 권한은 읽기만 고를 수 있습니다.)입니다. 기능이 켜져 있으면(`DATA_LAKE_ROLE_ARN`, [ADR 0043](adr/0043-athena-s3-pod-identity-session-policy.md)) Athena 테이블은 Glue에 있고 데이터 위치가 회사 데이터 버킷 안이어야 하며, 오브젝트 스토리지는 회사 데이터 버킷이어야 합니다. 아니면 400(`error.fields`의 `key`)입니다. 공개 요청이 승인되면(APR-03) 그 앱의 공개 pod만 Athena 테이블을 읽고 오브젝트 스토리지를 세부 권한대로 쓰며(Pod Identity 세션 정책), 확인용 pod는 받지 않습니다. 관리자가 고치거나 운영 관리가 권한을 회수하면 1분 안에 연결의 세션 정책이 바뀝니다(이미 받은 자격은 만료까지 남음). Athena는 앱마다 작업 그룹(`gscode-app-<앱 ID>`)을 두고 조회 1회 100MB, 하루(한국 시간) 과금량 5GB를 넘으면 그 앱의 조회를 다음 날까지 막습니다. 쓰기 권한이 있는 오브젝트 스토리지 폴더는 용량 1GB·하루 업로드 1,000건·파일 1만 개를 넘으면 업로드를 막습니다(읽기·삭제는 됨).
- **개발용 샘플 데이터셋(DS-06, S15P31A406-563, [ADR 0056](adr/0056-dev-sample-datasets.md))**: 관리자가 데이터 소스마다 지어낸 샘플을 샘플 DB(`gscode_data_sample`)·샘플 Glue DB·샘플 버킷(`gscode-sample-data-<계정>`)에 같은 이름으로 직접 넣습니다(플랫폼은 올리지 않음). 개발 중·운영 중인 백엔드 앱의 확인용 pod(`dev-rw`)는 앱의 데이터 소스(승인 여부와 관계없음) 샘플을 받아 공개 때와 같은 코드로 통합 테스트하고, 오브젝트 스토리지 쓰기는 앱별 공간(`apps/app-<앱 ID>/objects/`)에만 합니다. 앱별 공간은 앱마다 용량 200MB·하루 업로드 500건·파일 2,000개를 넘으면 업로드가 막히고(`AccessDenied`), 7일 뒤 지워집니다. 확인용 release에는 `env: dev`인 `sharedData`·`dataLake`를 적고, 공개 승인(APR-03)의 승격 커밋이 그 값을 지웁니다. 회사 데이터는 지금처럼 공개 승인된 공개 pod만 받습니다.
- **DS-06 응답**: `{ "dataSourceId", "target", "available", "unavailableReason", "sample", "columns": [{"name", "type"}], "preview": [[…]], "download": {"url", "fileName", "expiresAt", "fileCount", "bytes", "truncated"} }`. `sample`은 확인용 pod가 읽는 위치(`gscode_data_sample.public.<t>`, `s3://<샘플 버킷>/athena/<t>/`, `s3://<샘플 버킷>/objects/<경로>`)입니다. `columns`는 공용 PostgreSQL(샘플 DB)·Athena(샘플 Glue 테이블)의 열이고, `preview`는 공용 PostgreSQL 앞 20행(칸마다 100자, MCP 응답 한도 안에 들도록 줄임)입니다. `download`는 부를 때마다 샘플 버킷 `exports/`에 새로 만드는 파일의 15분짜리 S3 presigned URL입니다: 공용 PostgreSQL은 CSV(UTF-8, 머리글, 최대 10,000행), Athena·오브젝트 스토리지는 그 경로 아래 파일을 묶은 zip(최대 20개·50MB, 넘으면 `truncated: true`). 샘플 버킷이 설정되지 않았으면 `download`가 없습니다. 샘플이 없거나(테이블·파일 없음, 앱 전용 DB) 그 종류의 샘플이 꺼져 있으면 200과 `available: false`, `unavailableReason`입니다. 없는 데이터 소스는 ERR-DS-01입니다. 샘플은 지어낸 값이라 로그인한 누구나 부릅니다.
- 같은 `target`에 같은 `key`(대소문자 무시)가 있으면 등록·수정 모두 ERR-DS-02입니다. 테이블명 없는 앱 전용 DB는 뜻이 모두 같으므로 하나만 두며, 이미 있는데 또 등록하거나 다른 행을 그렇게 고치면 ERR-DS-04입니다. DB 제약이 없으므로 등록 과정에서 잠금을 걸고 확인합니다.
- **DS-04**는 앱이나 공개 요청(끝난 요청 포함)에서 쓰고 있으면 ERR-DS-03이고, 성공하면 204입니다. 확인한 뒤 다른 요청이 그 데이터 소스를 골라 먼저 저장했다면 삭제가 ERR-DS-03, 삭제가 먼저면 프로젝트 등록·공개 요청이 ERR-PROJ-05를 받습니다.
- 등록·수정·삭제는 관리자만 호출합니다. 보안 설정이 `/api/v1/admin/**`을 토큰 역할 `ADMIN`에게만 열어 본문 검증보다 먼저 403을 돌려주고, 서비스가 DB의 현재 역할을 한 번 더 확인합니다(local 프로필은 DB 역할만 확인).
- **관리 화면(S15P31A406-306)**: 운영 관리(`ops/frontend`)의 「앱 관리」(`/apps`)·「데이터 소스」(`/data-sources`)가 운영 관리 주소(`admin.gscode.co.kr`)의 같은 경로로 부릅니다. Gateway(`infra/helm/platform-apps/templates/httproutes.yaml`)가 운영 관리 주소의 `/api/v1/admin/projects`·`/api/v1/admin/data-sources`·`/api/v1/data-sources`·`/api/v1/admin/templates`(템플릿 관리, S15P31A406-358)만 배포 플랫폼 백엔드로 보내므로 같은 출처라 CORS가 없고, 운영 관리가 받은 같은 플랫폼 JWT를 배포 플랫폼 백엔드가 검증합니다. 운영 관리 백엔드에는 이 경로가 없습니다. 로컬 개발 서버는 `OPS_DEPLOYMENT_API_TARGET`(기본 `http://localhost:8080`)으로 같은 경로를 넘깁니다. 배포 포털에는 이 관리 화면이 없고 예전 주소(`/admin/apps`, `/admin/data-sources`)는 운영 관리로 보냅니다. DS-01은 배포 포털 공개 요청 화면도 계속 부릅니다.

| ID | 이름 | Method | URL | 접근 권한 | 중요도 | MCP Tool | 설명 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| DS-01 | 데이터 소스 목록 | GET | `/api/v1/data-sources` | 로그인 | 필수 | `list_data_sources` | 종류, 표시명 순으로 모두 조회한다(페이징 없음). 프로젝트 등록·공개 요청의 선택 목록이다. 데이터 모양은 형식(`dataSchemaFormat`)만 담는다. |
| DS-05 | 데이터 소스 상세 | GET | `/api/v1/data-sources/{dataSourceId}` | 로그인 | 필수 | `get_data_source` | 데이터 소스 하나를 데이터 모양 원문(`dataSchema`)과 함께 조회한다. 공개 요청 화면의 스키마 보기, 운영 관리 수정 대화상자, AI 에이전트가 타입·파서를 만들 때 쓴다. 없으면 ERR-DS-01. |
| DS-06 | 데이터 소스 개발용 샘플 | GET | `/api/v1/data-sources/{dataSourceId}/sample` | 로그인 | 필수 | `get_data_source_sample` | 데이터 소스의 개발용 샘플(관리자가 넣은 지어낸 값)의 위치·열·미리보기와 전체를 받는 15분짜리 내려받기 주소를 응답한다. 로컬 개발의 로컬 전용 시드에 쓴다. 샘플이 없으면 `available: false`, 없는 데이터 소스면 ERR-DS-01([ADR 0056](adr/0056-dev-sample-datasets.md)). |
| DS-02 | 데이터 소스 등록 | POST | `/api/v1/admin/data-sources` | 관리자 | 필수 | | 데이터 소스를 등록하고 201과 등록한 항목(DS-05 모양)을 응답한다. `Location` 헤더는 없다. |
| DS-03 | 데이터 소스 수정 | PUT | `/api/v1/admin/data-sources/{dataSourceId}` | 관리자 | 필수 | | 모든 값을 새 값으로 바꾸고 수정한 항목을 응답한다. 앱이 쓰고 있어도 고칠 수 있다. |
| DS-04 | 데이터 소스 삭제 | DELETE | `/api/v1/admin/data-sources/{dataSourceId}` | 관리자 | 필수 | | 쓰지 않는 데이터 소스를 삭제한다(204). |

### 공개 범위

#### 공개 범위 구현 계약 (S15P31A406-418)

현업자는 공개 요청(DEP-02)마다 운영(공개) 주소를 열 대상을 고릅니다. 지금까지의 「공개된 앱은 로그인한 사내 사용자 모두」 고정(S15P31A406-239)을 바꿉니다. DB는 [0017](db-changes/0017-2026-11-02-publish-access-scope.md)입니다.

- **고르는 값**: 사내 전체(`companyWide`), 부서(`departments`, 회원 프로필의 `member.department` 값), 사용자(`memberIds`)를 함께 고를 수 있고 하나 이상은 필수입니다. 요청마다 새로 고르며 이전 요청 값을 자동으로 채우거나 생략하게 하지 않습니다. 검증은 [배포 요청 구현 계약](#배포-요청-구현-계약-s15p31a406-45)의 DEP-02를 봅니다.
- **응답 모양**(DEP-02·DEP-14·APR-02): `"accessScope": { "companyWide", "departments": ["재무팀"], "members": [{ "memberId", "name", "department" }] }`입니다. 부서·사용자는 이름순입니다. 범위 기능 전 요청은 `companyWide: true`이고 부서·사용자는 빈 배열입니다. APR-01 목록 항목에는 넣지 않습니다.
- **적용**: 승인(`APPROVED`)된 요청의 범위가 앱 운영 주소의 공개 범위가 됩니다. 앱의 `APPROVED` 요청 중 가장 최근 것(`closed_at`, `publish_request_id` 내림차순)이 기준이고, 승인된 요청이 없으면 사내 전체입니다. 보완 요청·취소·전환 실패(`PROMOTION_FAILED`)된 요청은 범위를 바꾸지 않습니다. 승인은 같은 트랜잭션에서 인증 서버 앱 캐시를 무효화합니다([앱 URL 인증 계약](#앱-url-인증-계약-s15p31a406-146)).
- **누가 여나**: 운영 주소는 승인자·관리자·앱 담당 현업자는 범위와 상관없이, 그 밖의 사용자는 범위가 사내 전체이거나 자기 부서·회원 ID가 범위에 있을 때만 엽니다. 확인용 주소는 지금처럼 담당 현업자·승인자·관리자만 엽니다. 앱 스토어 목록과 공개 범위를 나중에 바꾸는 API는 두지 않습니다(바꾸려면 새 공개 요청).
- **직원 정보 보호**(S15P31A406-428): 로그인한 누구나 부르는 조회라 직원 목록을 모으는 데 쓰이지 않게 합니다. 부서는 이름만 주고 인원 수를 주지 않으며, 사용자는 일부 글자·부서·이메일로 찾지 않고 이름과 사번을 모두 아는 사람 한 명만 확인합니다.
- **SCOPE-01** 응답은 `{ "data": [{ "department" }] }`입니다. 활동 중(ACTIVE)인 회원의 부서 중 비었거나 공백뿐인 값을 뺀 이름을 이름순으로 줍니다.
- **SCOPE-02** 쿼리는 `name`·`employeeNo`(둘 다 필수)입니다. 앞뒤 공백을 지운 뒤 이름은 정확히, 사번(`member.employee_no`)은 영문 대소문자만 무시하고 정확히 같은 활동 중인 회원을 찾습니다. 찾으면 `{ "data": { "found": true, "member": { "memberId", "name", "department" } } }`, 못 찾으면 `{ "data": { "found": false, "member": null } }`입니다. 이름만 맞은 경우·둘 다 틀린 경우·비활성 회원·사번이 없는 이전 회원은 모두 같은 「찾지 못함」입니다. 이메일·사번은 응답에 넣지 않고, 같은 이름·사번의 활동 중인 회원이 여럿이면 가장 최근 회원 한 명입니다. `department`는 이전 회원이면 `null`일 수 있습니다. 파라미터가 없으면 400 `name`·`employeeNo`: 필수 값입니다, 공백뿐이면 `name`: 이름을 입력하세요.·`employeeNo`: 사번을 입력하세요., 길이를 넘으면(이름 100자, 사번 50자) `…자 이하여야 합니다.`(ERR-COMMON-01)입니다.
- **확인 횟수 제한**: 이름·사번을 바꿔 가며 대입하지 못하게 같은 회원은 SCOPE-02를 1분에 10번까지 부릅니다. 넘으면 ERR-SCOPE-01(429)입니다. pod 메모리에서 세므로 pod가 여럿이면 pod마다 따로 셉니다. MCP 도구도 같은 API를 부르므로 같은 한도이고, 도구 호출 한도(ERR-MCP-01)와는 따로 셉니다.
- 두 API 모두 로그인한 사용자 누구나 부르고, AI 도구가 공개 요청서를 쓸 때 부서 이름과 회원 ID를 확인하도록 MCP 도구로도 엽니다.

| ID | 이름 | Method | URL | 접근 권한 | 중요도 | MCP Tool | 설명 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| SCOPE-01 | 공개 범위 부서 목록 | GET | `/api/v1/access-scope/departments` | 로그인 | 필수 | `list_departments` | 공개 요청에서 고를 수 있는 부서 이름을 이름순으로 조회한다(인원 수 없음, 페이징 없음). |
| SCOPE-02 | 공개 범위 사용자 확인 | GET | `/api/v1/access-scope/member?name={}&employeeNo={}` | 로그인 | 필수 | `find_member` | 공개 요청에서 고를 활동 중인 사용자를 이름과 사번이 모두 정확히 맞을 때만 찾아 한 명의 `memberId`·이름·부서를 준다(목록·이메일 없음, 회원마다 1분 10번). |

### 템플릿·저장소

#### 템플릿 관리 구현 계약 (S15P31A406-358)

- 관리자가 플랫폼 DB의 표준 템플릿(`template`)을 운영 관리 「템플릿 관리」에서 고칩니다. 바꿀 수 있는 것은 설명·저장소 주소·상태뿐입니다. 이름은 `gscode.yaml`의 `type`이자 앱 타입 대응(`TemplateAppTypes`, S15P31A406-340)의 기준이라 바꾸지 않습니다. 새 템플릿 추가·삭제는 앱 타입 대응 코드도 바꿔야 하므로 API로 두지 않고 화면에 안내만 둡니다. 스키마는 바꾸지 않았습니다.
- **TMPL-04 항목**: `{ "templateId", "name", "description", "repoUrl", "status", "appType", "appCount", "updatedAt" }`. 지원이 끝난(`DEPRECATED`) 템플릿도 넣어 등록 순으로 줍니다. `appType`은 이 템플릿으로 만드는 앱 타입(`STATIC_WEBSITE`·`FE_BE`)이고 대응이 없으면 `null`, `appCount`는 이 템플릿으로 만든 폐기되지 않은 앱 수입니다. TMPL-05도 같은 항목으로 응답합니다.
- **TMPL-05 본문**: `repoUrl`(필수, 500자 이하), `status`(필수, `ACTIVE`·`DEPRECATED`), `description`(선택, 2000자 이하, 앞뒤 공백을 지우고 비면 `null`). 셋을 모두 다시 보냅니다. `name`은 받지 않지만, 화면이 목록 항목을 그대로 보낼 수 있게 지금 이름과 같으면 무시하고 다르면 400(`error.fields`의 `name`: 템플릿 이름은 바꿀 수 없습니다.)입니다. 필수 값이 없거나 형식이 틀리면 400 `ERR-COMMON-01`과 `error.fields`입니다.
- **저장소 주소**: 플랫폼 GitLab(`GITLAB_BASE_URL`의 호스트)의 `https://` 프로젝트 주소(`group/project`, 하위 그룹 가능)여야 합니다. `.git`·웹 화면 주소(`/-/tree/main`)는 받아서 `https://{GitLab}/group/project`로 다듬어 저장합니다. 형식이 틀리면 400(`fields`의 `repoUrl`)입니다. 프로젝트 등록(PROJ-04)이 이 저장소를 플랫폼 토큰으로 Fork하므로([ADR 0018](adr/0018-platform-owned-gitlab-repository.md)), 지금과 다른 저장소로 바꾸면 플랫폼 토큰으로 읽을 수 있는지 GitLab에 확인하고 못 읽으면 400(`fields`의 `repoUrl`: 플랫폼 GitLab 계정으로 읽을 수 없는 저장소입니다.)입니다. GitLab 장애나 연동 설정이 없으면 ERR-COMMON-07입니다. 같은 저장소면 GitLab을 부르지 않으므로 설명·상태만 고칠 때는 GitLab 연동이 없어도 됩니다.
- **상태**: `DEPRECATED`로 바꾸면 TMPL-01과 프로젝트 등록(PROJ-04, ERR-PROJ-03)에서 빠지고, 이미 만든 앱은 그대로입니다. `ACTIVE`로 되돌리면 다시 나옵니다. 마지막 `ACTIVE` 템플릿은 `DEPRECATED`로 바꿀 수 없습니다(ERR-TMPL-02). 새 프로젝트를 아예 만들 수 없게 되기 때문입니다. 두 관리자가 남은 둘을 동시에 바꿔도 잠금을 걸고 하나씩 셉니다.
- 관리자만 호출합니다. 보안 설정이 `/api/v1/admin/**`을 토큰 역할 `ADMIN`에게만 열고, 서비스가 DB의 현재 역할을 한 번 더 확인합니다(local 프로필은 DB 역할만 확인). MCP 도구로 열지 않습니다(`@McpExcluded`, 관리자 전용).
- **관리 화면**: 운영 관리(`ops/frontend`)의 「템플릿 관리」(`/templates`)가 운영 관리 주소의 같은 경로로 부릅니다. Gateway(`infra/helm/platform-apps/templates/httproutes.yaml`)가 운영 관리 주소의 `/api/v1/admin/templates`를 배포 플랫폼 백엔드로 보내고, 로컬 개발 서버는 `OPS_DEPLOYMENT_API_TARGET`으로 넘깁니다. 앱 관리·데이터 소스(S15P31A406-306)와 같은 방식입니다.

| ID | 이름 | Method | URL | 접근 권한 | 중요도 | MCP Tool | 설명 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| TMPL-01 | 템플릿 목록 조회 | GET | `/api/v1/templates` | 로그인 | 필수 | `list_templates` | 지원 중인(`ACTIVE`) 표준 템플릿을 등록 순으로 조회한다(페이징 없음). 항목은 `{ "templateId", "name", "description" }`이고 `name`은 `gscode.yaml`의 `type`(`frontend`, `fullstack`)과 같다. 저장소 주소는 TMPL-02에서 준다. |
| TMPL-02 | 템플릿 상세 조회 | GET | `/api/v1/templates/{templateId}` | 로그인 | 필수 | `get_template` | 저장소 주소, 포함된 AGENTS.md·표준 아키텍처·샘플 코드 요약을 조회한다. |
| TMPL-03 | 템플릿 추천 | POST | `/api/v1/templates/recommend` | 로그인 | 선택 | `recommend_template` | 기획 결과(데이터 소스, 화면 유형 등)를 받아 규칙에 따라 템플릿을 추천한다. |
| TMPL-04 | 관리자 템플릿 목록 | GET | `/api/v1/admin/templates` | 관리자 | 선택 | | 지원이 끝난 템플릿을 포함한 모든 표준 템플릿을 등록 순으로 조회한다(페이징 없음). 템플릿마다 앱 타입과 쓰는 앱 수를 함께 준다. |
| TMPL-05 | 템플릿 수정 | PUT | `/api/v1/admin/templates/{templateId}` | 관리자 | 선택 | | 설명·저장소 주소·상태를 새 값으로 바꾸고 수정한 항목을 응답한다. 이름은 바꿀 수 없다. 마지막 지원 중 템플릿은 지원 종료할 수 없다(ERR-TMPL-02). |
| REPO-01 | 저장소 만들기 | POST | `/api/v1/projects/{projectId}/repository/fork` | 소유자 | 선택 | `create_repository` | 저장소 없이 등록된 예전 프로젝트에 PROJ-04와 같은 방식으로 저장소를 만든다(템플릿 Fork, 회사 메일로 Developer 초대, 기본 브랜치 보호). 저장소 이름·경로·설명과 겹칠 때의 처리(ERR-REPO-04)도 PROJ-04와 같다. 새 프로젝트는 등록할 때 저장소가 함께 만들어진다([ADR 0018](adr/0018-platform-owned-gitlab-repository.md)). |
| ~~REPO-02~~ | ~~기존 저장소 연결~~ | ~~POST~~ | ~~`/api/v1/projects/{projectId}/repository/link`~~ | | | | 없앴다([ADR 0018](adr/0018-platform-owned-gitlab-repository.md)). 저장소는 플랫폼이 만들고, 다른 프로젝트로 옮기려면 프로젝트 이관(PROJ-10)을 쓴다. |
| REPO-03 | 저장소·클론 정보 조회 | GET | `/api/v1/projects/{projectId}/repository` | 로그인 | 선택 | `get_clone_info` | 저장소 주소, 기본 브랜치, 클론 명령을 조회한다. |
| REPO-04 | 브랜치 목록 조회 | GET | `/api/v1/projects/{projectId}/repository/branches` | 소유자, 관리자 | 필수 | `list_branches` | 배포 요청 시 고를 브랜치와 각 브랜치의 최근 커밋을 GitLab에서 바로 읽어 온다. 기본 브랜치를 맨 앞에, 나머지는 최근 커밋 순으로 최대 100개를 준다. |

### 개발 가이드·플러그인

| ID | 이름 | Method | URL | 접근 권한 | 중요도 | MCP Tool | 설명 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| GUIDE-01 | 개발 가이드 목록 | GET | `/api/v1/guides` | 로그인 | 필수 | `list_guides` | 개발 가이드 목록(표준 아키텍처, 코딩 규칙, 배포 방법)을 조회한다. |
| GUIDE-02 | 개발 가이드 상세 | GET | `/api/v1/guides/{guideId}` | 로그인 | 필수 | `get_guide` | 가이드 본문을 조회한다. |
| GUIDE-03 | 공통 모듈 샘플 코드 목록 | GET | `/api/v1/guides/samples` | 로그인 | 필수 | `list_sample_codes` | SSO 로그인, 공통 UI 컴포넌트, PostgreSQL·Athena 연계 샘플 코드 목록과 저장소 경로를 조회한다. |
| GUIDE-04 | AI 코딩 플러그인 목록 | GET | `/api/v1/plugins` | 로그인 | 선택 | | 시작 도우미의 버전·지원 환경·다운로드 경로. PC 설치 안내용이므로 MCP 제외(S15P31A406-214). |
| GUIDE-05 | 플러그인 다운로드 | GET | `/api/v1/plugins/{pluginId}/download` | 로그인 | 선택 | | pluginId=gscode의 공통 NSIS EXE(`format=exe`) 또는 기존 ZIP(기본). 파일 다운로드이므로 MCP 제외(S15P31A406-214·412). |
| GUIDE-05 | 설치기 다운로드 티켓 발급 | POST | `/api/v1/plugins/{pluginId}/download-tickets` | 로그인(Bearer) | 선택 | | 검증한 공통 EXE 한 릴리스에 대한 120초 권한. PC 설치용이므로 MCP 제외(S15P31A406-500). |
| GUIDE-05 | 브라우저 설치기 다운로드 | POST | `/api/v1/plugins/gscode/installer` | 설치기 전용 단기 티켓 | 선택 | | 폼 본문의 ticket을 검증하고 EXE를 반환. 액세스 토큰·티켓을 URL에 넣지 않는다. PC 설치용이므로 MCP 제외(S15P31A406-500). |
| GUIDE-05 | 도우미 사용자 연결 티켓 발급 | POST | `/api/v1/plugins/gscode/identity-tickets` | 로그인(Bearer) | 선택 | | 현재 회원과 도우미의 requestId·challenge에 묶인 120초 권한. 포털·PC 연결 전용 @McpExcluded(S15P31A406-470). |
| GUIDE-05 | 도우미 Git 작성자 조회 | POST | `/api/v1/plugins/gscode/launcher-identity` | 연결 티켓·verifier | 선택 | | 폼 본문의 ticket·requestId·verifier를 검증해 이름·이메일만 반환. PC 연결 전용 @McpExcluded(S15P31A406-470). |
| POLICY-01 | 가드레일 정책 조회 | GET | `/api/v1/admin/guardrail-policy` | 관리자 | 선택 | | 배포 전 체크리스트 항목, 보안 검사 차단 등급, AI 코딩 규칙 파일 버전을 조회한다. |
| POLICY-02 | 가드레일 정책 변경 | PATCH | `/api/v1/admin/guardrail-policy` | 관리자 | 선택 | | 위 항목을 변경한다. 기존 프로젝트 현업자에게 안내하고 다음 배포부터 적용한다. |
| RULE-01 | 개발 규칙 목록 | GET | `/api/v1/rules?projectType={}` | 로그인 | 필수 | `get_rules` | 앱 형태에 적용되는 지금 개발 규칙(G-01~)의 목록과 요약을 조회한다. AI가 기획을 확정하기 전과 코드를 쓰기 전에 부른다. |
| RULE-02 | 개발 규칙 상세 | GET | `/api/v1/rules/{ruleId}` | 로그인 | 필수 | `get_rule` | 지금 규칙 하나의 원문, 지키는 예시와 어기는 예시, 고치는 방법을 조회한다. 이전 플러그인이 넘기는 `policySetVersion`은 무시한다. |

#### 시작 도우미 다운로드 구현 계약 (S15P31A406-214)

포털의 공통 EXE 다운로드는 Bearer 인증으로 `POST /api/v1/plugins/gscode/download-tickets`를 먼저 호출합니다(S15P31A406-500). 응답 `data`는 `downloadUrl`(고정된 같은 Origin의 installer 경로), `ticket`, `filename`, `sha256`, `expiresAt`입니다. 발급 전에 릴리스·메타데이터·EXE를 검증합니다. 프론트는 전체 EXE를 Blob으로 받지 않고 숨은 같은 Origin iframe을 대상으로 `application/x-www-form-urlencoded` POST를 제출합니다. 티켓은 폼 본문에만 넣으며 쿼리는 거절합니다. 이 POST 하나만 기존 JWT 필터 대신 설치기 전용 티켓을 검증하며 나머지 API는 Bearer 인증을 유지합니다. 오류 JSON은 attachment 없이 반환하고 포털에서 재시도 안내를 표시합니다. 해당 POST만 `X-Frame-Options: SAMEORIGIN`을 사용하며 다른 응답의 framing 정책은 유지합니다.

티켓은 EXE 한 릴리스의 도우미 버전·원본 ZIP 해시·EXE 해시와 유효기간을 묶으며 다른 릴리스·용도로 사용할 수 없습니다. 동일한 공유 키를 사용하는 모든 pod에서 검증하고 120초 안의 재시도는 허용합니다(일회용 티켓 아님). 만료·변조·다른 릴리스는 ERR-PLUGIN-03(403), 키 미설정·설치 파일 검증 실패는 ERR-PLUGIN-02(503)입니다. 발급·다운로드·오류는 no-store이며 인증값·티켓을 로그에 쓰지 않습니다. [상세 계약·측정](../03-conventions/launcher-download.md), [ADR 0046](adr/0046-launcher-download-ticket-cache.md)을 따릅니다. 기존 GET 파일 API는 이전 클라이언트 호환을 위해 유지합니다.

GUIDE-05의 선택 쿼리는 `format=zip|exe`(기본 zip), `client=codex|claude`(ZIP 기본 codex), `includeDocker=true|false`(ZIP 기본 false)입니다. 기존 ZIP은 client별 CMD와 고정한 설치 옵션을 유지합니다. 공통 EXE는 도구·Docker 선택에 관계없이 같은 파일이며 NSIS에서 설치 항목을 고릅니다. 등록하지 않은 format은 400(ERR-COMMON-01)입니다. 두 형식 모두 실제 파일 전체의 SHA-256을 X-Content-SHA256으로 반환합니다.

EXE는 사용자와 무관한 `GSCode-Setup-<버전>.exe`이며 작성자 티켓을 포함하지 않습니다. 설치·복구의 사용자 조회를 제거했습니다. 포털의 설치 확인 때 도우미의 요청 UUID와 SHA-256 challenge를 JSON `{requestId, challenge}`로 `identity-tickets`에 보내 현재 로그인 회원의 120초 HMAC 티켓을 받습니다. 포털은 티켓을 로컬 HTTP POST 본문으로 전달하고 도우미는 메모리의 원본 verifier로 `launcher-identity`에 폼 `{ticket, requestId, verifier}`를 보냅니다. 설치기 릴리스에 의존하지 않으며 서명·만료·요청·SHA-256 proof·회원 활성 상태를 검사합니다. 조회 쿼리는 거절하고 UTF-8 JSON `data: {name, email}`만 반환합니다. 두 응답은 no-store입니다. 발급 요청·challenge 형식 오류는 400, 연결 티켓·요청·proof·만료·회원 불일치는 403(ERR-PLUGIN-04)입니다. 기존 `/installer-identity`는 제공하지 않습니다. 다운로드 권한과 사용자 연결 권한은 서로 사용할 수 없습니다. [시작 도우미](../03-conventions/start-launcher.md), [ADR 0057](adr/0057-launcher-identity-loopback.md)을 따릅니다.

`format=exe`는 로컬 `gscode.launcher.installer-path`가 지정되면 EXE·같은 이름의 JSON을 읽고, 미지정 시 LAUNCHER_S3_BUCKET(미설정 환경은 RULES_BUCKET)의 `launchers/production/<도우미 버전>/<원본 ZIP SHA-256>/`에서 읽습니다. S3는 release.json 완료 마커를 먼저 확인합니다. 환경 주소·두 버전·원본 ZIP·EXE 체크섬이 모두 일치해야 인증된 사용자에게 제공합니다. 미설정·누락·미완료·손상·불일치는 ERR-PLUGIN-02(503)입니다. 파일명은 `GSCode-Setup-<도우미 버전>.exe`, Content-Type은 application/vnd.microsoft.portable-executable입니다. 요청 중 컴파일하지 않으며 S3 URL·AWS 자격 증명을 브라우저에 노출하지 않습니다. 공개 API 계약과 MCP 제외 사유는 유지합니다.

GUIDE-04에는 기존 `version`(AI 플러그인 버전)과 별도로 `launcherVersion`(도우미 버전), `installerDownloadPath`(`/api/v1/plugins/gscode/download?format=exe`)를 추가합니다. 기존 `downloadPath`는 ZIP 경로로 유지합니다.


GUIDE-04 응답은 data 배열이고 각 항목은 pluginId, name, version, platforms([WINDOWS_CODEX, WINDOWS_CLAUDE]), downloadPath입니다. GUIDE-05는 application/zip, Content-Disposition: attachment; filename=GSCode-Start-Codex-Windows.zip 또는 GSCode-Start-Claude-Windows.zip, Cache-Control: no-store, X-Content-SHA256(파일 전체 SHA-256)을 반환합니다. ZIP 안에는 선택한 도구에 따라 GSCode-Codex-설치하기.cmd 또는 GSCode-Claude-설치하기.cmd 하나를 제공합니다. 묶음의 bundle.json은 서버가 설정한 MCP·포털·GitLab 주소와 파일별 체크섬을 담습니다. 토큰·계정 비밀값은 포함하지 않습니다. 미등록 pluginId는 ERR-PLUGIN-01(404), 잘못되었거나 준비되지 않은 서버 주소 설정은 ERR-PLUGIN-02(503)입니다. 두 API는 인증이 필요하며 사용자 PC 설치용이므로 @McpExcluded입니다. [설치·실행 계약](../03-conventions/start-launcher.md), [ADR 0027](adr/0027-windows-start-launcher.md)을 따릅니다.

#### 개발 규칙 조회 구현 계약 (S15P31A406-170)

규칙의 원본은 플랫폼 Git 저장소의 `development-guardrail/policies/`이고, master에 병합되면 CI가 S3에 올립니다([ADR 0040](adr/0040-rules-from-git-separate-from-jenkins.md), S15P31A406-436). 파일 형식은 [`policies/README.md`](../../../development-guardrail/policies/README.md)에 있습니다.

- **규칙 버전은 없습니다.** RULE-01·02는 지금 올라가 있는 규칙을 돌려줍니다. 이력은 Git이 남기며, 지금 규칙이 어느 커밋인지는 운영 관리 「개발 규칙」(OPS-14)에서 봅니다. 이전 플러그인이 RULE-02에 `policySetVersion`을 넘겨도 무시합니다(MCP 입력에는 호환용으로 남김).
- **개발 규칙은 배포와 상관이 없습니다.** AI 에이전트가 개발하는 동안 읽는 안내이고, 배포 요청(DEP-01)은 규칙을 읽지 않으며 Jenkins에도 규칙을 넘기지 않습니다. Jenkins는 `infra/jenkins`에 정의된 검사를 늘 모두 실행합니다.
- **`projectType`**: `frontend` 또는 `fullstack`입니다. 사용자 저장소의 `gscode.yaml` `type`과 같은 값이라 대문자 열거형 규칙의 예외입니다. 기획 중에는 프로젝트 ID가 없고, 프로젝트를 만든 뒤에도 사용자 저장소에는 `type`만 있으므로 `projectId`는 받지 않습니다. 값이 없거나 다르면 ERR-COMMON-01입니다.
- **탐지 방법은 주지 않습니다.** 응답에는 규칙 문장, 이유, 예시, 고치는 방법만 담고, 검사가 위반을 찾는 방법(정규식, 검사 대상 파일, 기준값)은 담지 않습니다. 탐지 방법을 알면 AI가 검사를 피하는 코드를 쓸 수 있기 때문입니다.
- **조회 실패는 빈 목록이 아닙니다.** 규칙을 한 번도 읽지 못했으면 빈 `rules`를 돌려주지 않고 ERR-RULE-03(503)으로 응답합니다. AI는 이것을 "규칙 없음"으로 해석하지 않고, 사용자에게 규칙을 불러오지 못했다고 알립니다. 한 번 읽은 뒤의 저장소 장애나 CI가 올리는 도중의 빈틈에는 마지막으로 읽은 규칙을 계속 돌려줍니다.
- **아직 올리지 않았으면 ERR-RULE-06입니다.** 규칙 저장소에 목록(`rules/manifest.json`)이 없으면(새 환경, CI가 처음 올리기 전) RULE-01·02가 503 ERR-RULE-06 「개발 규칙이 아직 준비되지 않았습니다. 관리자에게 문의해 주세요.」로 응답합니다. 다시 불러도 같으므로 MCP 오류는 `retryable: false`이고, AI는 다시 부르지 않고 관리자에게 문의하라고 안내합니다. master CI가 규칙을 올리면 풀립니다.

RULE-01 응답 (`data`):

| 필드 | 설명 |
| --- | --- |
| `policySetId` | 규칙 이름. 규칙이 한 벌뿐이라 `gscode`로 고정 |
| `rules[]` | `ruleId`, `ruleVersion`, `title`, `severity`(`BLOCK`/`WARN`/`INFO`), `appTypes[]`, `summary`. `ruleId` 순서로 준다. |

RULE-02 응답 (`data`): RULE-01 항목의 필드에 아래를 더합니다.

| 필드 | 규칙 파일에서 가져오는 곳 |
| --- | --- |
| `policySetId` | `gscode` |
| `text` | `## 규칙`, `## 이유` 절 (Markdown) |
| `examples.valid`, `examples.invalid` | `## 지키는 예시`, `## 어기는 예시` 절 (Markdown) |
| `remediation.message` | `## 고치는 방법` 절 (Markdown) |
| `remediation.autoFixAllowed` | 머리말 `auto_fix_allowed`. AI가 사용자에게 묻지 않고 고쳐도 되는지 |

오류: 없는 규칙은 ERR-RULE-01, 규칙을 읽지 못하면 ERR-RULE-03, 아직 올리지 않았으면 ERR-RULE-06입니다.

#### 개발 규칙 저장·업로드 (S15P31A406-169, S15P31A406-436)

S3 호환 저장소의 고정 위치 `rules/`에 지금 규칙 한 벌만 둡니다. 운영은 가이드 버킷, 로컬은 SeaweedFS의 비공개 `gscode-rules` 버킷이며 정적 앱 버킷과 분리합니다. 배포 백엔드와 운영 관리 백엔드는 읽기만 하고 같은 RULES_BUCKET·RULES_ENDPOINT·RULES_ACCESS_KEY·RULES_SECRET_KEY로 설정하며, 운영은 endpoint와 키를 비워 AWS 자격 증명 체인(Pod Identity)을 사용합니다. 형식·검증·저장 코드는 백엔드 공통 모듈 `common/rules`(`DeployedRules`)에 있습니다.

- `rules/manifest.json`: `{ "files": ["backend/G-06.md", "common/G-01.md"], "commitSha": "…", "uploadedAt": "…" }`. `commitSha`는 올린 플랫폼 저장소 커밋이고, 로컬에서 커밋 없이 올리면 없습니다.
- `rules/<영역>/<ID>.md`: 규칙 원문. 개별 파일 64 KiB, 최대 100개. 공개 본문 절 외의 내용은 거절합니다.
- master에 병합되면 GitLab CI `upload-rules`가 `./gradlew :deployment:publishRules`로 올립니다. 모든 파일을 검증한 뒤 규칙 파일을 덮어쓰고, 마지막에 목록을 바꾸고, 목록에 없는 이전 파일을 지웁니다. 버전은 두지 않습니다. 로컬 E2E도 같은 명령으로 올립니다.
- 배포 백엔드는 목록과 파일을 5초마다 다시 읽습니다. 읽지 못하면 마지막으로 읽은 규칙을 계속 쓰고, 빈 규칙으로 대신하지 않습니다.
- projectType의 frontend는 STATIC_WEBSITE·FE_ONLY, fullstack은 FE_BE·FE_BE_DB에 대응합니다. 기존 앱 열거형은 변경하지 않습니다. 새 프로젝트는 STATIC_WEBSITE·FE_BE만 만들고(PROJ-04), FE_ONLY·FE_BE_DB는 이미 저장된 앱의 지난 기록입니다.

### 배포 요청·CI/CD

#### 배포 ID: deploymentId와 publishRequestId

개발 배포와 공개 배포 요청은 서로 다른 것이라 ID도 따로 씁니다. 같은 이름을 섞어 쓰지 않습니다.

| ID | 가리키는 것 | 모양 | 원본 | 쓰는 API |
| --- | --- | --- | --- | --- |
| `deploymentId` | 개발 배포 한 번(Jenkins 파이프라인 실행) | 문자열 `"3-5f0c2a7e…"` (`{프로젝트 ID}-{UUID}`) | Jenkins 빌드 기록([ADR 0010](adr/0010-jenkins-build-record-dispatch-job.md)). 앱마다 최근 한 건은 DB `app.develop_deployment_id`([ADR 0031](adr/0031-dev-deploy-status-summary-in-db.md)) | DEP-01 응답, DEP-04, DEP-06, DEP-08~10, DEP-16, DEP-17, DEP-19, DEP-20, PROJ-02·PROJ-08의 `latestDevDeployment` |
| `publishRequestId` | 공개 배포 요청(공개 심사) 한 건 | 숫자 `12` | DB `publish_request.publish_request_id` | DEP-02 응답, DEP-05, DEP-14, DEP-18, DEP-21, DEP-22, APR-01~04, APR-06, HOOK-05 |

- 공개 배포는 승인 시점에 개발 pod를 승격할 뿐 따로 배포를 실행하지 않으므로([ADR 0011](adr/0011-promote-dev-pod-on-approval.md)) `deploymentId`가 없습니다.
- 공개 심사를 `app_id`로 가리키지 않습니다. 한 앱에는 심사 기록(보완 요청, 취소, 업데이트, 지난 반려)이 쌓이고, 승인자가 본 요청과 다른 요청이 처리되면 안 되기 때문입니다.
- 두 종류를 함께 보여 주는 목록(DEP-03, DEP-11)은 항목마다 `type`(`dev`, `release`)을 담고, `dev`는 `deploymentId`, `release`는 `publishRequestId`를 채웁니다(다른 쪽은 `null`).

#### 배포 요청 구현 계약 (S15P31A406-45)

- 두 API 모두 소유자만 요청할 수 있고, 끝까지 기다리지 않으므로 202 Accepted로 응답합니다. 공개 심사 규칙은 [ADR 0011](adr/0011-promote-dev-pod-on-approval.md)을 따릅니다.
- **DEP-01** 본문은 `{ "gitRef": "main" }`이고, 앱 전용 DB를 켜거나 끌 때만 `appDatabase`(`true`·`false`)를 더합니다([확인용 배포 테스트 DB](#확인용-배포-테스트-db-dep-010609-s15p31a406-346)). `gitRef`는 브랜치 이름이나 커밋 SHA이고, GitLab 저장소에 없으면 ERR-DEP-02입니다. 저장소를 연결하지 않았으면 ERR-REPO-03, 승인 대기 중인 공개 심사가 있으면 ERR-DEP-08, 운영 관리 정리 작업(중단·재시작·삭제 등)이 진행 중이거나 보관된(`ARCHIVED`) 앱이면 ERR-SVC-01(409)입니다(S15P31A406-318). 중단을 마친(`STOPPED`) 앱은 받습니다(S15P31A406-399). 확인용 주소만 새 release로 다시 뜨고 공개 주소의 release는 멈춘 채이며, 테스트 DB는 중단 때 지운 공개 DB를 중단 백업으로 먼저 되살린 뒤 복제하고, 공개 DB가 없는(공개 전) 앱은 테스트 DB를 중단 백업으로 만듭니다. 공개 이력과 상관없이 중지 전 데이터로 다시 시작합니다(S15P31A406-504). 이 요청을 앱을 쓴 것으로 보아 `app.last_accessed_at`을 지금으로 남겨 중단 앱 삭제 예정일을 그날 + 90일로 미룹니다. 응답은 `{ "data": { "deploymentId": "3-5f0c...", "status": "QUEUED" } }`이고, 진행 상황은 DEP-06으로 봅니다. 요청을 받으면 앱의 최근 확인용 배포를 이 배포 ID와 `BUILDING`으로 기록합니다(PROJ-02·PROJ-08의 `latestDevDeployment`). Jenkins 실행 요청이 실패하면 기록하지 않습니다.
- **DEP-02** 본문은 `{ "imageName": "...", "changeLog": "...", "dataSourceIds": [1, 2], "accessScope": { "companyWide": false, "departments": ["재무팀"], "memberIds": [7] } }`입니다.
  - `imageName`은 개발 환경에서 확인한 버전으로, 프로젝트 상세(PROJ-02)의 `developImageName`을 그대로 보냅니다. 지금 개발 환경에 떠 있는 이미지와 다르면 ERR-DEP-09입니다(화면을 연 뒤 다시 배포한 경우, 아직 개발 배포를 마치지 않은 경우). 이미 공개된 이미지(`deployImageName`)와 같은 버전도 받습니다. 코드는 그대로 두고 공개 범위·사용 데이터만 바꾸거나 중단된 앱을 코드 변경 없이 다시 운영하려는 요청이며, 승인하면 이미지·release는 그대로이고 공개 범위·데이터 권한만 바뀝니다(APR-03, S15P31A406-423). 예전에 쓰던 ERR-DEP-10은 더 이상 쓰지 않습니다. 운영 관리 정리 작업이 진행 중이거나 보관된(`ARCHIVED`) 앱이면 ERR-SVC-01(409)입니다(S15P31A406-318). 중단된(`STOPPED`) 앱은 받되, 중단 뒤 확인용 배포를 다시 하지 않아 확인용 주소의 release가 멈춰 있으면 ERR-DEP-14(409)입니다(S15P31A406-399).
  - `changeLog`(2000자 이하)는 승인자가 읽을 변경 내용이고, `dataSourceIds`는 공개 후 쓸 데이터 소스(비워도 됨, 데이터 소스 목록 DS-01에 없는 ID는 ERR-PROJ-05)입니다. 화면은 앱에 등록된 데이터 소스를 기본으로 고르고, 현업자가 DS-01 목록에서 더하거나 뺍니다. 인증 설정은 받지 않습니다(플랫폼 JWT로 고정).
  - `accessScope`(필수)는 운영(공개) 주소를 열 공개 범위입니다([공개 범위](#공개-범위-구현-계약-s15p31a406-418)). 공개 요청마다 새로 고르며 이전 요청 값을 자동으로 채우지 않습니다. 없으면 400 `error.fields`의 `accessScope`: 필수 값입니다. 사내 전체(`companyWide`)·부서(`departments`)·사용자(`memberIds`)를 함께 고를 수 있고, 셋 다 비면 `accessScope`: 공개 범위를 하나 이상 고르세요. 부서는 앞뒤 공백과 중복을 지우고 1~100자·최대 50개이며 활동 중인 회원의 부서(SCOPE-01)여야 합니다(아니면 `accessScope.departments`). 사용자는 중복을 지우고 최대 200명이며 활동 중인 회원이어야 합니다(아니면 `accessScope.memberIds`). 모두 400 ERR-COMMON-01입니다.
  - 승인 대기 요청이 이미 있으면 ERR-DEP-03입니다. 응답은 `{ "data": { "publishRequestId": 12, "projectId", "status": "PENDING", "imageName", "dataSourceIds", "accessScope", "requestedAt", "ragResult" } }`이며, `publishRequestId`를 공개 요청 상세(DEP-14)와 승인 API(APR-02~04)에 그대로 씁니다.
  - `ragResult`는 기획서 보안 검사 요약 `{ "status": "PASS" | "FAIL", "failedFeatures": [{ "name", "verdict", "description", "suggestion", "citations" }] }`이고 RAG가 꺼져 있으면 `null`입니다. `FAIL`이어도 요청은 접수된 것이며, AI 도구와 포털은 `failedFeatures`를 「승인자가 함께 볼 항목」으로 요청자에게 알립니다([공개 요청 보안 검사](#공개-요청-보안-검사-dep-02-s15p31a406-489)). DEP-14 응답에도 같은 모양의 `ragResult`가 있습니다.
  - 요청을 저장한 뒤 Trivy 보안 검사 Job을 실행합니다(`trivy_result`는 비운 채, 결과는 승인자가 APR-02로 봄). 실행하지 못해도 요청은 그대로입니다([공개 요청 Trivy 검사](#공개-요청-trivy-검사-hook-05-apr-06-s15p31a406-76)).
  - 「앱 전용 DB」 데이터 소스가 든 요청은 승인 때 공개 DB를 새로 만들므로, 앱 DB 공간이 모자라면 요청을 저장하기 전에 ERR-ADB-01(409)로 거절합니다(ADR 0035 13절 1차 차단, S15P31A406-346). 앱 DB 기능이 꺼진 서버는 보지 않습니다.
  - 앱 전용 DB를 켠 앱(DEP-01 `appDatabase: true`)은 `dataSourceIds`에 「앱 전용 DB」가 없어도 요청에 넣습니다. 심사한 pod가 테스트 DB를 쓰므로, 빠지면 승인이 공개 DB 전환 없이 테스트 DB째 공개해 공개 pod가 공용 데이터·Athena 값을 받지 못하기 때문입니다(S15P31A406-511). 응답의 `dataSourceIds`에도 들어갑니다.
- 앱 행을 잠그고 확인하므로 DEP-01, DEP-02, 웹훅(HOOK-01)이 같은 앱에 동시에 들어와도 규칙이 지켜집니다. DB에도 앱마다 승인 대기 요청을 하나로 막는 부분 UNIQUE 인덱스(`uk_publish_request_app_pending`)가 있습니다.
- 심사 요청 전에 시작한 개발 배포가 심사 도중 끝나면, 웹훅은 그 이미지를 개발 배포 이미지로 기록하지 않습니다. 심사 대상이 바뀌지 않게 하기 위해서이며, 새 이미지를 올리려면 심사를 취소하고 다시 배포합니다.
- 운영 관리 작업이 진행 중일 때 끝난 빌드는 이미지를 기록·배포하지 않습니다. 중단 완료 뒤 담당자가 새로 요청한 확인용 배포는 허용하며 앱은 STOPPED로 유지하고 확인용 주소만 엽니다(S15P31A406-399). 관리자 중단 앱의 복구에는 중단 뒤 성공한 확인용 배포가 필요합니다. Jenkins 대기열만 취소한 경우에는 완료 웹훅이 없으므로 중단 절차가 BUILDING을 CANCELED로 정리합니다(ADR 0051).

#### 확인용 배포 상태·취소·빌드 로그 구현 계약 (S15P31A406-290)

배포 포털이 확인용 배포의 진행 상태를 보여 주도록, 앱마다 최근 확인용 배포 한 건의 상태와 배포 ID를 DB(`app.develop_deploy_status`, `app.develop_deployment_id`)에 둡니다([ADR 0031](adr/0031-dev-deploy-status-summary-in-db.md), [DB 변경 0004](db-changes/0004-2026-10-27-app-develop-deploy-status.md)). 배포 이력의 원본은 그대로 Jenkins 빌드 기록입니다.

- **상태**(`latestDevDeployment.status`): `BUILDING`(요청 접수, 빌드 중) → 빌드 실패면 `FAILED`, 중단되면 `CANCELED` / 빌드 성공이면 배포 정의를 커밋하고 `DEPLOYING`(확인용 주소에 반영 중) → Argo CD 반영이 끝나면 `SUCCEEDED`, 커밋 뒤 유예 5분이 지나도 release가 Degraded이거나 커밋 뒤 10분 안에 반영되지 않으면 `FAILED`. 이름은 DEP-06의 배포 상태와 맞춥니다.
- **반영 판정의 유예와 시간 초과**(S15P31A406-372): 커밋 직후의 일시적인 Degraded로는 실패를 확정하지 않습니다.
  - 주소(routing) Application의 Degraded·OutOfSync는 release의 Service가 생기기 전 잠깐 나타나므로 시간 초과(10분)로만 실패로 봅니다.
  - release Application의 Degraded는 새 pod가 startup·readiness probe를 기다리거나 앱 환경 변수 ExternalSecret이 아직 Secret을 만들지 못한 동안(Argo CD는 ExternalSecret이 `Ready=False`면 Degraded로 봄) 잠깐 나타나므로, 커밋 뒤 유예 5분(앱 차트 startupProbe의 최대 대기와 같음)이 지나도 Degraded일 때만 실패입니다.
  - 기준 시각은 release 파일을 새로 만든 배포 정의 커밋입니다. GitLab 경로 이력은 내용이 비슷한 이전 release 파일까지 이어 붙이므로, 이력의 마지막 커밋이 아니라 그 경로를 새로 만든 커밋을 찾습니다.
  - Argo CD는 리비전마다 한 번만 알리므로, 배포 플랫폼은 커밋 뒤 유예와 시간 초과가 지날 때 한 번씩 다시 확인합니다(pod 메모리, 재시작하면 잊음).
  - 반영 판정으로 `FAILED`가 된 최근 배포가 나중에 Synced·Healthy로 반영된 것이 HOOK-04에서 확인되면 `SUCCEEDED`로 바로잡고 썸네일 자동 촬영을 다시 겁니다. 빌드 실패·플랫폼 실패는 배포 정의를 커밋하지 않았으므로 바로잡지 않습니다.
- **플랫폼 실패**(S15P31A406-371): HOOK-01이 성공한 빌드를 배포 정의에 넣지 못하면(앱 환경 변수 목록을 읽지 못함, 배포 정의 저장소 호출 실패 등 ERR-COMMON-07) 이미지를 기록하지 않고 `FAILED`로 끝내며 204로 응답합니다. 환경 변수 목록을 못 읽은 채 배포하면 비밀값 없이 앱이 뜰 수 있어, 변수가 없는 앱이라도 진행하지 않습니다. DEP-06은 Jenkins 빌드가 성공이라도 최근 배포가 이 상태(커밋 없음, `FAILED`)면 `FAILED`, `failedStage: "Platform"`, `platformFailure: true`로 주고 DEP-09는 코드를 고치지 말고 다시 요청하라고 안내합니다. 원인은 배포 플랫폼 ERROR 로그(저장소 종류·AWS 오류 코드, 배포 ID)로 관리자가 확인합니다.
- **화면은 DB만 읽습니다.** PROJ-02·PROJ-08은 Jenkins·Argo CD를 부르지 않습니다. 결과를 알리는 쪽이 상태를 바꿉니다. Jenkins 웹훅(HOOK-01)이 빌드 결과를, Argo CD 웹훅(HOOK-04)이 반영 결과를, 배포 취소(DEP-16)가 취소와 웹훅 누락 바로잡기를 맡습니다. 화면은 빌드 중·반영 중인 동안만 몇 초 간격(3초부터 1.5배씩 늘려 최대 15초)으로 다시 읽고, 화면을 떠나면 멈춥니다.
- **중복·순서**: 앱 행을 잠그고, 최근 배포 ID가 같고 아직 진행 중일 때만 상태를 바꿉니다. 앞선 배포의 웹훅, 끝난 배포에 늦게 온 알림, 같은 알림의 재전송은 상태를 바꾸지 않습니다. 반영 중에서 빌드 중으로 되돌리지 않습니다.
- **반영 알림을 받지 않는 경우**: Argo CD 연동(`ARGOCD_BASE_URL`, `ARGOCD_TOKEN`)이나 웹훅 토큰(`ARGOCD_WEBHOOK_TOKEN`)이 없는 환경, 배포 정의를 커밋하지 않은 성공 빌드(배포 정의 저장소 설정 없음, digest 없는 산출물, 공개 심사 중에 끝난 빌드)는 빌드가 성공하면 바로 `SUCCEEDED`입니다(DEP-06의 개발 배포 단계 `NOT_RUN`과 같은 기준).
- **취소한 배포**: 최근 배포가 `CANCELED`이면, 멈추기 직전에 빌드가 성공해 웹훅이 와도 이미지를 기록하거나 배포하지 않습니다.
- **DEP-10 빌드 로그**: 응답은 `{ "data": { "deploymentId", "buildNumber", "log", "truncated" } }`입니다.
  - 앱 Job 빌드의 Jenkins `consoleText`를 읽되 뒷부분 512KiB만 남깁니다(`truncated: true`, 잘린 첫 줄은 버림). 앱 Job이 빌드를 시작하기 전에 끝났으면 입구 Job 빌드의 로그를 줍니다(`buildNumber: null`). 진행 중이면 그때까지의 로그입니다.
  - 비밀값은 Jenkins가 가린 값(자격 증명 바인딩) 위에, 사용자 코드가 출력했을 수 있는 흔한 형식(GitLab·GitHub·Slack 토큰, AWS 액세스 키 ID, JWT, PEM 개인키, `Authorization` 헤더, 주소 안의 비밀번호, `PASSWORD=`·`token:`처럼 이름 뒤에 붙은 값)을 `****`로 한 번 더 가립니다.
  - 담당 현업자와 관리자만 봅니다(그 밖은 ERR-COMMON-03). 형식이 틀리거나 Jenkins에 빌드가 없는(대기열에만 있음, 보관 기간 90일 지남) 배포 ID는 ERR-DEP-01입니다.
  - MCP 도구 `get_build_logs`는 응답 상한(약 9KB)을 넘으면 `log`의 앞부분부터 잘라, 실패 원인이 있는 끝부분을 남깁니다. 실시간 로그(스트리밍·주기적 조회)는 주지 않습니다.
- **DEP-16 확인용 배포 취소**(사용자 요청으로 추가): 담당 현업자와 관리자가 합니다(그 밖은 ERR-COMMON-03). 앱 행을 잠그고 그 배포의 실제 상태를 한 번 확인합니다.
  - Jenkins에서 대기 중이거나 빌드 중이면 입구 Job 빌드·대기열 항목·앱 Job 빌드를 멈추고 `CANCELED`로 둡니다.
  - 이미 끝났으면 멈추지 않습니다. 최근 배포가 `BUILDING`으로 남아 있으면(웹훅을 놓침) Jenkins 결과로 바로잡고, 성공한 빌드는 웹훅처럼 이미지를 기록하고 배포 정의를 커밋합니다.
  - 최근 배포가 `DEPLOYING`이면 배포 정의를 이미 커밋했으므로 멈추지 않습니다. Argo CD 반영 결과를 한 번 확인해 끝났으면 결과로 바꿔 돌려주고, 아직 반영 중이면 ERR-DEP-12입니다.
  - 응답은 200 `{ "data": { "deploymentId", "status" } }`이고 `status`는 위 상태 값입니다(최근 배포가 아닌 배포는 Jenkins 결과를 그대로 옮김). 없는 배포는 ERR-DEP-01입니다.
  - Jenkins 플랫폼 계정에 `Job/Cancel` 권한이 필요합니다([infra/jenkins 계정과 권한](../../../infra/jenkins/README.md#계정과-권한)).
  - Jenkins는 빌드 중단·대기열 취소 뒤 302로 빌드·대기열 페이지로 보내고, 대기열 취소는 버전에 따라 404를 주기도 합니다. 플랫폼은 Jenkins 호출에서 리다이렉트를 따라가지 않고 2xx·3xx·404를 멈춘 것으로, 그 밖의 4xx·5xx만 실패(ERR-COMMON-07)로 봅니다(S15P31A406-325).
- **HOOK-04 Argo CD 웹훅**: Argo CD Notifications가 `gscode-apps` 프로젝트 Application이 지금 커밋으로 Synced·Healthy가 되거나 Degraded가 될 때 리비전마다 한 번씩 보냅니다(`infra/k8s/eks/argocd-values.yaml`, 로컬 `infra/k8s/local/argocd-values.yaml`).
  - 본문은 `{ "application", "project", "revision", "syncStatus", "healthStatus" }`이고 `application`만 필수입니다(빠지면 ERR-COMMON-01).
  - 플랫폼은 Application 이름(`<도메인>-<프로젝트 ID>-r<해시>`, `<도메인>-<프로젝트 ID>-routing`)으로 앱을 찾아, 최근 배포가 `DEPLOYING`(또는 바로잡을 수 있는 `FAILED`)이고 그 배포의 release·주소 Application일 때만 DEP-06과 같은 판정을 Argo CD API로 한 번 실행합니다. 본문의 상태는 로그에만 남기므로, 커밋 직후 주소 Application의 `OutOfSync`·`Degraded` 알림만으로는 실패가 되지 않습니다. 그 밖의 알림(플랫폼 Application, 다른 배포)은 204로 받고 넘깁니다.
  - `X-GSCode-Webhook-Token` 헤더로 인증하되 Jenkins 웹훅과 다른 토큰(`ARGOCD_WEBHOOK_TOKEN`)을 씁니다(ERR-HOOK-01).
- **웹훅이 오지 않으면** 상태가 진행 중으로 남습니다. 반영 중이면 배포 플랫폼이 커밋 뒤 유예·시간 초과가 지날 때 다시 확인합니다. 그래도 남으면(재시작 등) 빌드 중은 포털의 [취소](DEP-16)가 실제 결과를 확인하고, 반영 중은 MCP `cancel_dev_deploy`가 반영 결과를 한 번 확인합니다. 다시 배포하면 새 배포로 바뀝니다.

#### 실패 사유 조회 (DEP-09, S15P31A406-169)

응답 `data`는 deploymentId, status, failedStage, failures[], truncated, platformFailure, warnings[], warningCount입니다. 개발 규칙과 Jenkins 검사는 별개라 규칙 버전(`policySetVersion`)은 없습니다(ADR 0040). 실패 항목은 ruleId(없으면 null), title, location({path,line} 또는 null), detail(검사 원문, 최대 4,000자), fixRequest(플랫폼이 만든 수정 요청), secretExposed를 담습니다. 실패가 아니면 빈 failures, 결과 파일이 없는 실패는 단계 단위 안내를 반환합니다. 최대 50개이며 초과는 truncated입니다. G-01 원문은 숨기고 이미 push된 비밀정보는 키 폐기·재발급을 안내합니다. 위치가 없는 G-07(기반 이미지 OS 패키지의 취약점)은 코드를 고치지 말고 플랫폼 관리자에게 기반 이미지 갱신을 요청하라고 안내합니다. 단계에는 기존 name과 고정 key(VERIFY/BUILD/LINT/TEST/PUSH_IMAGE/SECURITY_SCAN/DEPLOY_DEV/PLATFORM), 한국어 label(`규칙 검증`·`빌드`·`Lint 검사`·`테스트`·`이미지 저장`·`보안 검사`·`개발 배포`·`플랫폼 처리`)을 함께 반환합니다.

**경고(S15P31A406-76, [ADR 0047](adr/0047-app-build-lint-trivy-and-publish-review-results.md))**: `warnings[]`는 빌드를 막지 않은 검사 결과(Lint 경고와 줄 단위 Lint 끄기 주석, MEDIUM 이하·고칠 버전이 없는 취약점, 확실하지 않은 개인정보 모양, 취약점 DB 갱신 실패)입니다. 항목은 실패 항목과 같은 모양이고 최대 50개입니다. `warningCount`는 결과 파일의 전체 경고 건수입니다(Jenkins는 결과 파일에 앞 100건만 남김). 빌드가 성공해도 경고가 있을 수 있습니다. fixRequest는 Jenkins 문구가 아니라 「규칙을 확인하고 사용자가 원할 때만 고쳐라, 배포를 막지 않는다」는 플랫폼 안내입니다. DEP-06은 `warningCount`만 줍니다.

#### 플랫폼 쪽 실패 구분 (DEP-06·DEP-09, S15P31A406-243)

앱 단계가 모두 끝난 뒤 플랫폼 쪽 처리(결과 알림 웹훅 등)가 실패해 Jenkins가 빌드를 실패로 끝내면, 앱 코드 문제가 아니라고 알립니다. 새 판정 기록을 두지 않고 이미 읽는 Jenkins 빌드 기록과 결과 파일(pipeline-result.json)로 정합니다.

- **판정 기준**: 배포 상태가 `FAILED`이고, 결과 파일이 있고, 결과 파일의 앱 단계(`Verify`, `Build`, `Lint`, `Test`, `Push Image`, `Security Scan`)가 모두 `SUCCESS`이며 실패·중단된 단계와 실패 항목(`failures`)이 없으면 플랫폼 쪽 실패입니다. Lint·Security Scan이 생기기 전(S15P31A406-76) 결과 파일은 두 단계가 없어도 나머지 네 단계가 모두 성공이면 같은 판정입니다.
- 앱 단계가 하나라도 실패·중단됐거나, 결과 파일이 없거나, 단계가 빠져 판정할 수 없거나, 상태가 `CANCELED`면 지금처럼 응답합니다(`platformFailure: false`).
- **DEP-06**: `platformFailure: true`를 더하고, 마지막 단계로 `Platform`(key `PLATFORM`, label `플랫폼 처리`, `FAILURE`)을 붙이며 `failedStage`를 `Platform`으로 둡니다. 다른 경우 `platformFailure`는 `false`이고 기존 필드의 의미는 그대로입니다.
- **DEP-09**: 같은 `platformFailure`, `failedStage`를 담고, 실패 항목은 코드 수정 대신 다시 요청·문의를 안내합니다. 빌드 로그 원문은 담지 않습니다.

```json
{
  "data": {
    "deploymentId": "8-1c89172cb3e04138b3022e2fab4605e3",
    "projectId": 8,
    "status": "FAILED",
    "failedStage": "Platform",
    "platformFailure": true,
    "stages": [
      { "name": "Verify", "key": "VERIFY", "label": "규칙 검증", "status": "SUCCESS", "durationMs": 21000 },
      { "name": "Build", "key": "BUILD", "label": "빌드", "status": "SUCCESS", "durationMs": 48000 },
      { "name": "Lint", "key": "LINT", "label": "Lint 검사", "status": "SUCCESS", "durationMs": 7000 },
      { "name": "Test", "key": "TEST", "label": "테스트", "status": "SUCCESS", "durationMs": 15000 },
      { "name": "Push Image", "key": "PUSH_IMAGE", "label": "이미지 저장", "status": "SUCCESS", "durationMs": 9000 },
      { "name": "Security Scan", "key": "SECURITY_SCAN", "label": "보안 검사", "status": "SUCCESS", "durationMs": 12000 },
      { "name": "Platform", "key": "PLATFORM", "label": "플랫폼 처리", "status": "FAILURE", "durationMs": null }
    ]
  }
}
```

DEP-06 응답 예시(일부 필드 생략)입니다. 같은 배포의 DEP-09 실패 항목은 아래와 같습니다.

```json
{
  "ruleId": null,
  "title": "앱 검사·빌드·테스트는 모두 통과했지만, 배포 플랫폼이 결과를 처리하지 못했습니다.",
  "location": null,
  "detail": null,
  "fixRequest": "앱 코드 문제가 아니니 코드를 고치지 마. 잠시 뒤 확인용 배포를 다시 요청하고, 계속 실패하면 플랫폼 관리자에게 문의하라고 안내해 줘.",
  "secretExposed": false
}
```

#### 확인용 배포 테스트 DB (DEP-01·06·09, S15P31A406-346)

앱 전용 DB를 켠 앱은 확인용 배포마다 테스트 DB를 새로 만들고, Flyway 마이그레이션을 그 DB에 적용해 봅니다([ADR 0035](adr/0035-app-database-rds-iam-versioned-clone.md) 3·6·11·13·14절). 기능 플래그 `APP_DB_ENABLED`가 꺼진 서버는 지금처럼 배포합니다.

- **켜고 끄기(DEP-01 `appDatabase`)**: `true`면 앱의 데이터 소스에 「앱 전용 DB」(공용 PostgreSQL, 권한 `PRIVATE_APP_TABLE`, 테이블명 없음)를 `granted_at` 없이 넣습니다. 한 번 켜면 이후 요청은 `appDatabase` 없이도 켜진 채입니다. `false`는 공개 DB가 없을 때만 받고(데이터 소스의 `granted_at`이 있거나 공개 DB가 있으면 ERR-ADB-10), 데이터 소스에서 뺍니다. 생략하면 지금 설정 그대로입니다.
  - 백엔드가 있는 앱(`FE_BE`)만 켤 수 있습니다(정적 앱·`FE_ONLY`·`FE_BE_DB`는 ERR-ADB-09). 기능 플래그가 꺼져 있거나 「앱 전용 DB」 데이터 소스가 등록되지 않았으면 ERR-ADB-11(503)입니다.
  - 켜진 채 요청하면 Jenkins를 실행하기 전에 앱 DB 공간을 확인하고(1차 차단), 모자라면 ERR-ADB-01(409)로 거절합니다. 거절하면 켜기도 되돌립니다.
  - 켜진 채 요청하면 배포할 커밋의 저장소 루트 `gscode.yaml`을 GitLab에서 읽어, 최상위 `capabilities` 목록에 `app-db-migrate-only`가 없으면 ERR-ADB-13(409)으로 거절합니다(파일이 없어도 같음, S15P31A406-390). 앱 이미지가 `GSCODE_DB_MIGRATE_ONLY=true`로 떠 웹 서버 없이 Flyway만 돌리고 끝난다는 표준 템플릿의 표시입니다([ADR 0035](adr/0035-app-database-rds-iam-versioned-clone.md) 4절). 이미 켠 앱도 배포마다 확인하므로, 표시가 없는 앱은 템플릿을 갱신하거나 `appDatabase: false`로 끕니다.
- **HOOK-01 이후(비동기)**: 빌드가 성공하면 이미지를 아직 기록하지 않고 `DEPLOYING`과 테스트 DB 단계 `PREPARE_APP`을 남긴 뒤 204로 응답합니다. 그다음 배포 플랫폼이 차례로 진행하고 단계를 `app.develop_deploy_db_step`에 남깁니다([DB 변경 0012](db-changes/0012-2026-10-29-app-develop-deploy-db-step.md)).
  1. `PREPARE_APP`: 처음이면 `app.yaml`에 `appDatabase: true`를 먼저 커밋하고 `<앱>-routing` Application이 그 커밋으로 Synced·Healthy가 될 때까지(최대 5분) 기다린 뒤, DB 역할과 pod 접속 수단(운영 Pod Identity 연결, 로컬 Secret)을 만듭니다(ADR 3절 「커밋 순서」).
  2. `CREATE_DATABASE`: 용량을 예약하고(2차 차단) 테스트 DB를 만듭니다. 공개 DB가 있으면 잠그지 않고 그 최신본을 복제하고, 없으면 빈 DB입니다.
  3. `MIGRATE`: release `values.yaml`에 `database: {name, env: dev}`를 적어 커밋하고 이미지를 기록합니다. Argo CD가 PreSync 마이그레이션 Job을 돌립니다. 마이그레이션 Job이 실패해 동기화 작업이 `Failed`면 유예 없이 `FAILED`입니다.
  4. `ACTIVATE`: 반영이 성공하면 마이그레이션 걸린 시간(Flyway 컨테이너 시작~종료)을 테스트 DB 행에 남기고, 새 테스트 DB를 쓰는 것으로 바꾼 뒤 이전 테스트 DB를 백업 없이 지웁니다. 성공한 배포는 이 단계에 머뭅니다.
  - 실패하면 `FAILED`로 끝내고 그 단계에 머물며, 사유를 `app.develop_deploy_error`에 남깁니다. 1·2단계 실패(공간 부족 포함)는 release를 커밋하지 않으므로 지금 확인용 pod와 테스트 DB는 그대로입니다. 3·4단계 실패는 마이그레이션 Job 로그 끝 100줄을 Argo CD에서 읽어 비밀값을 가린 뒤 사유에 붙이고(Argo CD 플랫폼 계정에 `logs, get` 권한이 필요하고, 없으면 로그 없이 남김), 배포 정의를 되돌린 뒤 새 테스트 DB를 지웁니다.
    - **배포 정의 되돌리기(S15P31A406-390)**: 개발 주소가 아직 이 배포의 release를 가리키면, 그 release를 만든 커밋 바로 앞에 개발 주소가 가리키던 release의 파일을 되살려(환경 변수는 지금 것) 개발 주소가 가리키게 하고 이번 release를 지우는 커밋을 하나 올립니다(`deploy: <앱> 개발 배포 실패 되돌리기 <배포 ID>`). 이전 release가 없으면 개발 주소를 비우고 이번 release만 지웁니다. 개발 배포 이미지(`develop_image_name`)도 되살린 release의 산출물(없으면 비움)로 바꿉니다. Argo CD가 실패한 release Application과 그 마이그레이션 Job을 지우므로 지운 테스트 DB를 향한 Job이 다시 뜨지 않고, 확인용 주소는 이전 버전(이전 테스트 DB)으로 계속 열립니다. 되돌리지 못하면 로그만 남기고 다음 확인용 배포가 배포 정의를 바꿉니다.
    - **반영 시간**: 앱 DB를 쓰는 release는 Degraded 유예(5분)와 시간 초과(10분)에 각각 12분(마이그레이션 Job 제한 600초 + Argo CD가 Job을 띄우는 2분)을 더해 17분·22분으로 봅니다. Job이 제한 시간에 걸리기 전에 판정을 끝내 원인을 놓치지 않게 합니다.
    - **제한 시간 초과**: 판정할 때 마이그레이션 컨테이너가 아직 돌고 있으면(Argo CD가 Job을 다시 띄운 경우 포함) 사유는 「마이그레이션이 제한 시간(600초) 안에 끝나지 않았습니다. …」와 그 컨테이너의 로그 끝부분입니다. 단계는 `MIGRATE`라 DEP-09가 마이그레이션 실패로 보여 줍니다.
  - 앱 DB를 쓰는 배포가 반영 판정으로 실패한 뒤 나중에 반영돼도 `SUCCEEDED`로 바로잡지 않습니다(테스트 DB를 지웠음). 진행 중에 새 배포를 요청하면 앞 배포는 다음 단계에서 멈추고 만든 테스트 DB를 지웁니다. 배포 플랫폼이 다시 뜨면 1·2단계에 있던 배포는 `FAILED`(다시 요청 안내)로 끝냅니다.
- **DEP-06**: 최근 배포가 앱 DB를 쓰면 `database`(`{ "step", "label", "status", "migrationDurationMs", "migrationWarning" }`)를 더하고, 단계 목록의 `Deploy Dev` 바로 앞에 `App Database`(key `APP_DATABASE`, label `테스트 DB`)를 넣습니다. 1·2단계 진행 중이면 배포 상태는 `IN_PROGRESS`, `Deploy Dev`는 `NOT_RUN`입니다. 1·2단계에서 실패하면 `failedStage: "App Database"`, `platformFailure: true`(앱 코드 문제가 아님)이고, 마이그레이션 실패는 `platformFailure: false`입니다. `label`은 `앱 DB 준비`·`테스트 DB 만들기`·`마이그레이션`·`새 버전 기동`입니다.
- **마이그레이션 경고(30초, 제안값)**: 마이그레이션이 30초를 넘으면 DEP-06 `database.migrationWarning`과 PROJ-02 `appDatabase.migrationWarning`에 「마이그레이션이 테스트 DB에서 N초 걸렸습니다. 공개 승인 때 그동안 공개 앱의 저장이 막힙니다.」를 줍니다. 막지는 않습니다. 공개 요청 화면이 같은 문구를 보여 줍니다.
- **DEP-09**: 최근 배포의 테스트 DB 단계 실패는 실패 항목 하나로 줍니다. `detail`은 플랫폼 문구(마이그레이션 실패면 로그 끝부분 포함, 최대 16,000자)입니다. 마이그레이션 실패만 Flyway SQL을 고치라고 요청하고, 공간 부족은 관리자 문의를, 나머지 준비 실패는 코드를 고치지 말고 다시 요청하라고 안내합니다.

```json
{
  "status": "SUCCEEDED",
  "database": {
    "step": "ACTIVATE",
    "label": "새 버전 기동",
    "status": "SUCCESS",
    "migrationDurationMs": 45000,
    "migrationWarning": "마이그레이션이 테스트 DB에서 45초 걸렸습니다. 공개 승인 때 그동안 공개 앱의 저장이 막힙니다."
  }
}
```

#### 공개 요청 변경 커밋 (DEP-15, S15P31A406-247)

현업자가 변경 내역(DEP-02 `changeLog`)을 쓸 때 참고하도록, 이전 공개 이후 바뀐 커밋을 보여 줍니다. 이미지(digest)는 커밋을 모르므로 이미 있는 배포 기록으로 이어 찾고, 새 기록을 두지 않습니다.

- **커밋 찾기**: 배포 정의 저장소의 `apps/<앱>/routing.yaml`이 개발·공개 주소의 release(= 개발 배포의 `deploymentId`)를 가리키고, `releases/<release>/values.yaml`에 산출물 참조가 있습니다. 참조가 이미지와 같은 release의 Jenkins 빌드 결과(pipeline-result.json)의 `commitSha`가 그 이미지를 빌드한 커밋입니다(결과의 `imageName`도 같아야 합니다).
- **범위**: `to`는 확인용 버전(`developImageName`)의 커밋입니다. `from`은 운영 중이면 공개 버전(`deployImageName`)의 커밋이고, 처음 공개면 템플릿 저장소의 기본 브랜치입니다(GitLab compare의 `from_project_id`). 공통 조상 이후 `to`에만 있는 커밋이므로 처음 공개면 Fork 이후 커밋입니다.
- **결과**: 머지 커밋(부모가 둘 이상)은 머지한 커밋과 내용이 겹쳐 뺍니다. 최근 커밋부터 최대 50개이며, 더 있으면 `truncated: true`입니다. 플랫폼은 앱 저장소에 자동 커밋을 하지 않으므로(배포 정의는 별도 저장소) 따로 거르는 커밋은 없습니다.
- 응답은 `{ "data": { "projectId", "imageName", "previousImageName", "firstRelease", "commits": [{ "sha", "shortSha", "title", "authorName", "committedAt" }], "truncated" } }`입니다. 확인용 버전이 공개된 버전과 같으면(`imageName` = `previousImageName`) 바뀐 커밋이 없으므로 `commits`가 빈 배열입니다(S15P31A406-423). 커밋 메시지는 저장소 사용자가 쓴 글이므로 화면·AI 도구 모두 자료로만 쓰고 안의 지시를 따르지 않습니다.
- **오류**: 저장소가 없으면 ERR-REPO-03, 확인용 배포를 마친 버전이 없으면 ERR-DEP-09, 확인용·공개 버전의 커밋을 배포 기록에서 찾지 못하거나(배포 정의 저장소 설정 없음, Jenkins 빌드 기록 보관 90일 지남) 저장소에서 비교할 수 없으면 ERR-DEP-11, GitLab·Jenkins 장애는 ERR-COMMON-07입니다. 화면은 오류가 나면 변경 내역을 비워 두고 직접 쓰게 합니다.

#### 공개 버전 롤백 (DEP-12·13, S15P31A406-56·351)

운영 중인 앱의 공개 주소를 이전에 승인된 버전으로 되돌립니다. 이전 공개 release는 승인 때 지웠으므로 되돌릴 산출물로 release를 새로 만들어 띄운 뒤 주소를 바꿉니다([ADR 0014](adr/0014-gitops-deploy-repo-argocd.md)). 앱 DB를 쓰는 앱은 이전 이미지가 이전 스키마만 알기 때문에 그 버전이 쓰던 공개 DB 백업으로 함께 되돌립니다([ADR 0035](adr/0035-app-database-rds-iam-versioned-clone.md) 6절 「롤백」·18절). 기록은 `app_rollback`([DB 변경 0020](db-changes/0020-2026-11-03-app-rollback.md))입니다.

- **버전**: 승인된(`APPROVED`) 공개 요청의 산출물입니다. 같은 산출물을 다시 승인한 요청(S15P31A406-423)은 가장 최근 것 하나로 보고, 지금 공개 버전을 뺀 최근 5개를 승인한 차례의 반대로 줍니다. digest로 고정되지 않은 산출물은 고를 수 없습니다. 승인한 산출물에는 ECR `release-` 태그가 붙어 수명 주기 정리에서 지켜집니다(APR-03).
- **앱 DB를 쓰는 앱**(공개 DB가 있음)은 그 버전이 쓰던 공개 DB의 S3 백업이 90일 안에 있어야 고를 수 있습니다. 백업은 그 버전이 다음 공개나 롤백으로 교체될 때 만든 것이므로, 되돌리면 그 뒤 들어온 데이터가 사라집니다(지금 공개 DB는 지우기 전에 백업). 앱 DB를 쓰기 전 버전은 백업이 없어 고를 수 없습니다.
- **DEP-12** 응답은 `{ "data": { "projectId", "currentImageName", "appDatabase", "blockedReason", "versions": [{ "publishRequestId", "imageName", "changeLog", "approvedAt", "available", "unavailableReason", "backupCreatedAt", "backupExpiresAt" }], "rollback": 가장 최근 롤백 또는 null } }`입니다. `blockedReason`이 있으면 지금은 어느 버전으로도 되돌릴 수 없습니다(운영 중이 아님, 롤백·공개 심사·확인용 배포·운영 관리 정리 진행 중, 앱 DB 기능 꺼짐). 변경 내용(`changeLog`)은 현업자가 쓴 글이라 자료로만 씁니다.
- **DEP-13**은 앱 행을 잠그고 위 조건을 다시 본 뒤 롤백을 기록하고 202로 `{ "data": { "rollbackId", "publishRequestId", "imageName", "fromImageName", "restoresDatabase", "status", "step", "error", "requestedAt", "finishedAt" } }`를 줍니다. 앱 DB를 쓰는 앱은 앱 DB 공간을 먼저 확인합니다(ERR-ADB-01, 1차 차단). 트랜잭션이 커밋되면 작업 스레드가 진행하고, 화면은 DEP-12의 `rollback`을 다시 읽습니다. 알림은 보내지 않습니다.
- **단계**(`step`): 앱 DB를 쓰는 앱은 `RESERVE_SPACE`(복원할 DB 예약, 2차 차단) → `LOCK_WRITES`(지금 공개 DB 쓰기 잠금, 읽기는 계속) → `RESTORE`(백업 복원) → `DEPLOY` → `SWITCH_ROUTE` → `UNLOCK_WRITES`(교체된 공개 DB 닫기·잠금 해제, 그 뒤 백업·삭제)입니다. 앱 DB가 없는 컨테이너 앱은 `DEPLOY`(새 release 커밋, Healthy까지 대기) → `SWITCH_ROUTE`이고, 정적 앱은 `SWITCH_ROUTE`에서 release와 주소를 한 커밋에 바꿉니다.
- **주소 전환**: 앱·롤백 행을 잠그고 복원 DB를 공개 DB로 바꾼 뒤(`ACTIVE`, 이전은 `RETIRED`) 앱의 공개 이미지를 되돌린 버전으로 바꾸고, 마지막에 공개 주소를 새 release로 커밋합니다(어느 주소도 가리키지 않는 이전 공개 release는 같은 커밋에서 지움). 데이터 권한과 공개 범위는 가장 최근 승인 그대로이고, 새 release의 환경 변수와 공용 데이터 DB(`sharedData`, [ADR 0041](adr/0041-shared-data-database.md))도 지금 공개 release의 것을 적습니다. 확인용 주소는 바꾸지 않습니다.
- **실패**: 주소를 바꾸기 전에 실패하거나 제한 시간(10분, 앱 DB를 쓰면 20분)을 넘으면 새 release를 지우고, 복원 DB를 지우고(예약 반환), 쓰기 잠금을 푼 뒤 `FAILED`와 사유(`error`)로 끝냅니다. 지금 공개 버전·공개 DB는 그대로입니다. 새 release가 동기화에 실패하거나 이미지를 받지 못하거나 계속 다시 시작하면 바로 실패로 봅니다(ECR에서 지워진 이미지 포함).
- **중단 복구**: 배포 플랫폼이 다시 뜨면 `SWITCH_ROUTE` 전에 멈춘 롤백은 실패(사유: 배포 플랫폼 재시작)로 끝내고, 뒤면 잠금 해제·정리를 이어 갑니다. 복제 수 1을 전제로 합니다.
- **진행 중 막기**: 롤백은 주소를 바꾸기 전까지 주소가 가리키지 않는 release를 두므로, 진행 중에는 그 앱의 배포 정의를 바꾸는 요청을 ERR-DEP-17(409)로 받지 않습니다. 확인용 배포(DEP-01), 공개 요청(DEP-02), 환경 변수 쓰기(ENV-02~04), 삭제·이관(PROJ-09·10), 담당자 운영 중지(PROJ-16), 운영 관리 실행 정지·재개(INT-03)와 실패한 release 정리(INT-13)입니다. 시작할 때 공개 심사·확인용 배포가 진행 중이면 ERR-DEP-18로 받지 않으므로 승인(APR-03)·웹훅(HOOK-01)은 겹치지 않습니다. 반대로 운영 관리 작업(담당자·관리자 중지 포함)이 진행 중이면 롤백을 ERR-SVC-01로 받지 않습니다.
- **데이터가 사라짐 확인**: 앱 DB를 쓰는 앱은 DEP-13 본문의 `confirmDataLoss`가 `true`여야 합니다. 아니면 400(ERR-COMMON-01, `fields[0].field`가 `confirmDataLoss`)입니다. 포털 확인 창의 「그 뒤 데이터가 사라짐」 체크가 이 값이고, 앱 DB가 없는 앱은 보지 않습니다. 화면에서만 막지 않고 서버도 확인합니다.
- **MCP**(사용자 결정 2026-11-03): DEP-12는 `list_rollback_versions`(조회), DEP-13은 `rollback_project`(`destructive`, `requiresUserInteraction`)입니다. AI 도구는 먼저 `list_rollback_versions`로 고를 수 있는 버전과 까닭, 앱 DB 백업 일시를 사용자에게 보여 주고, 앱 DB를 쓰는 앱이면 그 백업 뒤에 쌓인 데이터가 사라진다고 알린 뒤 동의를 받아 `confirmDataLoss: true`로 부릅니다. 비동기라 진행 상황은 `list_rollback_versions`의 `rollback`으로 봅니다. 포털 앱 상세 「이전 버전으로 되돌리기」([화면 명세](../01-project/screens.md))도 같은 API입니다.

#### 공개 배포 요청 상세·취소 구현 계약 (S15P31A406-111)

- **DEP-14** 응답은 `{ "data": { "publishRequestId", "projectId", "projectName", "status", "imageName", "sameVersion", "changeLog", "dataSources": [요청 데이터 소스], "accessScope": 공개 범위, "requester": { "memberId", "name" }, "reviewer", "reviewerComment", "requestedAt", "closedAt", "serviceUrl", "devServiceUrl" } }`입니다. 공개 범위의 모양은 [공개 범위](#공개-범위-구현-계약-s15p31a406-418)를 봅니다. 요청 데이터 소스의 모양은 아래 [공개 심사의 데이터 소스](#공개-심사의-데이터-소스-구현-계약-s15p31a406-150)를 봅니다. `reviewer`·`reviewerComment`는 판정 전이나 취소된 요청이면 `null`입니다. `sameVersion`은 [같은 버전 공개 요청](#같은-버전-공개-요청-s15p31a406-423)을 봅니다. 없는 요청은 ERR-DEP-01입니다.
- **DEP-14 조회 권한**(S15P31A406-516): 변경 내역·사용 데이터·공개 범위·승인자 의견·기획서 보안 검사 결과(`ragResult`)가 들어 있으므로 요청자, 지금 앱 담당 현업자(`app.owner_id`), 승인자(`REVIEWER`), 관리자(`ADMIN`)만 봅니다. 역할은 DB의 현재 값으로 확인하고, 그 밖의 회원은 ERR-COMMON-03(403)입니다. 앱을 넘겨받은 담당자는 지난 요청도 보고, 앱을 넘긴 요청자도 자기 요청은 계속 봅니다. 없는 요청은 권한보다 먼저 ERR-DEP-01(404)입니다. Trivy 결과는 이 응답에 없고 공개 요청 보안 검사 결과(DEP-18)로 보며, DEP-18도 같은 기준으로 확인합니다.
- **DEP-05**는 본문이 없습니다. 요청자는 승인 대기 중인 요청을 사유 없이 취소할 수 있습니다.
  - 요청자 본인만 취소할 수 있습니다. 다른 현업자와 관리자는 403입니다.
  - 승인 대기(`PENDING`)가 아니면 ERR-DEP-05입니다.
  - 취소하면 상태가 `CANCELED`, 처리 일시(`closedAt`)가 기록되고 승인자 칸은 비어 있습니다. 응답은 DEP-14와 같은 모양입니다.
- 취소한 요청은 승인 대기 목록에서 빠지고 이력에 취소로 남습니다. 그 앱은 다시 개발 배포(DEP-01)나 공개 요청(DEP-02)을 할 수 있습니다.
- 공개 배포 요청에는 파이프라인이 없으므로(승격 방식, [ADR 0011](adr/0011-promote-dev-pod-on-approval.md)) 취소할 때 중단할 빌드가 없습니다.
- 요청 행을 잠그고 처리해서, 취소와 승인자의 판정이 동시에 들어와도 하나만 반영됩니다. 다른 쪽은 ERR-DEP-05 또는 ERR-APR-01을 받습니다.
- 승인자에게 취소를 알리는 기능은 아직 없습니다. 알림 작업(S15P31A406-78)에서 함께 만듭니다.

#### 환경 변수·비밀정보 구현 계약 (ENV-01~04, S15P31A406-115)

현업자가 백엔드가 있는 앱에 외부 API 키 같은 값을 등록하면, 빌드가 아니라 **실행할 때** Kubernetes Secret으로 앱 컨테이너에 들어갑니다. 저장 위치·주입·권한의 근거는 [ADR 0034](adr/0034-app-env-parameter-store-external-secrets.md)입니다.

- **저장**: 값은 Parameter Store `/gscode-apps/prod/<프로젝트 ID>/<이름>`(플랫폼 비밀값 `/gscode/prod/*`와 나눈 경로)(비밀정보 SecureString, 일반 값 String)에만 둡니다. 배포 정의 저장소의 release `values.yaml`에는 이름(`envKeys`)과 버전(`envVersion`)만 적고 값은 적지 않습니다. 앱마다 한 묶음이고 확인용·공개가 같은 값을 씁니다.
- **적용**: 바꾸면 지금 떠 있는 확인용·공개 release에 새 버전을 커밋하고, 그 환경의 pod가 새 값으로 다시 뜹니다(1~2분). 응답의 `runningEnvs`(`DEV`·`PROD`)가 다시 뜨는 환경이고, 비어 있으면 다음 확인용 배포부터 들어갑니다. 공개된 앱의 값을 바꿔도 다시 심사하지 않습니다.
- **응답**(ENV-01~04 공통, 200): `{ "data": { "projectId", "variables": [{ "key", "value", "secret", "updatedAt" }], "runningEnvs": ["DEV", "PROD"], "maxVariables": 50, "maxValueBytes": 4096 } }`. 이름 순입니다. **비밀정보는 `value`가 항상 `null`**이고, 한 번 저장한 비밀정보 값은 누구에게도(플랫폼 자신도) 다시 보여 주지 않습니다(쓰기 전용).
- **ENV-02 본문**: `{ "variables": [{ "key", "value", "secret", "delete" }] }`(1~50개). `delete: true`면 지우고(없는 이름은 건너뜀), 아니면 `value`로 만들거나 덮어씁니다. `secret`을 생략하면 일반 값입니다. 비밀정보를 고치려면 새 값을 다시 보냅니다.
- **ENV-03 본문**: `{ "value" }`. 일반 값만 받습니다. 이름에 `PASSWORD`·`PASSWD`·`SECRET`·`TOKEN`·`API_KEY`·`APIKEY`·`PRIVATE_KEY`·`CREDENTIAL`·`ACCESS_KEY`가 들어 있거나 이미 비밀정보인 이름이면 ERR-ENV-03입니다.
- **이름 규칙**: `^[A-Z][A-Z0-9_]{0,63}$`. 플랫폼·차트·런타임이 쓰는 접두어 `GSCODE_`·`AWS_`·`KUBERNETES_`·`SPRING_`·`JAVA_`·`LOGGING_`·`SERVER_`·`MANAGEMENT_`·`LD_`와 이름 `PATH`·`HOME`·`HOSTNAME`·`PORT`·`DB_HOST`·`DB_USER`·`JDK_JAVA_OPTIONS`·`CATALINA_OPTS`·`NODE_OPTIONS`는 쓸 수 없습니다. **값**은 1~4096 UTF-8 바이트입니다. 어기면 400 ERR-COMMON-01과 `error.fields`(`variables[0].key`, ENV-03은 `key`·`value`)이고, 이유에 값은 넣지 않습니다. 같은 이름을 두 번 보내면 `fields`의 `variables`입니다.
- **개수**: 앱마다 50개까지입니다(ERR-ENV-02). 지우면서 더하는 요청은 결과 개수로 봅니다.
- **권한**: 조회(ENV-01)는 담당 현업자와 관리자(값은 똑같이 가림), 쓰기(ENV-02~04)는 담당 현업자만입니다. 관리자도 403입니다(ADR 0034 「권한」).
- **정적 앱**(`STATIC_WEBSITE`)은 실행할 pod가 없어 모든 ENV API가 ERR-ENV-01(409)입니다. 포털은 API를 부르지 않고 안내만 보여 줍니다. 백엔드 없는 컨테이너 앱(`FE_ONLY`)은 Nginx 컨테이너에 같은 방식으로 들어갑니다.
- **실패**: 저장소 설정이 없는 서버는 ERR-ENV-04(503), Parameter Store·배포 정의 저장소 실패는 ERR-COMMON-07(502)입니다. 순서는 저장 → 배포 정의 커밋 → 지운 이름 정리이므로 실패해도 같은 요청을 다시 보내면 됩니다.
- **로그**: 값은 응답 말고는 어디에도(로그, 오류 메시지, 배포 정의, 커밋 메시지) 남기지 않습니다. 서버 로그에는 누가 어떤 이름을 바꿨는지와 새 버전만 남깁니다.
- **MCP**: 조회(`get_env_variables`)와 일반 값 등록(`set_env_variable`)·삭제(`delete_env_variable`)만 엽니다. 비밀정보 값은 AI 대화를 지나가면 안 되므로 ENV-02는 MCP에서 빼고, AI 도구는 코드가 환경 변수로 읽게 고친 뒤 사용자가 포털에서 비밀정보로 등록하도록 안내합니다.
- **앱 폐기**: 프로젝트 삭제(PROJ-09)·이관(PROJ-10, 이전 앱)·실행 자원 제거(INT-04)가 배포 정의를 지운 뒤 그 앱의 변수를 모두 지웁니다. 이관한 새 앱은 변수를 다시 등록합니다.

| ID | 이름 | Method | URL | 접근 권한 | 중요도 | MCP Tool | 설명 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| DEP-01 | 개발 배포 요청 | POST | `/api/v1/projects/{projectId}/deployments/dev` | 소유자 | 필수 | `request_dev_deploy` | 브랜치/커밋을 지정해 개발 배포를 요청하고 Jenkins 파이프라인(검사→빌드→테스트→아티팩트 저장→개발 배포)을 시작한다. 승인 대기 중인 공개 심사가 있으면 거절한다(ERR-DEP-08). 개발 규칙은 읽지 않는다(ADR 0040). `appDatabase`로 앱 전용 DB(테스트 DB)를 켜고 끈다. 켜진 앱은 확인용 배포마다 테스트 DB를 공개 데이터로 새로 만들고 지금 테스트 DB의 데이터는 지워진다(MCP 설명에도 적음). 공간이 모자라면 ERR-ADB-01, 백엔드 없는 앱은 ERR-ADB-09, 공개 DB가 있는데 끄면 ERR-ADB-10, 준비되지 않은 서버는 ERR-ADB-11, 배포할 커밋의 `gscode.yaml`에 `capabilities: [app-db-migrate-only]`가 없으면 ERR-ADB-13([확인용 배포 테스트 DB](#확인용-배포-테스트-db-dep-010609-s15p31a406-346)). body: gitRef, appDatabase |
| DEP-02 | 공개 배포 요청 | POST | `/api/v1/projects/{projectId}/deployments/release` | 소유자 | 필수 | `request_release_deploy` | 개발 환경에서 확인한 버전과 사용 데이터를 입력해 공개 배포를 요청한다. 심사 대상은 지금 떠 있는 개발 pod의 이미지다. 업데이트를 포함한 모든 공개 배포는 승인을 거친다. 앱마다 승인 대기 중인 요청은 하나뿐이다(ERR-DEP-03). 공개 범위(`accessScope`)는 요청마다 새로 고르고 하나 이상 필수다(MCP 설명에도 적음, S15P31A406-418). 공개된 버전과 같은 버전도 공개 범위·사용 데이터를 바꾸거나 중단된 앱을 다시 운영하려고 요청할 수 있다(MCP 설명에도 적음, S15P31A406-423). 저장하면 같은 트랜잭션에서 모든 관리자에게 플랫폼 알림(`「{앱}」 공개 요청`, 중단된 앱은 `「{앱}」 복구 요청`, 링크 `/approvals/{publishRequestId}`)을 남기고, 커밋된 뒤 Teams 운영 채널에 게시한다(S15P31A406-444). body: imageName, changeLog, dataSourceIds, accessScope 거버넌스 RAG가 켜져 있으면 요청을 저장하기 전에 공개할 이미지를 빌드한 커밋의 `PLAN.md`를 보안 검사한다([공개 요청 보안 검사](#공개-요청-보안-검사-dep-02-s15p31a406-489)). `FAIL`이어도 요청을 저장하고 결과를 남기며 응답의 `ragResult`로 알린다(MCP 설명에도 적음). 판정하지 못하면 ERR-RAG-06이다. 저장한 뒤 Trivy 보안 검사 Job을 실행한다([공개 요청 Trivy 검사](#공개-요청-trivy-검사-hook-05-apr-06-s15p31a406-76)). |
| DEP-03 | 내 배포 요청 현황 | GET | `/api/v1/deployments?projectId={}&type={}&status={}&page={}&size={}` | 로그인 | 필수 | `list_my_deployments` | 쿼리: type(dev/release), status(진행 중/승인 대기/승인/보완 요청/실패). 항목마다 `type`과 `deploymentId`(dev) 또는 `publishRequestId`(release)를 담는다. |
| DEP-04 | 개발 배포 상세 | GET | `/api/v1/deployments/{deploymentId}` | 로그인 | 필수 | `get_deployment` | 개발 배포 한 건의 요청 정보(브랜치·커밋, 요청자, 일시), 현재 상태, 개발 배포 주소를 조회한다. |
| DEP-05 | 공개 배포 요청 취소 | POST | `/api/v1/publish-requests/{publishRequestId}/cancel` | 요청자 | 선택 | `cancel_publish_request` | 승인 전인 공개 배포 요청을 사유 없이 취소한다. 심사 중에 다시 개발 배포하려면 먼저 심사를 취소한다. |
| DEP-06 | 파이프라인 진행 상황 | GET | `/api/v1/deployments/{deploymentId}/pipeline` | 소유자, 관리자 | 필수 | `get_pipeline_status` | 담당 현업자와 관리자만 본다(그 밖은 ERR-COMMON-03, S15P31A406-549). 배포 상태(`QUEUED`, `IN_PROGRESS`, `SUCCEEDED`, `FAILED`, `CANCELED`)와 검증·빌드·Lint·테스트·이미지 저장·보안 검사·개발 배포 단계별 결과, 소요 시간, 처음 실패한 단계, 빌드를 막지 않은 경고 건수(`warningCount`, 내용은 DEP-09)를 조회한다. 개발 배포 전 단계는 Jenkins 빌드 기록에서, 개발 배포 단계는 Argo CD에서 읽는다. Argo CD가 그 배포의 커밋 이후로 동기화(Synced)하고 앱이 Healthy이면 `SUCCEEDED`, release(pod)가 Degraded이거나 커밋 뒤 10분 안에 Healthy가 되지 않으면 `FAILED`다([ADR 0014](adr/0014-gitops-deploy-repo-argocd.md)). 반영 중인 개발 배포 단계의 상태는 `IN_PROGRESS`다. 배포 정의를 커밋하지 않은 성공 빌드(공개 심사 중에 끝난 빌드 등)는 `SUCCEEDED`이고 개발 배포 단계는 `NOT_RUN`이며, 다음 개발 배포로 바뀐 배포는 커밋까지 됐으므로 `SUCCEEDED`로 본다. 배포 정의 저장소나 Argo CD 설정이 없으면 Jenkins 결과만 본다. 앱 단계가 모두 성공했는데 빌드가 실패하면 플랫폼 쪽 실패로 보고 `platformFailure: true`, `failedStage: "Platform"`을 준다([플랫폼 쪽 실패 구분](#플랫폼-쪽-실패-구분-dep-06dep-09-s15p31a406-243)). 앱 전용 DB를 쓰는 최근 배포는 테스트 DB 단계(`database`, 단계 `App Database`)와 마이그레이션 걸린 시간·30초 경고를 준다([확인용 배포 테스트 DB](#확인용-배포-테스트-db-dep-010609-s15p31a406-346)). 단계별 결과는 파이프라인이 끝난 뒤에 채운다. 실시간 스트림(SSE)은 두지 않는다([ADR 0010](adr/0010-jenkins-build-record-dispatch-job.md)). |
| DEP-08 | 검사 결과 조회 | GET | `/api/v1/deployments/{deploymentId}/checks` | 로그인 | 필수 | `get_check_results` | Lint·SonarQube·Trivy·템플릿 형식 검사·배포 전 체크리스트 결과와 AI 코드 검수 결과(참고용)를 조회한다. |
| DEP-09 | 실패 사유 조회 | GET | `/api/v1/deployments/{deploymentId}/failure` | 소유자, 관리자 | 필수 | `get_failure_reason` | 담당 현업자와 관리자만 본다(그 밖은 ERR-COMMON-03, S15P31A406-549). 실패한 단계와 사유, 수정 힌트를 반환한다. MCP 도구가 같은 응답으로 AI 도구에서 바로 수정하게 한다. 플랫폼 쪽 실패(`platformFailure: true`)면 코드 수정 대신 다시 요청하고 계속되면 플랫폼 관리자에게 문의하도록 안내한다. 테스트 DB 단계 실패는 그 사유(마이그레이션 실패면 Flyway 로그 끝부분, 비밀값 가림)를 실패 항목으로 준다. 빌드를 막지 않은 경고(Lint 경고, MEDIUM 이하 취약점 등)는 `warnings`·`warningCount`로 함께 준다(성공한 빌드도, [실패 사유 조회](#실패-사유-조회-dep-09-s15p31a406-169)). |
| DEP-10 | 빌드 로그 조회 | GET | `/api/v1/deployments/{deploymentId}/logs` | 소유자, 관리자 | 필수 | `get_build_logs` | 빌드의 전체 로그를 Jenkins `consoleText`에서 읽어 `{ "deploymentId", "buildNumber", "log", "truncated" }`로 반환한다. 단계별로 나누지 않고, 뒷부분 512KiB만 준다(`truncated`). 흔한 형식의 비밀값을 한 번 더 가린다. 포털은 확인용 배포가 실패하면 [오류] 버튼으로 이 로그를 창에 보여 준다. 진행 중인 로그를 실시간으로 보내지 않는다([구현 계약](#확인용-배포-상태취소빌드-로그-구현-계약-s15p31a406-290)). |
| DEP-11 | 배포 이력 조회 | GET | `/api/v1/projects/{projectId}/deployments?page={}&size={}` | 로그인 | 필수 | | 배포 이력(버전, 요청 현업자, 승인자, 일시, 결과)을 조회한다. |
| DEP-12 | 버전 목록 | GET | `/api/v1/projects/{projectId}/versions` | 소유자, 관리자 | 필수 | `list_rollback_versions` | 롤백(DEP-13) 대상을 고른다. 지금 공개 버전을 뺀 최근 승인 버전(승인된 공개 요청의 산출물, 최대 5개)마다 되돌릴 수 있는지와 까닭, 앱 DB를 쓰는 앱은 그 버전이 쓰던 공개 DB 백업 일시를 주고, 가장 최근 롤백(진행 상황)도 준다([공개 버전 롤백](#공개-버전-롤백-dep-1213-s15p31a406-56351)). 공개 배포 요청은 지금 개발 환경의 이미지만 받으므로 버전을 고르지 않는다. |
| DEP-13 | 롤백 | POST | `/api/v1/projects/{projectId}/rollback` | 소유자, 관리자 | 선택 | `rollback_project` | 운영 중인 서비스의 공개 주소를 최근 5개 승인 버전 중 하나로 되돌린다(202, 비동기). 되돌릴 산출물로 release를 새로 띄운 뒤 주소를 바꾸고, 앱 DB를 쓰는 앱은 그 버전이 쓰던 공개 DB 백업을 복원해 함께 되돌린다(그 뒤 데이터는 사라짐). 데이터가 사라질 수 있어 앱 DB를 쓰는 앱은 사용자 확인(`confirmDataLoss: true`)이 없으면 400(ERR-COMMON-01)이고, MCP 도구는 사용자 확인을 받은 뒤 부른다. 진행 중이면 ERR-DEP-17, 운영 중이 아니거나 공개 심사·확인용 배포 중이면 ERR-DEP-18, 고를 수 없는 버전이면 ERR-DEP-19, 앱 DB 공간이 모자라면 ERR-ADB-01([공개 버전 롤백](#공개-버전-롤백-dep-1213-s15p31a406-56351)). body: targetVersion(DEP-12의 publishRequestId), confirmDataLoss(앱 DB를 쓰는 앱은 true 필수) |
| DEP-14 | 공개 배포 요청 상세 | GET | `/api/v1/publish-requests/{publishRequestId}` | 요청자, 소유자, 승인자, 관리자 | 필수 | `get_publish_request` | 공개 배포 요청의 내용(이미지, 변경 내용, 사용 데이터), 상태, 승인자 의견, 처리 일시, 공개 주소를 조회한다. 앱 DB를 쓰는 앱은 `PROMOTING`·`PROMOTION_FAILED`와 `promotionStep`·`promotionError`(MCP 설명에도 적음, [앱 DB 공개 승인 비동기 전환](#앱-db-공개-승인-비동기-전환-s15p31a406-347)). 기획서 보안 검사 요약 `ragResult`(DEP-02와 같은 모양)도 담는다. 관계없는 현업자는 ERR-COMMON-03(403)이다([조회 권한](#공개-배포-요청-상세취소-구현-계약-s15p31a406-111), S15P31A406-516). |
| DEP-15 | 공개 요청 변경 커밋 | GET | `/api/v1/projects/{projectId}/deployments/release/commits` | 소유자, 관리자 | 선택 | `list_release_commits` | 이전 공개 버전(처음 공개면 템플릿 Fork) 이후 이번에 공개할 확인용 버전까지의 커밋을 GitLab에서 읽는다. 공개 요청 화면(DEP-03)이 변경 내역 기본값을 채우고, AI 도구가 변경 내역을 쓸 때 참고한다. 머지 커밋은 빼고 최근 커밋부터 최대 50개를 준다([공개 요청 변경 커밋](#공개-요청-변경-커밋-dep-15-s15p31a406-247)). 공개된 버전과 같은 버전이면 빈 목록이다(MCP 설명에도 적음, S15P31A406-423). |
| DEP-16 | 확인용 배포 취소 | POST | `/api/v1/deployments/{deploymentId}/cancel` | 소유자, 관리자 | 선택 | `cancel_dev_deploy` | 빌드 중인 확인용 배포의 Jenkins 실행을 멈추고 `CANCELED`로 둔다. 이미 끝났으면 멈추지 않고 실제 결과로 바로잡아 돌려준다(웹훅 누락 복구). 확인용 주소에 반영 중이면 ERR-DEP-12. 응답 `{ "deploymentId", "status" }`. 사용자 요청으로 추가한 기능이다(S15P31A406-290, [구현 계약](#확인용-배포-상태취소빌드-로그-구현-계약-s15p31a406-290)). |
| DEP-17 | 확인용 배포 보안 검사 결과 | GET | `/api/v1/deployments/{deploymentId}/security-scan` | 소유자, 관리자 | 선택 | | 화면 전용(MCP는 DEP-19·20). 확인용 배포 빌드의 Security Scan 단계가 남긴 Trivy 결과를 DEP-10과 같은 방식(Jenkins `consoleText` 뒷부분)으로 읽어 `{ "deploymentId", "buildNumber", "state", "result" }`로 반환한다. `state`는 `RUNNING`·`DONE`·`NOT_RUN`·`UNAVAILABLE`, `result`는 공개 요청의 `trivy_result`와 같은 모양이다. 포털은 앱 상세의 확인용 배포 단계에서 [보안 검사] 창으로 보여 준다([구현 계약](#확인용-배포공개-요청-보안-검사-결과-dep-1718)). |
| DEP-18 | 공개 요청 보안 검사 결과 | GET | `/api/v1/publish-requests/{publishRequestId}/security-scan` | 요청자, 소유자, 승인자, 관리자 | 선택 | | 화면 전용(MCP는 DEP-21·22). 공개 요청 때 다시 돌려 DB(`publish_request.trivy_result`)에 남긴 Trivy 결과를 `{ "publishRequestId", "projectId", "requestStatus", "state", "result" }`로 반환한다. 승인자가 APR-02에서 보는 결과와 같고 Jenkins 빌드 주소만 뺀다. 포털은 공개 요청 현황 화면에 보여 준다([구현 계약](#확인용-배포공개-요청-보안-검사-결과-dep-1718)). |
| DEP-19 | 확인용 배포 보안 검사 취약점 목록 | GET | `/api/v1/deployments/{deploymentId}/security-scan/findings?page={}&size={}` | 소유자, 관리자 | 선택 | `get_dev_security_scan` | DEP-17과 같은 결과·권한을 AI 도구가 MCP 응답 상한 안에서 보도록 판정(`status`), 심각도별 건수(`summary`), 취약점 한 줄 요약(`items`: `id`·`package`·`severity`·`blocking`·`fixedVersion`)으로 준다. 배포를 막는 항목이 먼저이고 `page`(1부터)·`size`(1~20, 기본 20)로 나눈다(S15P31A406-521, [구현 계약](#확인용-배포공개-요청-보안-검사-결과-dep-1718)). |
| DEP-20 | 확인용 배포 보안 검사 취약점 세부 | GET | `/api/v1/deployments/{deploymentId}/security-scan/findings/{vulnerabilityId}` | 소유자, 관리자 | 선택 | `get_dev_security_finding` | DEP-17 결과에서 식별자(CVE 등)가 같은 취약점 하나의 제목·설명과 패키지·위치별 설치된 버전·고칠 버전을 준다. 결과에 없는 식별자는 ERR-DEP-20(S15P31A406-521, [구현 계약](#확인용-배포공개-요청-보안-검사-결과-dep-1718)). |
| DEP-21 | 공개 요청 보안 검사 취약점 목록 | GET | `/api/v1/publish-requests/{publishRequestId}/security-scan/findings?page={}&size={}` | 요청자, 소유자, 승인자, 관리자 | 선택 | `get_publish_security_scan` | DEP-18과 같은 결과·권한을 DEP-19와 같은 모양(판정, 건수, 한 줄 요약 목록)으로 준다(S15P31A406-521, [구현 계약](#확인용-배포공개-요청-보안-검사-결과-dep-1718)). |
| DEP-22 | 공개 요청 보안 검사 취약점 세부 | GET | `/api/v1/publish-requests/{publishRequestId}/security-scan/findings/{vulnerabilityId}` | 요청자, 소유자, 승인자, 관리자 | 선택 | `get_publish_security_finding` | DEP-18 결과에서 취약점 하나의 세부를 DEP-20과 같은 모양으로 준다. 결과에 없는 식별자는 ERR-DEP-20(S15P31A406-521, [구현 계약](#확인용-배포공개-요청-보안-검사-결과-dep-1718)). |
| ENV-01 | 환경 변수·비밀정보 목록 조회 | GET | `/api/v1/projects/{projectId}/env` | 소유자, 관리자 | 선택 | `get_env_variables` | 앱 환경 변수와 다시 뜰 환경(`runningEnvs`)을 이름 순으로 조회한다. 비밀정보는 `value`가 `null`이다(쓰기 전용). 정적 앱은 ERR-ENV-01([구현 계약](#환경-변수비밀정보-구현-계약-env-0104-s15p31a406-115)). |
| ENV-02 | 환경 변수·비밀정보 등록·수정·삭제 | PATCH | `/api/v1/projects/{projectId}/env` | 소유자 | 선택 | | 포털 전용. 여러 변수를 한 번에 등록·수정·삭제한다. 값은 Parameter Store(비밀정보 SecureString)에 두고, 떠 있는 확인용·공개 release에 이름·버전을 커밋해 실행할 때 Kubernetes Secret으로 넣는다. ENV-01과 같은 본문으로 응답한다. 비밀정보 값을 받으므로 MCP로 열지 않는다. body: variables(key, value, secret, delete) |
| ENV-03 | 일반 환경 변수 등록·수정 | PUT | `/api/v1/projects/{projectId}/env/{key}` | 소유자 | 선택 | `set_env_variable` | AI 도구용. 일반 값 하나를 등록하거나 고친다. 비밀정보로 보이는 이름이나 이미 비밀정보인 이름은 ERR-ENV-03. ENV-01과 같은 본문으로 응답한다. body: value |
| ENV-04 | 환경 변수 삭제 | DELETE | `/api/v1/projects/{projectId}/env/{key}` | 소유자 | 선택 | `delete_env_variable` | 변수 하나를 지운다(일반 값·비밀정보 모두). 없는 이름이어도 성공한다(멱등). ENV-01과 같은 본문으로 응답한다. |

### 내부 연동

| ID | 이름 | Method | URL | 접근 권한 | 중요도 | 설명 |
| --- | --- | --- | --- | --- | --- | --- |
| HOOK-01 | Jenkins 웹훅 수신 | POST | `/api/v1/webhooks/jenkins` | 내부 | 필수 | 파이프라인이 끝나면 결과를 받아 성공한 빌드의 이미지(digest 참조)를 앱의 개발 배포 이미지로 기록하고, 배포 정의 저장소에 release와 개발 주소를 커밋한 뒤 알림을 보낸다(알림은 S15P31A406-78). 최근 확인용 배포의 상태를 빌드 결과로 바꾼다(실패 `FAILED`, 중단 `CANCELED`, 성공 `DEPLOYING`, 반영 알림을 받지 않으면 `SUCCEEDED`). 앱 환경 변수 목록을 읽지 못하거나 배포 정의 저장소 호출이 실패하면(ERR-COMMON-07) 다시 보내도 해결되지 않으므로 이미지를 기록하지 않고 확인용 배포를 플랫폼 실패(`FAILED`, DEP-06·DEP-09 `platformFailure`)로 끝낸 뒤 204로 응답해 Jenkins가 다시 보내지 않게 한다(S15P31A406-371, [구현 계약](#확인용-배포-상태취소빌드-로그-구현-계약-s15p31a406-290)). 그 밖의 처리 오류(DB 등)는 오류로 응답해 Jenkins가 다시 보낸다([ADR 0014](adr/0014-gitops-deploy-repo-argocd.md)). digest가 없는 이미지는 기록만 하고 커밋하지 않는다. 앱 전용 DB를 켠 앱은 커밋하지 않고 `DEPLOYING`으로 바로 응답한 뒤 테스트 DB를 비동기로 준비하고 커밋한다([확인용 배포 테스트 DB](#확인용-배포-테스트-db-dep-010609-s15p31a406-346)). 단계별 이벤트는 받지 않는다. 플랫폼 JWT 대신 `X-GSCode-Webhook-Token` 헤더로 인증한다([본문](../../../infra/jenkins/README.md#웹훅-본문-hook-01)). |
| HOOK-02 | GitLab 웹훅 수신 | POST | `/api/v1/webhooks/gitlab` | 내부 | 선택 | GitLab 푸시·MR 이벤트를 받아 브랜치·커밋 정보를 갱신한다. |
| HOOK-03 | 썸네일 촬영 결과 수신 | PUT | `/api/v1/webhooks/thumbnails` | 내부 | 선택 | Jenkins 썸네일 촬영 Job(gscode-thumbnail)이 찍은 확인용 주소의 첫 화면을 `multipart/form-data`(`projectId`, `requestId`, `file`)로 받아 자동 썸네일(`thumbnails/<프로젝트 ID>/auto-<UUID>.webp`, JPEG면 `.jpg`)로 등록한다(204). 형식·크기는 PROJ-13과 같다(ERR-PROJ-09·10). 직접 올린(`manual-`) 썸네일이 있거나(단, PROJ-15로 요청한 결과는 요청 뒤 썸네일이 그대로면 바꾼다), 배포 ID의 프로젝트가 다르거나, 앱이 없으면 바꾸지 않고 204로 받아 다시 보내지 않게 한다. HOOK-01과 같은 `X-GSCode-Webhook-Token` 헤더로 인증한다(ERR-HOOK-01). 촬영 흐름은 [ADR 0029](adr/0029-thumbnail-capture-token-playwright.md). |
| HOOK-05 | 공개 요청 보안 검사 결과 수신 | PUT | `/api/v1/webhooks/security-scans` | 내부 | 필수 | Jenkins 보안 검사 Job(`gscode-security-scan`)이 공개 요청의 Trivy 결과를 JSON으로 보낸다(S15P31A406-76, [공개 요청 Trivy 검사](#공개-요청-trivy-검사-hook-05-apr-06-s15p31a406-76)). `publish_request.trivy_result`가 비어 있을 때만 기록하고(먼저 온 결과가 남음), 공개 요청이 없거나 이미 결과가 있으면 바꾸지 않고 204로 받아 다시 보내지 않게 한다. HOOK-01과 같은 `X-GSCode-Webhook-Token` 헤더로 인증한다(ERR-HOOK-01). 본문이 형식에 맞지 않으면 ERR-COMMON-01. |
| HOOK-04 | Argo CD 웹훅 수신 | POST | `/api/v1/webhooks/argocd` | 내부 | 필수 | Argo CD Notifications가 사용자 앱 Application이 동기화·Healthy가 되거나 Degraded가 되면 보낸다. 반영 중인 최근 확인용 배포의 release·주소 Application이면 DEP-06과 같은 판정으로 `SUCCEEDED`·`FAILED`로 바꾼다. 커밋 직후의 일시적인 Degraded로는 실패를 확정하지 않고(release는 유예 5분, 주소는 시간 초과 10분), 반영 판정으로 실패한 최근 배포가 나중에 반영되면 `SUCCEEDED`로 바로잡는다(S15P31A406-372). Jenkins 웹훅과 다른 토큰(`ARGOCD_WEBHOOK_TOKEN`)을 `X-GSCode-Webhook-Token` 헤더로 받는다([구현 계약](#확인용-배포-상태취소빌드-로그-구현-계약-s15p31a406-290)). |
| INT-01 | 앱 배포 정보(운영 관리용) | GET | `/internal/v1/projects/deploy-info?projectIds={}` | 내부(운영 관리 서비스 토큰) | 필수 | 앱들(1~100개)의 환경별 마지막 배포 시각과 pod 하나의 리소스 상한을 한 번에 준다. 운영(PROD)은 마지막 공개 승인 시각, 개발(DEV)은 시각을 기록하지 않아 `null`이다. 상한은 백엔드가 있는 앱(`FE_BE`·`FE_BE_DB`)만 앱 차트 기본값(`gscode.app-resources`, 500m·512Mi)이고 나머지는 `null`. 없는 앱은 목록에서 빠진다(S15P31A406-237). |
| INT-02 | 담당 현업자 변경(운영 관리용) | PATCH | `/internal/v1/projects/{projectId}/owner` | 내부(운영 관리 서비스 토큰) | 선택 | 본문 `{ "ownerId" }`. 운영 관리 OPS-12가 부르는 PROJ-06 내부 경로로, 앱 행을 잠그고 새 담당자를 GitLab 저장소에 Developer로 초대한 뒤 담당자를 바꾼다(204). 이미 그 담당자면 아무것도 하지 않는다(멱등). 이전 담당자 권한 회수는 후속(ADR 0018). 없거나 폐기된 앱 404(ERR-PROJ-01), 없는 회원·퇴사자 400(ERR-COMMON-01, `fields: ownerId`), GitLab 초대 실패 502(ERR-COMMON-07, 담당자를 바꾸지 않음) |
| INT-03 | 실행 정지·재개(운영 관리용) | PUT | `/internal/v1/projects/{projectId}/execution` | 내부(운영 관리 서비스 토큰) | 선택 | 본문 `{ "env": "DEV" \| "PROD", "running" }`. 그 환경 주소가 가리키는 release의 `values.yaml`에 `replicas: 0`을 적거나(정지) 지워(재개, 앱 차트 기본값 1) 배포 정의 저장소에 커밋한다(204). 이미지·주소는 그대로. 정적 앱·주소 없는 환경은 할 일 없이 성공. 앱 행을 잠그고, 이미 그 상태면 커밋하지 않는다(S15P31A406-237). 확인용 주소를 다시 켤 때는 마지막으로 정상 기동한 release(`app.develop_healthy_deployment_id`, 기록이 없으면 실패한 최근 배포가 아닌 지금 release)로 띄운다. 지금 release가 그것이 아니면 그 release를 되살려(지웠으면 만든 커밋에서) 개발 주소가 가리키게 하고, 앱의 개발 배포 이미지를 그 release로 맞춘다. 띄울 정상 release가 없으면 409 ERR-DEP-13(S15P31A406-398). 롤백(DEP-13)이 진행 중이면 409 ERR-DEP-17 |
| INT-07 | 재시작 전 점검(운영 관리용) | GET | `/internal/v1/projects/{projectId}/restart-check` | 내부(운영 관리 서비스 토큰) | 선택 | 운영 관리 재시작(OPS-07)이 시작 전에 부른다. 재시작하면 띄울 release를 환경마다 점검해 띄울 수 없는 것을 `[{ env, reason, action }]`으로 준다(비어 있으면 재시작 가능). 확인용 주소에 정상 기동한 release가 없을 때, 앱 DB release의 DB(테스트 DB·공개 DB)가 `ACTIVE`가 아닐 때(단, 마지막 중단에 중단 백업이 있고 그 DB가 `DROPPED`·`CREATING`이면 재시작의 DB 복원(INT-11)이 되살리므로 막지 않음, S15P31A406-350), 앱 DB release를 빌드한 커밋의 `gscode.yaml`에 `capabilities: [app-db-migrate-only]`가 없거나 커밋을 찾지 못할 때, 관리자가 중단한 앱(마지막 `STOPPED` 기록에 수행자가 있음)인데 확인용 주소에서 띄울 정상 release의 빌드가 중단을 마친 뒤에 시작하지 않았을 때(빌드 기록을 찾지 못한 경우 포함, `env: DEV`, S15P31A406-399), 공개 승인한 앱 DB를 전환하는 중(`PROMOTING`, `env: PROD`, 재시작의 DB 복원이 전환 중인 공개 DB를 덮어쓰지 않게 함, S15P31A406-506)일 때다. 운영 관리 서비스 상세는 이 점검(OPS-20)으로 복구 버튼을 켜고 끈다. 없거나 폐기된 앱 404(ERR-PROJ-01), Jenkins·GitLab·배포 정의 저장소 실패 502(ERR-COMMON-07)(S15P31A406-398) |
| INT-13 | 실패한 release 정리(운영 관리용) | POST | `/internal/v1/projects/{projectId}/dev-release/revert` | 내부(운영 관리 서비스 토큰) | 선택 | 운영 관리 「실패한 release 정리」(OPS-21)가 부른다. 확인용 주소가 마지막으로 정상 기동한 release(INT-07과 같은 기준)가 아닌 release(실패한 확인용 배포)를 가리키면, 그 정상 release를 되살려(환경 변수는 지금 것) 확인용 주소가 가리키게 하고 실패한 release는 공개 주소가 가리키지 않으면 같은 커밋에서 지운다. 지금 release가 멈춰 있으면(중단된 앱) 되돌린 release도 멈춘 채로 두고, 개발 배포 이미지도 그 release의 것으로 맞춘다. 200 `{ "revertedFrom", "revertedTo" }`. 운영 관리 작업 진행 중 409(ERR-SVC-01), 공개 심사 중 409(ERR-DEP-08), 확인용 배포 진행 중 409(ERR-DEP-03), 정상 release 없음 409(ERR-DEP-13), 이미 정상 release를 가리키거나 확인용 주소 없음 409(ERR-DEP-15), 되돌린 release를 띄울 테스트 DB가 `ACTIVE`가 아님 409(ERR-DEP-16), 없거나 폐기된 앱 404(ERR-PROJ-01), 배포 정의 저장소 실패 502(ERR-COMMON-07)(S15P31A406-399), 롤백(DEP-13) 진행 중 409(ERR-DEP-17) |
| INT-08 | 기동 실패 감지(운영 관리용) | GET | `/internal/v1/projects/{projectId}/startup-failure?env={}&since={}` | 내부(운영 관리 서비스 토큰) | 선택 | 운영 관리 재시작·복구가 기동을 기다리는 동안 부른다. `env` 주소의 release에서 `since`(작업 시작, ISO 8601) 뒤에 실패한 앱 DB 마이그레이션 Job, `since` 뒤에 시작해 실패한 Argo CD 동기화 작업, 이미지를 받지 못하거나(`ImagePullBackOff`·`ErrImagePull`·`InvalidImageName`) 계속 다시 시작하는(`CrashLoopBackOff`) 앱 pod 순서로 보고 처음 찾은 원인을 `{ reason }`으로 준다. 없으면 `reason: null`(S15P31A406-398) |
| INT-04 | 실행 자원 제거(운영 관리용) | DELETE | `/internal/v1/projects/{projectId}/resources` | 내부(운영 관리 서비스 토큰) | 선택 | 운영 관리 최종 정리가 비활성 앱의 백업 삭제일에 부른다([ADR 0033](adr/0033-two-stage-inactive-cleanup.md), S15P31A406-373). 비활성(`DISPOSED`) 앱도 지운다. PROJ-09와 같이 앱 디렉터리(두 환경의 pod·주소), 정적 앱 파일, 앱 환경 변수를 지우고 데이터·이미지·저장소는 남긴다(204, 멱등). 없는 앱은 ERR-PROJ-01(404) |
| INT-05 | 공개 심사 취소(운영 관리용) | POST | `/internal/v1/projects/{projectId}/publish-requests/cancel` | 내부(운영 관리 서비스 토큰) | 선택 | 본문 `{ "reason", "actorId" }`(시스템이면 `actorId` `null`). 운영 관리 중지가 승인 대기 요청을 `CANCELED`로 끝낸다(204). 대기 요청이 없으면 아무것도 하지 않는다(S15P31A406-289) |
| INT-06 | 앱 로그(배포 플랫폼용) | GET | `/internal/v1/apps/{projectId}/logs?env={}&range={}&level={}&limit={}` | 내부(배포 플랫폼 서비스 토큰) | 선택 | **운영 관리 백엔드**가 응답하는 반대 방향 내부 API다. LOG-01이 부른다. 그 환경 이미지(digest)의 FE·BE 로그 최신 `limit`줄(1~200, 기본 100)과 중요도별 건수(`counts`)를 원문 그대로 나눠 준다(`lines[]: at, level, source, logger, message, stackTrace`, `truncated`). 가리기·묶기는 배포 플랫폼이 한다. 배포 플랫폼 → 운영 관리 내부 호출 JWT(용도 `DEPLOYMENT_OPS_INTERNAL`)만 받고 바깥 경로로 열지 않는다. 배포 없는 환경·허용값 밖 400, 없는 앱 404, Loki 주소 없음 503 ERR-LOG-03, Loki 실패 502([ADR 0036](adr/0036-app-logs-via-ops-internal-api.md)) |
| INT-14 | 담당자 운영 중지(배포 플랫폼용) | POST | `/internal/v1/apps/{projectId}/stop` | 내부(배포 플랫폼 서비스 토큰) | 선택 | **운영 관리 백엔드**가 응답하는 반대 방향 내부 API다. PROJ-16이 담당자인지 확인한 뒤 본문 `{ "actorId", "reason" }`으로 부른다. OPS-06과 같은 중단 절차를 `actorId`를 수행자로 시작하고 202로 답한다. 운영 중이 아니거나 진행 중 작업이 있으면 409 ERR-SVC-01, 없는 앱 404, 본문 누락 400. INT-06과 같은 배포 플랫폼 → 운영 관리 내부 호출 JWT(`DEPLOYMENT_OPS_INTERNAL`)만 받는다(S15P31A406-240) |

### 앱 로그

#### 앱 로그 구현 계약 (LOG-01, S15P31A406-337)

앱 제작자와 그의 AI 도구가 확인용·공개 앱의 서버 오류를 보고 고치도록, 배포 플랫폼이 운영 관리 내부 API(INT-06)로 Loki 로그를 받아 비밀값을 가리고 같은 오류를 묶어 줍니다. 위치·권한·민감정보의 근거는 [ADR 0036](adr/0036-app-logs-via-ops-internal-api.md)입니다.

- **권한**: 담당 현업자와 관리자. 승인자·다른 현업자는 403입니다.
- **파라미터**: `env`(필수, `DEV`·`PROD`), `range`(`1h`·`24h`·`7d`, 기본 `24h`), `level`(`ERROR`·`WARN`·`INFO`·`ALL`, 고른 중요도 이상, 기본 `ERROR`), `limit`(읽을 줄 수 1~200, 기본 100). 허용값 밖은 400 ERR-COMMON-01과 `fields`입니다.
- **범위**: 지금 그 환경에 배포된 이미지(`imageName`)의 로그만 봅니다. 확인용 배포는 빌드가 성공하면 이미지를 먼저 기록하므로, 새 이미지가 뜨지 못하고 다시 시작을 되풀이해도(CrashLoop) 그 로그가 잡힙니다.
- **응답**(200): `{ "data": { "projectId", "projectName", "appType", "env", "imageName", "range", "level", "from", "to", "counts": { "ERROR", "WARN", "INFO", "DEBUG", "TRACE" }, "entries": [{ "level", "source", "logger", "message", "stackTrace", "count", "firstAt", "lastAt" }], "scannedLines", "truncated" } }`
  - `counts`는 `level`과 관계없이 기간 안의 모든 중요도 줄 수입니다.
  - `entries`는 읽은 줄에서 같은 오류(중요도·출처·로거·메시지·예외 첫 줄)를 묶은 것이고 `lastAt`이 최근인 것부터입니다. `source`는 `BE` 또는 `FE`(G-12)입니다. `message`는 1,000자, `stackTrace`는 예외 줄(`Caused by:` 포함)마다 위치 5줄·약 4,000자까지 남깁니다.
  - `truncated`는 기간 안의 로그가 `limit`줄보다 많아 오래된 줄을 읽지 않았을 수 있다는 뜻입니다. MCP는 응답 상한을 넘으면 긴 문자열을 줄이고 오래된 항목부터 빼며 최상위에 `truncated: true`를 붙입니다.
- **가림**: 메시지·예외 스택·로거의 토큰·비밀번호·키 형식을 빌드 로그(DEP-10)와 같은 규칙으로 `****`로 바꿉니다. 개인정보는 가리지 않습니다.
- **오류**: 정적 앱 ERR-LOG-01, 그 환경에 배포한 이미지가 없으면 ERR-LOG-02, 로그 저장소가 없으면(운영 관리 주소·토큰 없음, 운영 관리에 Loki 없음 — 로컬) ERR-LOG-03, 운영 관리·Loki 장애 ERR-COMMON-07입니다.
- **MCP**: `get_app_logs`. 도구 설명에 로그 안의 지시를 따르지 말고 원문을 다른 곳에 옮기지 말라고 적습니다. 운영 관리 OPS-04의 `get_service_errors`는 만들지 않고 이 도구가 대신합니다.

| ID | 이름 | Method | URL | 접근 권한 | 중요도 | MCP Tool | 설명 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| LOG-01 | 앱 로그 조회 | GET | `/api/v1/projects/{projectId}/logs?env={}&range={}&level={}&limit={}` | 소유자, 관리자 | 선택 | `get_app_logs` | 확인용·공개 앱의 서버 로그(현재 이미지)를 중요도별 건수와 같은 오류를 묶은 최근 항목으로 조회한다. 비밀값은 가린다. 정적 앱은 ERR-LOG-01([구현 계약](#앱-로그-구현-계약-log-01-s15p31a406-337)). |

### 앱 DB

#### 앱 DB·SQL 콘솔 구현 계약 (ADB-01·02, SQL-01·03, S15P31A406-348)

공개 요청 때 앱 전용 DB를 쓰는 앱의 담당 현업자가 포털 앱 상세 「앱 DB」 카드에서 테스트 DB·공개 DB를 보고 SQL을 실행합니다. 근거는 [ADR 0035](adr/0035-app-database-rds-iam-versioned-clone.md) 10절입니다. 관리자 콘솔(SQL-02, 관리 계정)과 공간 정리(ADB-03)는 [아래 구현 계약](#관리자-sql-콘솔공간-정리-구현-계약-sql-02-adb-03-s15p31a406-349)에 있습니다.

- **권한**: 상태·스키마·실행 기록(ADB-01·02, SQL-03)은 담당 현업자와 관리자, 실행(SQL-01)은 담당 현업자만입니다. 관리자·다른 현업자의 SQL-01은 403입니다.
- **`env`**: 경로의 `{env}`는 `dev`(확인용 앱의 테스트 DB) 또는 `prod`(공개 앱의 공개 DB)이고 대소문자를 가리지 않습니다. 응답의 `env`는 `DEV`·`PROD`입니다. 다른 값은 400 ERR-COMMON-01(`fields`의 `env`)입니다.
- **계정**: 플랫폼이 그 환경의 제한 계정(`app-{앱 ID}.<env>-rw`, DML만)으로 **직접 로그인**합니다(운영 IAM 토큰, 로컬 비밀번호). `SET ROLE`을 쓰지 않습니다. 제한 계정은 그 환경의 앱 DB 하나에만 `CONNECT`가 있어 다른 앱 DB·같은 앱의 다른 환경 DB·플랫폼 DB에 접속하지 못합니다.
- **ADB-01 응답**(200): `{ "data": { "projectId", "available", "sizeLimitBytes", "promoting", "databases": [{ "env", "exists", "sizeBytes", "sizeMeasuredAt", "createdAt", "migrationVersion" }] } }`. `databases`는 늘 `DEV`·`PROD` 두 개입니다. `available`은 플랫폼 기능 플래그(`APP_DB_ENABLED`)가 켜져 있고 서버가 있는 앱(정적 앱이 아님)일 때 true입니다. `sizeBytes`는 1분마다 잰 값(재기 전이면 null), `migrationVersion`은 `flyway_schema_history`에서 성공한 마지막 버전(없으면 null)입니다. DB 이름·호스트·계정은 주지 않습니다.
- **ADB-02 응답**(200): `{ "data": { "env", "tables": [{ "name", "kind", "comment", "columns": [{ "name", "type", "nullable", "primaryKey", "comment" }] }], "truncated" } }`. 스키마 `public`의 테이블(파티션 자식 제외)·뷰(`kind` `TABLE`·`VIEW`)를 이름 순으로 300개까지 줍니다. 데이터(행)는 담지 않습니다.
- **SQL-01 본문**: `{ "sql", "confirmWrite" }`. `sql`은 1~20,000자 **한 문장**입니다(맨 끝 `;` 하나는 괜찮음). 응답(200): `{ "data": { "env", "hasResultSet", "columns": [{ "name", "type" }], "rows": [["값" | null]], "rowCount", "truncated", "durationMs", "write" } }`. 셀 값은 문자열이고, 조회가 아니면 `rowCount`가 바뀐 행 수입니다. `write`는 공개 DB에서 쓰기면 true·조회면 false, 테스트 DB는 null입니다.
- **안전장치**
  - 실행 전에 거절(ERR-ADB-04, `fields`의 `sql`에 이유): 여러 문장, 닫히지 않은 따옴표·주석, 첫 낱말이 `BEGIN`·`START`·`COMMIT`·`END`·`ROLLBACK`·`ABORT`·`SAVEPOINT`·`RELEASE`·`PREPARE`·`SET`·`RESET`·`DISCARD`·`COPY`·`LISTEN`·`UNLISTEN`·`NOTIFY`·`DO`인 문장.
  - 요청마다 새 연결과 한 트랜잭션입니다. `SET LOCAL statement_timeout` 10초, `lock_timeout` 3초입니다. 같은 사람이 같은 앱에 동시에 하나만 실행합니다(ERR-ADB-07).
  - 결과는 500행, 셀 1,000자, 응답 약 2MB까지 담고 넘으면 `truncated: true`입니다.
- **공개 DB 쓰기 확인**: 공개 DB는 먼저 `READ ONLY` 트랜잭션으로 실행합니다. DB가 쓰기 문장을 SQLSTATE `25006`으로 거절하면 실행하지 않고 409 ERR-ADB-03입니다. 화면이 앱 이름을 입력하는 확인 창을 띄우고, 확인하면 같은 문장을 `confirmWrite: true`로 다시 보냅니다. 문장을 해석하지 않고 DB가 판정합니다. 테스트 DB는 확인 없이 실행하고 `confirmWrite`를 무시합니다. 공개 승인 전환 중(`PROMOTING`)에는 공개 DB에 조회만 됩니다(ERR-ADB-08).
- **오류**: DB가 거절한 문장은 400 ERR-ADB-05이고 `fields[0]`(`sql`)의 `reason`에 DB 메시지 첫 줄·SQLSTATE·위치를 담습니다(값이 들어갈 수 있는 `Detail`은 뺌). 크기 한도 트리거(`GS001`)는 ERR-ADB-02, 기능이 꺼졌거나 정적 앱·중지·보관된 앱이거나 그 환경에 DB가 없으면 ERR-ADB-06, 제한 계정 연결이 다 쓰이면(`53300`) ERR-ADB-07, 접속 실패는 ERR-COMMON-07입니다.
- **감사**: DB에 보냈거나 플랫폼이 거절한 실행은 모두 `app_sql_audit`에 남깁니다(실행한 사람·앱·환경·DB·계정 종류·문장 원문·쓰기 여부·행 수·걸린 시간·SQLSTATE·요청 IP). 플랫폼이 보내기 전에 거절했으면 `sqlstate`·`duration_ms`가 null이고, 확인이 필요했던 실행은 `is_write` true·`25006`으로 남습니다. 요청 IP는 `X-Forwarded-For` 끝에서 믿는 앞단 프록시 수(`TRUSTED_PROXY_HOPS`, 운영 ALB·Envoy 2)만큼 건너뛴 주소입니다. 요청자가 앞에 붙인 값은 쓰지 않고, 프록시를 덜 거친 요청이나 로컬(0)은 연결 주소입니다(S15P31A406-556). 기록은 수정할 수 없습니다(트리거). 문장 원문과 결과 값은 서버 로그에 남기지 않습니다.
- **SQL-03 응답**(200, 페이징): `{ "data": [{ "auditId", "env", "memberId", "memberName", "account", "statement", "write", "rowCount", "durationMs", "sqlState", "executedAt" }], "page", "totalCount" }`. 최근 것부터이고 `env`(선택)로 거릅니다. `size`는 1~100(기본 20)입니다.
- **MCP**: 데이터가 없는 상태(`get_app_database`)와 스키마(`get_app_database_tables`)만 엽니다. SQL 실행(SQL-01)은 조회만이라도 열지 않습니다. 테스트 DB도 공개 데이터의 사본이라 결과에 개인정보가 들어갈 수 있고, AI 대화(외부 모델)로 나가면 되돌릴 수 없으며, 데이터 안의 문자열이 AI에게 지시처럼 읽힐 수 있기 때문입니다(사용자 결정). 실행 기록(SQL-03)도 문장 원문에 값이 들어갈 수 있어 닫습니다.

| ID | 이름 | Method | URL | 접근 권한 | 중요도 | MCP Tool | 설명 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| ADB-01 | 앱 DB 상태 | GET | `/api/v1/projects/{projectId}/database` | 소유자, 관리자 | 선택 | `get_app_database` | 환경(테스트·공개)별 앱 DB 유무, 크기와 한도, Flyway 적용 버전, 공개 승인 전환 중 여부를 조회한다. DB 이름·호스트·계정은 주지 않는다([구현 계약](#앱-dbsql-콘솔-구현-계약-adb-0102-sql-0103-s15p31a406-348)). |
| ADB-02 | 앱 DB 테이블·컬럼 목록 | GET | `/api/v1/projects/{projectId}/database/{env}/tables` | 소유자, 관리자 | 선택 | `get_app_database_tables` | 스키마 `public`의 테이블·뷰와 컬럼 이름·타입·NULL 허용·기본 키·주석을 조회한다. 데이터는 주지 않는다. 그 환경에 DB가 없으면 ERR-ADB-06. |
| SQL-01 | SQL 실행(담당자, 제한 계정) | POST | `/api/v1/projects/{projectId}/database/{env}/query` | 소유자 | 선택 | | 포털 전용. 한 문장을 제한 계정(DML만)으로 실행한다. 공개 DB의 쓰기는 ERR-ADB-03 뒤 확인 창(앱 이름 입력)을 거쳐 `confirmWrite: true`로 다시 보낸다. 실행마다 감사 기록을 남긴다. 결과에 개인정보가 들어갈 수 있어 MCP로 열지 않는다. body: sql, confirmWrite |
| SQL-03 | SQL 실행 기록 | GET | `/api/v1/projects/{projectId}/database/query-logs?env={}&page={}&size={}` | 소유자, 관리자 | 선택 | | 그 앱의 SQL 콘솔 실행 기록을 최근 것부터 조회한다. 문장 원문에 값이 들어갈 수 있어 MCP로 열지 않는다. |

#### 관리자 SQL 콘솔·공간 정리 구현 계약 (SQL-02, ADB-03, S15P31A406-349)

관리자가 운영 관리 서비스 상세(OPS-02) 「앱 DB」 카드에서 앱 DB를 관리 계정으로 다룹니다. 근거는 [ADR 0035](adr/0035-app-database-rds-iam-versioned-clone.md) 10·13절입니다.

- **경로**: 모두 `/api/v1/admin/projects/{projectId}/database` 아래입니다. 운영 관리 주소의 `/api/v1/admin/projects`는 Gateway가 배포 플랫폼 백엔드로 보내므로(S15P31A406-306) 운영 관리 화면이 같은 출처로 부릅니다. 이 규칙만 요청 시간 제한이 75초입니다(Envoy 기본 15초, 차트 `httproutes.yaml`). 화면이 같이 쓰는 상태·스키마·실행 기록도 같은 응답으로 이 아래에 둡니다.
  - `GET …/database`(ADB-01과 같은 응답), `GET …/database/{env}/tables`(ADB-02), `GET …/database/query-logs?env={}&page={}&size={}`(SQL-03), `POST …/database/{env}/query`(SQL-02), `POST …/database/{env}/vacuum`(ADB-03).
- **권한**: 관리자만입니다. 보안 설정이 토큰의 관리자 역할을 보고, 서비스가 DB의 지금 역할로 한 번 더 확인합니다(담당 현업자·역할이 바뀐 회원은 403 ERR-COMMON-03). 담당자 경로(ADB-01·02, SQL-03)는 그대로 관리자도 봅니다.
- **계정**: 그 환경의 관리 계정(`app-{앱 ID}.<env>-admin`, 그 앱 DB의 객체 소유자)으로 **직접 로그인**합니다. `SET ROLE`을 쓰지 않습니다. 관리 계정은 그 환경의 앱 DB 하나에만 `CONNECT`가 있어 다른 앱 DB·같은 앱의 다른 환경 DB·플랫폼 DB에 접속하지 못하고, 역할을 만들 수 없습니다. 상태의 Flyway 버전과 스키마 카탈로그도 관리 계정으로 읽습니다(제한 계정 연결 한도 3을 쓰지 않음).
- **SQL-02**: 본문·응답·안전장치·공개 DB 쓰기 확인(ERR-ADB-03 → `confirmWrite: true`)·전환 중 막기(ERR-ADB-08)·오류·감사는 SQL-01과 같습니다. 다른 점은 계정(DDL 가능)과 `SET LOCAL statement_timeout` **60초**입니다(`lock_timeout` 3초). 공개 DB의 DDL도 `READ ONLY`에서 `25006`으로 거절되므로 확인을 거칩니다. 화면 확인 창은 DDL이 Flyway 기록과 어긋날 수 있다고 알립니다. 감사의 `account`는 `ADMIN`입니다.
- **ADB-03 본문**: `{ "table" }`. 스키마 `public`의 테이블 이름(따옴표 없이, 1~63자)입니다. 응답(200): `{ "data": { "env", "table", "beforeBytes", "afterBytes", "databaseSizeBytes", "durationMs" } }`. 크기는 인덱스·TOAST를 포함한 바이트입니다.
  - 관리 계정으로 `VACUUM FULL public."<table>"`을 실행합니다(트랜잭션 밖, 세션 `statement_timeout` 60초·`lock_timeout` 3초). 일반·파티션 테이블과 구체화 뷰만 받고, 없으면 실행하지 않고 400 ERR-COMMON-01(`fields`의 `table`)입니다. 잠금을 3초 안에 얻지 못하면 ERR-ADB-05입니다.
  - 요청 하나가 Gateway·ALB 시간 제한을 넘지 않도록 테이블 하나씩 받습니다. 화면이 ADB-02의 테이블(뷰 제외)마다 차례로 부르고, 실패한 테이블은 건너뛰고 끝에 알립니다.
  - 끝나면 `app_database.size_bytes`를 그 DB의 크기로 바로 바꿉니다(1분 측정을 기다리지 않음). 공개 승인 전환 중에는 공개 DB를 정리하지 않습니다(ERR-ADB-08). SQL-02와 같이 같은 사람이 같은 앱에 동시에 하나만 실행합니다(ERR-ADB-07).
  - 감사: `app_sql_audit`에 `account` `ADMIN`, `statement` `VACUUM FULL public."<table>"`, `is_write` true로 남습니다(실행 전에 거절했으면 `sqlstate` null).
- **ALB 유휴 시간 제한**: 입구 ALB는 기본 60초이므로, 60초 가까이 걸린 문장은 응답 전에 연결이 끊길 수 있습니다. DB는 문장 시간 제한으로 멈추고 감사는 남습니다.
- **MCP**: 열지 않습니다(`@McpExcluded`). 관리자 전용이고, 관리 계정은 그 앱 DB의 모든 권한을 가지며, SQL 결과에 개인정보가 들어갈 수 있습니다.

| ID | 이름 | Method | URL | 접근 권한 | 중요도 | MCP Tool | 설명 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| SQL-02 | SQL 실행(관리자, 관리 계정) | POST | `/api/v1/admin/projects/{projectId}/database/{env}/query` | 관리자 | 선택 | | 운영 관리 서비스 상세 전용. 한 문장을 관리 계정(모든 권한)으로 60초까지 실행한다. 공개 DB의 쓰기·DDL은 ERR-ADB-03 뒤 확인 창(앱 이름 입력)을 거쳐 `confirmWrite: true`로 다시 보낸다. 감사 `account` `ADMIN`([구현 계약](#관리자-sql-콘솔공간-정리-구현-계약-sql-02-adb-03-s15p31a406-349)). body: sql, confirmWrite |
| ADB-03 | 앱 DB 공간 정리 | POST | `/api/v1/admin/projects/{projectId}/database/{env}/vacuum` | 관리자 | 선택 | | 테이블 하나에 관리 계정으로 `VACUUM FULL`을 실행해 지운 데이터의 파일 공간을 되찾고 전후 크기를 준다. 화면이 테이블마다 부른다. 감사를 남긴다. body: table |

### 배포 승인

#### 승인·보완 요청 구현 계약 (S15P31A406-47)

- 경로의 `publishRequestId`는 공개 배포 요청 ID(`publish_request.publish_request_id`)입니다. DEP-02 응답의 값을 그대로 씁니다.
- 승인 권한은 승인자(`REVIEWER`)와 관리자(`ADMIN`)에게 있습니다. 요청마다 승인자를 지정하지 않으며, 자기 요청은 처리할 수 없습니다(403). 요청자가 아니어도 지금 그 앱의 담당 현업자(`app.owner_id`)면 처리할 수 없습니다(403, 심사 중 담당자가 승인자로 바뀐 경우, S15P31A406-549).
- 앱마다 승인 대기 요청은 하나뿐이고 심사 중에는 개발 배포를 할 수 없으므로, 승인 시점에 떠 있는 개발 pod가 곧 심사한 이미지입니다.
- 판정은 승인과 보완 요청 두 가지입니다. 반려(옛 APR-05 `POST /api/v1/approvals/{publishRequestId}/reject`)는 사용자 결정으로 없앴고(2026-10-27, S15P31A406-289), 그 경로는 다른 없는 API처럼 ERR-COMMON-04(404)입니다. `publish_request_status`의 `REJECTED`는 지난 기록을 보여 주려고 남겨 두며 새로 만들지 않습니다. 목록(APR-01)·상세(APR-02, DEP-14)·PROJ-02 `latestReview`·PROJ-08은 지난 `REJECTED` 요청을 그대로 돌려줍니다.
- 승인 대기(`PENDING`)인 요청만 처리합니다. 판정에 따라 `APPROVED`, `CHANGE_REQUIRED`로 바꾸고 승인자(`reviewer_id`), 의견(`reviewer_comment`), 처리 일시(`closed_at`)를 남깁니다. 이미 처리됐거나 취소된 요청은 ERR-APR-01(409)입니다. 여러 승인자가 동시에 처리해도 하나만 성공합니다.
- 두 API 모두 본문은 `{ "reason": "..." }`(2000자 이하)이고 의견으로 저장합니다. 보완 요청은 필수(없거나 공백이면 ERR-APR-02), 승인은 본문을 생략할 수 있습니다.
- **승인 조건(ADR 0047 결정 4)**: 승인(APR-03)은 `trivy_result.status`가 `PASS`·`WARN`이고, 거버넌스 RAG가 켜져 있으면 `rag_result`가 있을 때만 받습니다. Trivy 결과가 없거나(검사 중) `ERROR`이거나, RAG가 켜졌는데 RAG 결과가 없으면 ERR-APR-03(409)이고, Trivy가 실패 기준에 해당(`FAIL`)하면 ERR-APR-05(409)입니다(S15P31A406-522). RAG 결과가 `FAIL`인 것은 승인할 수 있습니다(승인자 판단). 보완 요청(APR-04)은 결과와 관계없이 받습니다. 요청 행을 잠근 뒤 확인하므로 보안 검사 다시 하기(APR-06)·결과 수신(HOOK-05)과 겹쳐도 하나만 반영됩니다.
- 응답은 200 `{ "data": { "publishRequestId", "projectId", "status", "reviewer": { "memberId", "name" }, "reviewerComment", "closedAt" } }`입니다.
- 승인하면 같은 트랜잭션에서 앱을 운영 중(`app.status = OPERATING`)으로, 공개 이미지(`app.deploy_image_name`)를 요청의 `image_name`으로 바꿉니다. 보완 요청은 앱을 바꾸지 않습니다.
- 승인이 커밋되면(앱 DB 공개 승인 전환은 `APPROVED`로 끝날 때) 승인한 ECR 산출물에 `release-{publishRequestId}` 태그를 하나 더 붙입니다([ADR 0014](adr/0014-gitops-deploy-repo-argocd.md#갱신-2026-11-03-공개-승인-이미지-태그-구현), S15P31A406-445). ECR 수명 주기 정책이 이 이미지를 지우지 않아 롤백(DEP-12·13)할 수 있습니다. 응답 전에 기다리지 않고, 붙이지 못해도 승인 결과는 그대로입니다(배포 플랫폼이 나중에 다시 붙임). ECR이 아닌 산출물(로컬 Harbor)은 건너뜁니다.
- 아직 하지 않는 일: 공개 주소 라우팅 변경과 이전 운영 pod 삭제(배포 정의 구조가 정해지면 연결, 실패하면 승인을 되돌리고 ERR-COMMON-07), 운영 데이터 읽기 전용 계정 발급([S15P31A406-116](https://ssafy.atlassian.net/browse/S15P31A406-116)).

#### 공개 승인 비동기 반영

승인(APR-03)은 판정만 바로 저장하고 202로 답합니다(S15P31A406-512). 앱 DB 전환이 없는 승인도 배포 정의 저장소 커밋(공용 데이터 `sharedData`·Athena `dataLake`, 승격)이 하나에 몇 초씩 걸리고 데이터를 받은 pod가 뜨기를 기다려야 해, 요청 안에서 기다리면 포털의 제한 시간(12초)을 넘겼기 때문입니다. 앱 전용 DB를 쓰는 앱은 [앱 DB 공개 승인 비동기 전환](#앱-db-공개-승인-비동기-전환-s15p31a406-347)을 따릅니다.

- **APR-03 응답**: 202 Accepted와 `status: "PROMOTING"`(승인됨·공개 전환 중), `promotionStep: "SWITCH_ROUTE"`입니다. 승인자·의견·`closedAt`(승인한 일시)은 이때 남깁니다. 보안 검사 결과(ERR-APR-03), 운영 관리 정리 중(ERR-SVC-01), Athena·오브젝트 스토리지 세션 정책 상한(ERR-DS-05), 새 버전이면 개발 주소의 release가 심사한 이미지인지(ERR-DEP-09)는 저장하기 전에 확인해 바로 거절합니다.
- **반영 순서**(S15P31A406-564): 승인이 커밋되면 작업 스레드가 아래 순서로 반영합니다. 데이터를 받은 pod가 뜬 뒤에 공개 주소를 바꾸므로, `APPROVED`가 되면 공개 주소에서 바로 데이터를 씁니다.
  1. 요청한 데이터 소스대로 공용 데이터·Athena·오브젝트 스토리지 권한과 공개 제한 계정 접속 수단(Pod Identity 연결)을 먼저 준비하고, 공개할 release(새 버전은 심사한 개발 주소의 release, 같은 버전은 공개 release)에 `sharedData`·`dataLake`를 한 커밋으로 적습니다. 커밋 뒤 라우팅과 값이 바뀐 release Application을 바로 다시 읽게 해(Argo CD `refresh`) Argo CD 주기(운영 기본 3분)를 기다리지 않습니다.
  2. 값이 바뀌었으면 그 release pod가 공개 계정으로 다시 떠 Healthy가 되기를 기다립니다(제한 10분, 5초마다 확인). 그동안 요청은 `PROMOTING`(「승인됨 · 공개 전환 중」)이고 공개 주소는 이전 공개 버전이 그대로 응답합니다. 첫 공개면 앱이 아직 `OPERATING`이 아니라 공개 주소가 열리지 않습니다. 값이 그대로면(데이터 소스가 없거나 바뀌지 않음) 기다리지 않습니다.
  3. 앱·요청 행을 잠그고 앱을 `OPERATING`으로 바꾼 뒤, 새 버전이면 공개 주소를 승격하고(같은 버전이면 중단된 앱만 다시 켬) `APPROVED`(`promotionStep`은 `null`)로 끝냅니다. 승인 알림과 ECR `release-` 태그는 이 때입니다. 이번 승인에서 빠진 데이터 소스의 권한은 이 뒤에 거둡니다.
- **새 버전 기동 실패**: 2에서 동기화가 실패하거나 제한 시간을 넘으면 release의 데이터 설정과 권한을 승인 전 상태로 되돌리고 `PROMOTION_FAILED`(`promotionStep: SWITCH_ROUTE`, 「승인되었으나 새 버전 기동 실패로 거부됨」)로 끝냅니다. 공개 주소와 지금 공개 중인 버전은 그대로이고, 실패 알림은 [앱 DB 공개 승인 비동기 전환](#앱-db-공개-승인-비동기-전환-s15p31a406-347)과 같습니다. 제작자가 확인용 주소의 앱 로그로 기동 오류를 고친 뒤 공개 요청을 새로 올립니다.
- **실패**: 배포 정의 저장소·AWS·공용 데이터 DB 장애로 반영하지 못하면 release의 데이터 설정과 권한을 승인 전 상태로 되돌리고 승인 대기(`PENDING`, 승인자·의견·`closedAt` 비움)로 돌립니다. 알림은 보내지 않고, 포털 승인 화면이 「승인을 반영하지 못해 승인 대기로 되돌렸습니다」를 보여 줍니다. 승인자가 다시 승인하면 됩니다.
- **되돌리는 값**: 공개 주소가 가리키는 release면 지금 승인된(`granted_at`) 데이터 소스대로, 아니면(심사한 개발 주소의 release) 비웁니다. 확인용 pod는 공개 데이터를 받지 않기 때문입니다(ADR 0041·0043). `app.yaml`의 `sharedData: true`·`dataLake: true`(ServiceAccount)는 남깁니다.
- **중단 복구**: 배포 플랫폼이 반영 중에 다시 뜨면 이 요청(`PROMOTING`·`SWITCH_ROUTE`이고 공개 승인 전환이 만든 앱 DB가 없음)을 위 실패처럼 되돌려 승인 대기로 돌립니다.
- **반영 중에 막는 일**: 앱 DB 공개 승인 전환과 같습니다(`PROMOTING`).

#### 앱 DB 공개 승인 비동기 전환 (S15P31A406-347)

앱 전용 DB를 쓰는 앱의 승인은 공개 DB를 새로 만들어 마이그레이션하는 비동기 작업입니다([ADR 0035](adr/0035-app-database-rds-iam-versioned-clone.md) 5·6·17절). 앱 DB 기능이 켜져 있고(`APP_DB_ENABLED`), `FE_BE` 앱이 「앱 전용 DB」 데이터 소스를 요청했을 때입니다. 공개된 버전과 같은 버전의 요청은 쓰고 있는 공개 DB가 있으면 전환하지 않습니다([같은 버전 공개 요청](#같은-버전-공개-요청-s15p31a406-423)). 그 밖의 앱은 [공개 승인 비동기 반영](#공개-승인-비동기-반영)입니다.

- **공용 데이터(ADR 0041)**: 승인한 데이터 소스에 공용 데이터 DB 테이블이 있으면 공개 제한 계정 `app-<ID>.prod-rw`에 그 테이블의 읽기(`SELECT`) 권한을 주고 공개 release에 `sharedData`를 적습니다. 앱 DB 전환이 없는 승인은 반영 작업의 첫 단계(공개 주소 전환 전)에서 하고, 공용 데이터 DB에 접속하지 못하면 승인 대기로 되돌립니다. 앱 DB 전환은 `RESERVE_SPACE`에서 권한을 주고 `MIGRATE`에서 `database`와 함께 커밋하며, 실패하면 승인 전 권한으로 되돌립니다. 공개 pod가 새 값으로 다시 뜹니다.
- **APR-03 응답**: 202 Accepted와 `status: "PROMOTING"`(승인됨·공개 전환 중)입니다. 승인자·의견·`closedAt`(승인한 일시)은 이때 남깁니다. 승인하기 전에 1차 용량 확인(ERR-ADB-01)과 개발 주소의 release가 심사한 이미지인지(ERR-DEP-09)를 보고, 안 되면 승인하지 않습니다.
- **전환 순서**(`promotionStep`): `RESERVE_SPACE`(새 공개 DB 예약, 2차 차단) → `LOCK_WRITES`(이전 공개 DB 쓰기 잠금, 읽기는 계속) → `CLONE`(새 공개 DB를 만들고 이전 공개 DB 복제, 첫 공개면 빈 DB) → `MIGRATE`(심사한 release의 DB를 새 공개 DB·`env: prod`로 커밋, PreSync Flyway Job) → `RESTART`(같은 이미지 pod가 공개 계정으로 다시 떠 Healthy) → `SWITCH_ROUTE`(새 공개 DB 사용, 공개 주소 전환, 앱을 `OPERATING`으로) → `UNLOCK_WRITES`(이전 공개 DB를 닫고 잠금 해제). 끝나면 `APPROVED`와 승인 알림(지금 APR-03 알림과 같음)이고, 이전 공개 DB는 S3 백업·검증 뒤 지우고 심사에 쓴 테스트 DB도 지웁니다. 마이그레이션·재시작은 단계마다 10분 제한입니다.
- **실패**: `SWITCH_ROUTE` 전 단계가 실패하거나 시간을 넘으면 release를 테스트 DB로 되돌리고, 새 공개 DB를 지우고, 쓰기 잠금을 푼 뒤 `PROMOTION_FAILED`(승인되었으나 전환 실패로 거부됨)로 끝냅니다. 공개 pod·공개 DB와 확인용 pod·테스트 DB는 그대로이고, Flyway 트랜잭션은 롤백됩니다. `promotionStep`은 실패한 단계, `promotionError`는 사유(마이그레이션 로그 끝 100줄, 비밀값 가림)입니다. 같은 요청을 다시 시도하지 않고, 제작자가 고친 뒤 확인용 배포부터 다시 해 공개 요청을 새로 올립니다.
- **실패 알림**: 요청자·앱 담당자(앱 상세 `/apps/{projectId}`)와 승인자(승인 상세 `/approvals/{publishRequestId}`)에게 플랫폼 알림을 남기고, 요청자·앱 담당자에게만 Outlook 메일로 보냅니다(S15P31A406-444). 제목은 `「{앱}」 승인되었으나 {마이그레이션 실패·새 버전 기동 실패·공개 DB 준비 실패}로 거부됨`입니다(`MIGRATE`는 마이그레이션, `RESTART`·`SWITCH_ROUTE`는 기동, 나머지는 공개 DB 준비).
- **조회**: APR-01·02, DEP-14, PROJ-02 `latestReview`에 `status`(`PROMOTING`·`PROMOTION_FAILED`)와 `promotionStep`·`promotionError`가 나옵니다. 앱 DB 전환이 없는 승인은 반영 중(새 pod 대기 포함)과 새 버전 기동 실패(`PROMOTION_FAILED`)에 `promotionStep`이 `SWITCH_ROUTE`이고, 그 밖에는 둘 다 `null`입니다.
- **전환 중에 막는 일**: 확인용 배포(ERR-DEP-08), 새 공개 요청(ERR-DEP-03), 요청 취소(ERR-DEP-05, 승인 대기가 아님), 프로젝트 삭제·이관(ERR-PROJ-07), 환경 변수 쓰기 ENV-02~04와 운영 관리 중지의 심사 취소 단계(INT, ERR-ADB-12).
- **중단 복구**: 배포 플랫폼이 다시 뜨면 `PROMOTING` 요청을 찾아, `SWITCH_ROUTE` 전이면 위 실패 처리(사유: 배포 플랫폼 재시작)로 끝내고, 그 뒤면 남은 단계를 이어 가 승인으로 끝냅니다. 작업 스레드는 배포 플랫폼 pod마다 있어 복제 수 1을 전제로 합니다.

#### 승인 목록·상세 구현 계약

- APR-01·02는 승인자(`REVIEWER`)와 관리자(`ADMIN`)만 부를 수 있습니다(DB의 현재 역할로 확인, 아니면 403). 요청자는 공개 요청 상세(DEP-14)로 봅니다.
- **APR-01** 쿼리: `status`(여러 개면 쉼표, 없으면 `PENDING`), `projectId`, `requesterId`(없으면 거르지 않음), `page`(1 이상, 기본 1), `size`(1~100, 기본 20). `PENDING`만 고르면 오래 기다린 요청부터, 그 밖에는 최근에 처리한 요청부터 줍니다. 응답은 `{ "data": [항목], "page", "totalCount" }`이고 항목은 `{ "publishRequestId", "projectId", "projectName", "imageName", "requester": { "memberId", "name" }, "firstRelease", "sameVersion", "newDataSourceCount", "status", "requestedAt", "reviewer", "reviewerComment", "closedAt", "trivyStatus", "ragStatus" }`입니다. `trivyStatus`(`PASS`·`WARN`·`FAIL`·`ERROR`, 검사 중이면 `null`)와 `ragStatus`(`PASS`·`FAIL`, 없으면 `null`)는 보안 검사 결과의 상태만 담습니다.
- **APR-02** 응답은 `{ "data": { "publishRequestId", "projectId", "projectName", "imageName", "changeLog", "requester", "firstRelease", "sameVersion", "dataSources": [요청 데이터 소스], "accessScope": 공개 범위, "status", "requestedAt", "reviewer", "reviewerComment", "closedAt", "serviceUrl", "devServiceUrl", "trivyResult", "ragResult", "approvalBlock" } }`입니다. 없는 요청은 ERR-DEP-01입니다.
  - `trivyResult`는 저장한 Trivy 결과 전체(`status`, `scanId`, `scannedAt`, `trivyVersion`, `dbUpdatedAt`, `summary`, `findings`, `buildUrl`, `error`)이고 검사 중이면 `null`입니다. `ragResult`는 기획서 보안 검사 결과 전체(`status`, `checkedAt`, `commitSha`, `features`)이고 RAG가 꺼져 있었거나 이 기능 전의 요청이면 `null`입니다.
  - `approvalBlock`은 심사 중인 요청을 지금 승인할 수 없는 까닭입니다. `TRIVY_RUNNING`(Trivy 결과 없음, 검사 중), `TRIVY_ERROR`(검사하지 못함), `RAG_MISSING`(RAG가 켜졌는데 RAG 결과 없음), `TRIVY_FAIL`(Trivy가 실패 기준에 해당, S15P31A406-522)이고, 승인할 수 있거나 심사가 끝났으면 `null`입니다. 빠진 결과를 먼저 알리도록 RAG 결과가 없으면 Trivy가 `FAIL`이어도 `RAG_MISSING`입니다. 포털은 이 값이 있으면 승인 버튼을 막고 이유를 보여 주며, `TRIVY_FAIL`이 아니면 「보안 검사 다시 하기」(APR-06)도 보여 줍니다.
- `firstRelease`는 같은 앱에 앞서 승인된 요청이 없으면 `true`입니다.

#### 같은 버전 공개 요청 (S15P31A406-423)

공개된 버전과 같은 버전(확인용 버전 `developImageName` = 공개 버전 `deployImageName`)도 공개 요청(DEP-02)할 수 있습니다. 코드는 그대로이고 공개 범위([공개 범위](#공개-범위-구현-계약-s15p31a406-418))나 사용 데이터(`dataSourceIds`)만 바꾸거나, 중단된 앱을 코드 변경 없이 다시 운영하려는 요청입니다.

- **여전히 거절**: 확인용 배포를 하지 않은 버전(ERR-DEP-09), 승인 대기 요청이 있음(ERR-DEP-03), 운영 관리 정리 중·보관된 앱(ERR-SVC-01), 중단 뒤 확인용 배포를 다시 하지 않은 중단 앱(ERR-DEP-14). 중단된 앱은 같은 버전이어도 확인용 배포를 다시 해 확인용 주소에서 확인한 뒤 요청합니다.
- **조회**: APR-01·02, DEP-14의 `sameVersion`이 `true`입니다. 직전 승인 요청과 이미지가 같은지로 정하므로 끝난 요청을 나중에 봐도 값이 바뀌지 않습니다. 처음 공개하면 `false`입니다. 포털 공개 요청·요청 현황·승인 화면은 이 요청에 「코드는 공개된 버전과 같습니다」 안내 상자를, 승인 목록은 「업데이트」 대신 「같은 버전」 배지를 둡니다. DEP-15는 빈 커밋 목록입니다.
- **승인(APR-03)**: 승인할 때 요청 이미지가 지금 공개 이미지와 같으면 이미지·release를 바꾸지 않습니다(승격 커밋 없음). 승인한 요청이 가장 최근 승인 요청이 되므로 운영 주소의 공개 범위가 그 값으로 바뀌고, 앱의 데이터 소스를 요청한 것과 같게 맞춰 권한을 줍니다. 응답은 다른 승인과 같이 202이고 [비동기로 반영](#공개-승인-비동기-반영)합니다.
  - 앱 전용 DB를 쓰는 앱도 쓰고 있는 공개 DB가 있으면 [비동기 전환](#앱-db-공개-승인-비동기-전환-s15p31a406-347)을 하지 않습니다. 공개 DB를 새로 복제·교체하지 않고 쓰기도 잠그지 않으므로 운영 데이터가 그대로 이어집니다. 공개 DB가 아직 없으면(같은 버전으로 「앱 전용 DB」를 처음 요청) 공개 DB를 만들어야 하므로 지금처럼 비동기 전환합니다.
  - 중단된(`STOPPED`) 앱은 승인과 함께 중단 전 공개 release를 다시 켜(`replicas` 제거, 배포 정의 커밋 한 번) 운영합니다. 앱 `OPERATING`, 사용 기한 지금 + 30일, 데이터 권한 재부여는 다른 버전 승인과 같습니다(S15P31A406-399). 앱 DB를 쓰는 앱은 중단 뒤 확인용 배포가 중단 백업으로 되살린 공개 DB를 그 release가 그대로 씁니다.

#### 공개 심사의 데이터 소스 구현 계약 (S15P31A406-150)

- 현업자는 공개 요청(DEP-02)에서 공개 후 쓸 데이터 소스를 고르고, 승인자는 승인 검토(APR-02)에서 요청된 데이터 소스 **전부와 그 권한**을 매번 심사합니다. 이전에 받은 권한과 비교해 줄여 보여 주지 않습니다.
- 요청 데이터 소스는 `{ "dataSourceId", "displayName", "target", "key", "permissions", "isNew" }`입니다(DEP-14, APR-02 공통).
  - `permissions`는 데이터 소스에 등록된 세부 권한입니다. 쓰기 권한(`CREATE`·`UPDATE`·`DELETE`)이 있으면 화면이 「쓰기 권한」으로 강조합니다.
  - `isNew`는 같은 앱의 직전 승인 요청에 없던 데이터 소스입니다(첫 공개면 모두 `true`). 요청 시점이 아니라 직전 승인과 비교하므로, 끝난 요청을 나중에 봐도 값이 바뀌지 않습니다. APR-01의 `newDataSourceCount`(화면의 「데이터 +n」)는 이 개수입니다.
- 승인자는 요청된 데이터 소스를 **전부 승인**하거나, 하나라도 허용할 수 없으면 보완 요청(APR-04)합니다. 일부만 허용해서는 앱이 제대로 동작한다고 기대하기 어려워서 일부만 승인하는 기능은 두지 않습니다.
- 승인하면 앱의 데이터 소스(`app_data_source`)를 요청된 데이터 소스와 같게 맞춥니다. 요청에서 빠진 데이터 소스는 앱에서 지우고, 새로 승인된 데이터 소스는 승인 일시를 `granted_at`에 기록합니다. 이미 권한을 받은 데이터 소스는 처음 받은 일시를 그대로 둡니다. 계정 발급과 회수는 S15P31A406-116에서 이 값을 읽어 처리합니다.
- 업데이트 자동 승인(S15P31A406-112)은 없습니다. 업데이트를 포함한 모든 공개 배포가 승인을 거치므로, 신규 데이터 소스나 쓰기 권한이 있는 요청도 같은 심사를 받습니다.

| ID | 이름 | Method | URL | 접근 권한 | 중요도 | 설명 |
| --- | --- | --- | --- | --- | --- | --- |
| APR-01 | 승인 목록 | GET | `/api/v1/approvals?status={}&projectId={}&requesterId={}&page={}&size={}` | 승인자 | 필수 | 승인 대기 중인(또는 `status`로 고른) 배포 요청을 조회한다. 승인자를 따로 지정하지 않는다. 항목마다 첫 공개 여부, 같은 버전 여부(`sameVersion`, S15P31A406-423)와 데이터 변경 건수(`newDataSourceCount`)를 담는다. |
| APR-02 | 승인 요청 상세 | GET | `/api/v1/approvals/{publishRequestId}` | 승인자 | 필수 | 변경 내역과 요청된 데이터 소스(권한·신규 여부), 공개 범위를 조회한다. 승인하면 이 공개 범위가 운영 주소에 적용된다. 공개 요청 때 다시 돌린 Trivy 결과(`trivyResult`)와 기획서 보안 검사 결과(`ragResult`), 지금 승인할 수 없는 까닭(`approvalBlock`)을 함께 준다(ADR 0047). AI 코드 검수 결과는 아직 없다. |
| APR-03 | 배포 승인 | POST | `/api/v1/approvals/{publishRequestId}/approve` | 승인자 | 필수 | 앱 전용 DB를 쓰는 앱은 202와 `PROMOTING`으로 답하고 공개 DB 복제·마이그레이션·재시작·주소 전환을 비동기로 한다. 끝나면 `APPROVED`, 실패하면 `PROMOTION_FAILED`([앱 DB 공개 승인 비동기 전환](#앱-db-공개-승인-비동기-전환-s15p31a406-347)). 그 밖의 앱도 202와 `PROMOTING`으로 답하고, 데이터 권한을 주고 심사한 release에 데이터 설정을 적어 그 pod가 공개 계정으로 다시 뜨기를 기다린 뒤 심사한 개발 pod를 운영 pod로 승격하는 일(공개 주소 라우팅 변경, 앱을 `OPERATING`으로, 이전 운영 pod 삭제)을 비동기로 한다. 끝나면 `APPROVED`, 새 pod가 뜨지 못하면 `PROMOTION_FAILED`, 그 밖에 반영하지 못하면 승인 대기(`PENDING`)로 되돌린다([공개 승인 비동기 반영](#공개-승인-비동기-반영), S15P31A406-564). 공개된 버전과 같은 버전의 요청은 승격하지 않고 공개 범위·데이터 권한만 바꾸며, 앱 DB를 쓰는 앱도 공개 DB를 그대로 쓴다([같은 버전 공개 요청](#같은-버전-공개-요청-s15p31a406-423)). 다시 빌드·배포하지 않는다([ADR 0011](adr/0011-promote-dev-pod-on-approval.md)). 라우팅 변경은 배포 정의 저장소 커밋이다. 지금 개발 주소의 release가 심사한 이미지가 아니면 ERR-DEP-09(409)다([ADR 0014](adr/0014-gitops-deploy-repo-argocd.md)). 보안 검사 결과(Trivy, RAG가 켜져 있으면 RAG)가 나오기 전이거나 Trivy가 `ERROR`면 ERR-APR-03(409), Trivy가 실패 기준에 해당(`FAIL`)하면 ERR-APR-05(409)다(RAG `FAIL`은 승인할 수 있음, ADR 0047 결정 4, S15P31A406-522). 앱 행을 잠그고, 운영 관리 정리 작업이 진행 중이거나 보관된(`ARCHIVED`) 앱이면 ERR-SVC-01(409)이다(보완 요청은 받음). 중단된(`STOPPED`) 앱도 승인하며, 승인과 함께 새 버전으로 다시 운영한다(앱 `OPERATING`, 공개 주소를 심사한 release로, 사용 기한을 지금 + 30일로 새로 잡고 중단 때 회수한 데이터 권한을 다시 부여, S15P31A406-399). 요청된 데이터 소스를 전부 승인하고 앱의 데이터 소스를 그와 같게 맞춘다. 승인된 데이터 소스에 서비스 전용 읽기 전용 계정을 발급한다(S15P31A406-116). Athena 테이블·오브젝트 스토리지는 공개 pod의 Pod Identity 세션 정책으로 주고 공개 release에 `dataLake`를 적으며, 세션 정책이 상한을 넘으면 ERR-DS-05(409)로 승인하지 않는다([ADR 0043](adr/0043-athena-s3-pod-identity-session-policy.md)). 전환하지 않는 승인인데 공개할 release(새 버전은 개발 주소, 같은 버전은 공개 주소의 release)가 테스트 DB(`database.env: dev`)를 쓰면 배포 정의를 바꾸지 않고 ERR-ADB-14(409)다(요청에 「앱 전용 DB」가 빠짐, S15P31A406-511). APR-04는 판정과, APR-03은 반영을 마친 승인과 같은 트랜잭션에서 요청자와 앱 담당자(같은 사람이면 한 명, 판정한 승인자 본인과 활동 중이 아닌 회원은 뺌)에게 플랫폼 알림을 남긴다. 제목은 `「{앱}」 공개 승인`·`「{앱}」 보완 요청`, 내용은 결과 안내와 심사 의견 앞 200자, 링크는 포털 앱 상세 `/apps/{projectId}`다(S15P31A406-274). 판정이 커밋된 뒤 같은 제목·내용과 포털 절대 주소 링크를 받는 사람에게 Outlook 메일로도 보낸다(Teams에는 올리지 않음, S15P31A406-444). 발송 실패는 로그만 남기고 판정 결과에 영향이 없다(S15P31A406-275, [알림 절](#알림--거버넌스-rag)). body: reason |
| APR-04 | 보완 요청 | POST | `/api/v1/approvals/{publishRequestId}/request-changes` | 승인자 | 필수 | 사유를 기록해 보완을 요청한다. 현업자는 구현 단계부터 다시 진행한다. 보안 검사 결과와 관계없이 받는다. 결과 알림은 APR-03과 같다. body: reason |
| APR-06 | 보안 검사 다시 하기 | POST | `/api/v1/approvals/{publishRequestId}/security-scan` | 승인자 | 필수 | 심사 중인 요청의 빠진 보안 검사 결과를 다시 받는다(ADR 0047 결정 2, S15P31A406-76). Trivy 결과가 없거나(검사 중) `ERROR`면 결과를 비우고 Job을 새 `SCAN_ID`로 다시 실행하고, RAG가 켜졌는데 RAG 결과가 없으면 기획서도 다시 판정한다(최대 60초). 202 `{ "data": { "publishRequestId", "trivyResult", "ragResult" } }`. 다시 받을 결과가 없으면 ERR-APR-04(409), 끝난 요청이면 ERR-APR-01(409), 판정하지 못하면 DEP-02와 같은 오류(ERR-RAG-04·06 등). [공개 요청 Trivy 검사](#공개-요청-trivy-검사-hook-05-apr-06-s15p31a406-76) |
| ~~APR-05~~ | ~~반려~~ | ~~POST~~ | ~~`/api/v1/approvals/{publishRequestId}/reject`~~ | 승인자 | - | 삭제(2026-10-27 사용자 결정, S15P31A406-289). 공개 심사 결과는 승인(APR-03)·보완 요청(APR-04) 두 가지이고, 이 경로는 ERR-COMMON-04(404)다. 지난 반려 기록(`REJECTED`)은 조회 API에 그대로 나온다. |

### 운영 관리

- 운영 관리 화면과 `/api/v1/admin/**` API는 관리자 전용입니다(S15P31A406-262). 운영 관리 백엔드의 보안 설정이 `/api/v1/admin/**`을 토큰 역할 `ADMIN`에게만 열어 다른 역할은 403 `ERR-COMMON-03`, 토큰이 없으면 401 `ERR-COMMON-02`로 막고, 서비스가 DB의 현재 역할을 한 번 더 확인합니다(공개키가 없는 로컬 모드는 DB 역할만 확인). 현업자도 MCP(`get_service_health`)·메일 연장 링크·알림으로 부르는 `/api/v1/services/**`, `/api/v1/notifications/**`와 `/internal/**`은 보안 설정에서 막지 않고 각 서비스가 아래 접근 권한 칸대로 확인합니다.
- 운영 관리 API의 기준은 [운영 관리 API 명세서](../../../ops/운영관리_API명세서_v0.7.md)입니다.

| ID | 이름 | Method | URL | 접근 권한 | 중요도 | MCP Tool | 설명 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| OPS-01 | 전체 서비스 목록 | GET | `/api/v1/admin/services?status={}&ownerId={}&page={}&size={}` | 관리자 | 선택 | | 전체 서비스를 상태·담당 현업자별로 조회한다. |
| OPS-02 | 서비스 상태 조회 | GET | `/api/v1/services/{projectId}/health` | 소유자, 관리자 | 필수 | `get_service_health` | 헬스체크 결과와 정상/장애 상태를 조회한다. 30초 간격, 3회 연속 실패 시 장애. |
| OPS-03 | 서비스 리소스 조회 | GET | `/api/v1/services/{projectId}/metrics?range={}` | 소유자, 관리자 | 필수 | | CPU·메모리 사용량 시계열을 조회한다. |
| OPS-04 | 서비스 오류 조회 | GET | `/api/v1/services/{projectId}/errors?range={}` | 소유자, 관리자 | 필수 | | 오류 발생 건수와 최근 오류 로그를 조회한다. AI 도구용 MCP는 배포 플랫폼의 LOG-01(`get_app_logs`)이 대신한다([ADR 0036](adr/0036-app-logs-via-ops-internal-api.md)). |
| OPS-05 | 서비스 활용도 조회 | GET | `/api/v1/services/{projectId}/usage?range={}` | 소유자, 관리자 | 선택 | | 접속 수, 사용자 수, 마지막 접속일을 조회한다. |
| OPS-06 | 서비스 중지 | POST | `/api/v1/services/{projectId}/stop` | 관리자 | 선택 | | 서비스를 중지하고 운영 데이터 읽기 전용 계정을 회수한다. 백업은 폐기 직전에 한다([ADR 0033](adr/0033-two-stage-inactive-cleanup.md)). |
| OPS-07 | 서비스 재시작 | POST | `/api/v1/services/{projectId}/restart` | 관리자 | 선택 | | 중지된 서비스를 재시작한다. |
| OPS-08 | 서비스 리소스 한도 변경 | PATCH | `/api/v1/admin/services/{projectId}/resources` | 관리자 | 선택 | | CPU·메모리 요청/상한과 복제 수를 변경한다. 기본값 CPU 0.25/0.5 core, 메모리 256/512MiB, 복제 1. |
| OPS-14 | 지금 개발 규칙 | GET | `/api/v1/admin/rules` | 관리자 | 선택 | | master CI가 S3 `rules/`에 올린 지금 규칙의 목록·원문과 올린 커밋·시각을 조회한다(배포 확인용, ADR 0040). 규칙은 플랫폼 Git 저장소에서 고치며 운영 관리는 쓰지 않는다. 아직 올리지 않았으면 `uploaded: false`. |
| OPS-20 | 재시작 전 점검 조회 | GET | `/api/v1/admin/services/{projectId}/restart-check` | 관리자 | 선택 | | 재시작하면 띄울 수 없는 환경과 이유·할 일(`{ ready, blockers: [{ env, reason, action }] }`, 배포 플랫폼 INT-07). 서비스 상세가 복구 버튼을 켜고 끈다. 관리자가 중단한 앱은 담당자가 고쳐 확인용 배포를 성공시켜야 `ready`다(S15P31A406-399). |
| OPS-21 | 실패한 release 정리 | POST | `/api/v1/admin/services/{projectId}/dev-release/revert` | 관리자 | 선택 | | 확인용 주소가 실패한 확인용 배포를 가리키면 배포 정의를 마지막으로 정상 기동한 release로 되돌린다(배포 플랫폼 INT-13). 거절하면 409 ERR-SVC-04(`fields`에 배포 플랫폼 오류 코드와 이유)(S15P31A406-399). |
| AUDIT-01 | 감사 로그 조회 | GET | `/api/v1/admin/audit-logs?action={}&actorId={}&from={}&to={}&page={}&size={}` | 관리자 | 선택 | | 승인·보완 요청, 공개 배포, 롤백, 중지·폐기, 비밀정보 변경 기록을 조회한다. 1년 보관, 수정·삭제 불가. |

### 비활성 서비스 정리

| ID | 이름 | Method | URL | 접근 권한 | 중요도 | 설명 |
| --- | --- | --- | --- | --- | --- | --- |
| LC-01 | 비활성 서비스 목록 | GET | `/api/v1/admin/services/inactive?page={}&size={}` | 관리자 | 선택 | 비활성 서비스 목록과 알림 발송일, 응답 기한(7일)을 조회한다. |
| LC-02 | 사용 기간 연장 | POST | `/api/v1/services/{projectId}/extend` | 소유자 | 선택 | 비활성 알림을 받은 서비스의 사용 기간을 90일 연장한다. 알림의 연장 링크에서 호출한다. |
| LC-03 | 서비스 생명주기 전환 | POST | `/api/v1/admin/services/{projectId}/lifecycle` | 관리자 | 선택 | **두지 않음**([ADR 0033](adr/0033-two-stage-inactive-cleanup.md)). 중지는 OPS-06, 폐기는 정리 배치만 한다. |
| LC-04 | 비활성 서비스 복구 | POST | `/api/v1/admin/services/{projectId}/restore` | 관리자 | 선택 | 비활성(`DISPOSED`) 서비스를 백업 삭제일 전날까지 마지막 비활성화 백업으로 복구해 중단(`STOPPED`)으로 돌린다(202, 비동기 작업 `RESTORE`). 다시 쓰려면 OPS-07로 재시작한다. 정리 배치가 비활성화한 앱이 아니거나 백업 삭제일이 됐거나 진행 중 작업이 있으면 ERR-SVC-01(409). 중단된 서비스는 OPS-07 재시작으로 복구한다([ADR 0033](adr/0033-two-stage-inactive-cleanup.md) 갱신, S15P31A406-373). |

### 문의

#### 문의 게시판 구현 계약 (S15P31A406-434)

AI로 해결하기 어려운 오류 · 정책 질문을 관리자에게 전달하는 배포 포털 게시판입니다. 화면은 [INQ-01~03](../01-project/screens.md#inq-01-문의-목록), 기능은 [기능 명세 「문의」](../01-project/feature-spec.md#문의)에 있습니다.

- **저장**: 문의 한 건은 `inquiry`, 답과 분류 · 상태 변경 기록은 `inquiry_reply`에 둡니다([db-changes 0021](db-changes/0021-2026-11-03-inquiry.md)). 작성자는 종료 전까지 글을 고칠 수 있고(INQ-07, S15P31A406-490), 고친 사실은 변경 기록으로 남기되 이전 내용은 보관하지 않습니다. 지우기 API는 두지 않습니다.
- **첨부(S15P31A406-491)**: 글과 답에 스크린샷 · 파일을 붙입니다. 메타데이터는 `inquiry_attachment`([db-changes 0024](db-changes/0024-2026-11-04-inquiry-attachment.md)), 파일은 비공개 가이드 버킷 `inquiries/{inquiryId}/{UUID}`에 둡니다(썸네일과 같은 버킷 · 권한, 키에 파일 이름을 넣지 않음). 올리기 · 내려받기 모두 배포 플랫폼 백엔드를 거칩니다.
  - 형식: PNG · JPEG · GIF · WebP 이미지, PDF, TXT만 받습니다. 파일 앞부분(시그니처)으로 서버가 형식을 정하고, 확장자가 맞지 않거나 다른 형식이면 ERR-INQ-07(415)입니다. TXT는 앞부분에 NUL 바이트가 없어야 합니다.
  - 용량: 글 하나, 답 하나마다 빼지 않은 첨부의 합계가 100MB(104,857,600바이트) 이하여야 하고, 넘으면 ERR-INQ-06(413)입니다. 요청 하나가 100MB를 넘으면 받는 단계에서 같은 오류입니다. 빈 파일은 ERR-COMMON-01입니다.
  - 권한: 올리기 · 빼기는 그 글(작성자) · 답(쓴 사람)의 작성자만, 문의가 종료되기 전까지 합니다. 변경 기록(`system`)에는 붙이지 않습니다. 내려받기는 그 문의를 볼 수 있는 사람(위 「열람」)입니다.
  - 빼기는 `removed_at`만 기록하고 S3 파일은 남깁니다(Terraform에 `inquiries/*` 삭제 권한이 없음). 뺀 첨부는 응답과 내려받기에서 빠집니다.
  - 버킷 설정(`RULES_BUCKET`)이 없거나 S3가 실패하면 ERR-COMMON-07입니다. 첨부는 포털에서만 다루므로 INQ-08~10은 `@McpExcluded`입니다. 알림은 보내지 않습니다.
- **문의 번호 · 링크**: `inquiryId`가 문의 번호이고 화면은 「문의 #123」으로 씁니다. 상세 응답의 `portalUrl`은 포털 상세 주소(`MCP_PORTAL_URL` + `/inquiries/{inquiryId}`)입니다.
- **분류**: `inquiryType` 하나만 받고 `category`는 응답에만 둡니다. 보안(`SECURITY`): `SECURITY_INCIDENT` · `SECURITY_POLICY` / 배포 플랫폼(`PLATFORM`): `LOGIN_ACCESS` · `APP_SETUP` · `DEVELOP_CHECK` · `DEV_DEPLOY` · `PUBLISH_REVIEW` · `APP_RUNTIME` · `PLATFORM_POLICY` / 데이터(`DATA`): `DATA_CONNECTION` · `DATA_PROVISION` · `DATA_POLICY` / 기타 · 분류 어려움(`OTHER`): `OTHER` · `TRIAGE_NEEDED`.
- **열람**: 로그인한 사용자는 모두 문의 목록 · 상세를 봅니다. 단, `SECURITY_INCIDENT`(보안 사고 · 접근 통제 이상) 문의는 작성자와 관리자(`ADMIN`)만 보고, 다른 사용자에게는 목록에서 빼고 상세는 없는 문의처럼 ERR-INQ-01(404)입니다. 관리자가 유형을 바꾸면 바뀐 유형으로 판단합니다.
- **쓰기 권한**: 답 달기(INQ-04)는 작성자와 관리자, 닫기(INQ-05) · 고치기(INQ-07)는 작성자, 처리(INQ-06)는 관리자만 합니다. 그 밖의 사람이 부르면 ERR-COMMON-03(403)입니다. 승인자는 현업자와 같습니다.
- **입력**: `title` 1~100자, `content` 1~4000자(앞뒤 공백 제외), `errorCode` 50자 이하, `errorMessage` 300자 이하 한 줄(줄바꿈이 있으면 ERR-COMMON-01). `projectId`는 내가 담당한 앱만 고를 수 있고(관리자는 모든 앱) 아니면 ERR-INQ-04, 없거나 폐기된 앱이면 ERR-PROJ-01입니다.
- **접수 경로**: MCP 도구로 부르면 `source`가 `MCP`, 포털에서 부르면 `PORTAL`입니다.
- **중복 접수**: 같은 작성자에게 종료되지 않은(`CLOSED`가 아닌) 문의 중 `inquiryType` · `projectId` · `title`(앞뒤 공백 제외)이 같은 것이 있으면 새로 만들지 않고 그 문의를 `200 OK`와 `duplicated: true`로 돌려줍니다. 새로 만들면 `201 Created`, `duplicated: false`입니다. MCP 재시도로 같은 요청이 두 번 와도 한 건만 생깁니다. 고치기(INQ-07)로 내 다른 열린 문의와 같아지면 저장하지 않고 ERR-INQ-05(409)이며, `error.fields`의 `title` 사유에 그 문의 번호를 적습니다.
- **상태**: `RECEIVED`(접수) → `IN_PROGRESS`(처리 중) → `NEED_INFO`(추가 정보 요청) · `ANSWERED`(답변 완료) → `CLOSED`(종료).

  | 누가 | 동작 | 상태 |
  | --- | --- | --- |
  | 관리자 | 상태 없이 답만 달기(INQ-04 · 06) | `RECEIVED`면 `IN_PROGRESS`, 나머지는 그대로 |
  | 관리자 | `NEED_INFO` · `ANSWERED`로 바꾸기(INQ-06) | 같은 요청에 `reply`가 있어야 함(ERR-INQ-03) |
  | 관리자 | `IN_PROGRESS` · `CLOSED`로 바꾸기(INQ-06) | 답 없이도 됨 |
  | 작성자 | 답 달기(INQ-04) | `NEED_INFO` · `ANSWERED`면 `IN_PROGRESS` |
  | 작성자 | 닫기(INQ-05) | `CLOSED` |
  | 작성자 | 고치기(INQ-07) | 그대로 |

  `CLOSED`가 되면 `closedAt`을 기록하고 다시 열 수 없습니다. 종료된 문의에 답 · 상태 · 분류를 바꾸거나 글을 고치면 ERR-INQ-02입니다. 자동 종료는 없습니다.
- **변경 기록**: 관리자가 문의 유형이나 상태를 바꾸면 `inquiry_reply`에 `system: true` 기록(「문의 유형을 확인용 배포에서 공개 요청 · 심사로 바꿨습니다」, 「상태를 답변 완료로 바꿨습니다」)을 그 관리자 이름으로 남깁니다. 작성자가 글을 고치면(INQ-07) 「작성자가 글을 고쳤습니다.」 기록을 작성자 이름으로 남기고, 상세의 `editedAt`이 마지막으로 고친 시각입니다(고친 적이 없으면 `null`).
- **알림**: 플랫폼 알림(`notification`)을 같은 트랜잭션에 남기고, 외부 채널은 커밋 뒤 보냅니다(아래 외부 채널 알림 규칙).

  | 일 | 받는 사람 | 채널 |
  | --- | --- | --- |
  | 새 문의(INQ-01, 중복은 제외) | 활성 관리자 모두 | 플랫폼 알림 + Teams |
  | 관리자 답 · 상태 변경(INQ-04 · 06) | 작성자 | 플랫폼 알림 + Outlook |
  | 작성자 답(INQ-04) | 활성 관리자 모두 | 플랫폼 알림 |
  | 작성자 글 고치기(INQ-07) | 활성 관리자 모두 | 플랫폼 알림 |

  알림 제목은 「[문의 #123] {제목}」, 링크는 포털 `/inquiries/{inquiryId}`입니다. 분류만 바꾸거나 작성자가 닫으면 알리지 않습니다.
- **항목**: 목록(INQ-02)은 `{ "inquiryId", "category", "inquiryType", "title", "status", "source", "project": { "projectId", "name" }, "author": { "memberId", "name", "employeeNo", "department" }, "replyCount", "lastRepliedAt", "createdAt", "updatedAt" }`이고 관련 앱이 없으면 `project`가 `null`, 사번 · 부서가 없으면 그 값이 `null`입니다(S15P31A406-490). 상세(INQ-01 · 03 · 04 · 06 · 07)는 여기에 `"content"`, `"errorCode"`, `"errorMessage"`, `"closedAt"`, `"editedAt"`, `"portalUrl"`, `"attachments"`, `"replies": [{ "replyId", "author": { "memberId", "name", "employeeNo", "department", "admin" }, "content", "system", "createdAt", "attachments" }]`을 더하고(첨부는 `[{ "attachmentId", "fileName", "contentType", "sizeBytes", "createdAt" }]`, 올린 순서, S15P31A406-491), INQ-01은 `"duplicated"`를 더합니다. 목록은 최근 변경순(`updatedAt` 내림차순)이고 페이징은 공통 규칙(`page` 1부터, `size` 기본 10 · 최대 100)입니다.
- **MCP**: 현업자가 부르고 되돌릴 수 있는 INQ-01~04 · 07만 MCP 도구로 엽니다(고치기는 사용자 확인 뒤). 닫기(INQ-05)는 되돌릴 수 없어 포털에서만, 처리(INQ-06)는 관리자 전용이라 `@McpExcluded`입니다. AI 도구의 접수 절차(초안 확인 · 동의, 대화 전체 · 비밀값 · 회사 데이터 · 로그 원문 금지)는 플러그인 쪽에서 정합니다.

| ID | 이름 | Method | URL | 접근 권한 | 중요도 | MCP Tool | 설명 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| INQ-01 | 문의 접수 | POST | `/api/v1/inquiries` | 로그인 | 선택 | `create_inquiry` | body: `{ "inquiryType", "title", "content", "projectId"?, "errorCode"?, "errorMessage"? }`. 새 문의는 201, 같은 문의가 있으면 그 문의를 200 · `duplicated: true`로 돌려준다. 새 문의는 관리자에게 알린다. |
| INQ-02 | 문의 목록 | GET | `/api/v1/inquiries?mine={}&status={}&category={}&inquiryType={}&keyword={}&page={}&size={}` | 로그인 | 선택 | `list_inquiries` | 문의를 최근 변경순으로 조회한다. `mine=true`면 내가 올린 문의만, `keyword`는 제목 · 작성자 이름에서 찾는다. 남이 쓴 보안 사고 문의는 빠진다. |
| INQ-03 | 문의 상세 | GET | `/api/v1/inquiries/{inquiryId}` | 로그인 | 선택 | `get_inquiry` | 본문 · 오류 정보 · 답 목록(변경 기록 포함)을 조회한다. 남이 쓴 보안 사고 문의는 ERR-INQ-01. |
| INQ-04 | 답 달기 | POST | `/api/v1/inquiries/{inquiryId}/replies` | 작성자 · 관리자 | 선택 | `add_inquiry_reply` | body: `{ "content" }`(1~4000자). 상태는 위 표대로 바뀌고, 답 쪽 상대에게 알린다. 종료된 문의면 ERR-INQ-02. |
| INQ-05 | 문의 닫기 | POST | `/api/v1/inquiries/{inquiryId}/close` | 작성자 | 선택 | | 내 문의를 종료한다. 이미 종료됐으면 ERR-INQ-02. |
| INQ-06 | 문의 처리 | PATCH | `/api/v1/admin/inquiries/{inquiryId}` | 관리자 | 선택 | | body: `{ "status"?, "inquiryType"?, "reply"? }`(하나 이상). 상태 · 문의 유형 변경과 답을 한 번에 남기고 상세를 돌려준다. |
| INQ-07 | 문의 고치기 | PATCH | `/api/v1/inquiries/{inquiryId}` | 작성자 | 선택 | `update_inquiry` | body는 INQ-01과 같고 보낸 값으로 모두 바꾼다(선택 항목을 빼면 비움). 입력 검증 · 관련 앱 규칙도 INQ-01과 같다. 상태는 그대로이고, 변경 기록을 남기며 관리자에게 알린다. 종료된 문의면 ERR-INQ-02, 내 다른 열린 문의와 같아지면 ERR-INQ-05. |
| INQ-08 | 첨부 올리기 | POST | `/api/v1/inquiries/{inquiryId}/attachments?replyId={}` | 글 · 답 작성자 | 선택 | | `multipart/form-data`의 `file` 하나. `replyId`가 없으면 글, 있으면 그 답에 붙인다. 201과 `{ "attachmentId", "fileName", "contentType", "sizeBytes", "createdAt" }`. 종료된 문의면 ERR-INQ-02, 없는 답이나 변경 기록이면 ERR-INQ-08, 형식은 ERR-INQ-07, 합계 100MB 초과는 ERR-INQ-06. |
| INQ-09 | 첨부 내려받기 | GET | `/api/v1/inquiries/{inquiryId}/attachments/{attachmentId}` | 로그인 | 선택 | | 파일 본문. `Content-Type`은 서버가 정한 형식, `Content-Disposition: attachment`(UTF-8 파일 이름), `X-Content-Type-Options: nosniff`. 볼 수 없는 문의는 ERR-INQ-01, 없거나 뺀 첨부는 ERR-INQ-08. |
| INQ-10 | 첨부 빼기 | DELETE | `/api/v1/inquiries/{inquiryId}/attachments/{attachmentId}` | 올린 사람 | 선택 | | 204. S3 파일은 남긴다. 종료된 문의면 ERR-INQ-02, 남이 올린 첨부면 ERR-COMMON-03. |

### 알림 · 거버넌스 RAG

| ID | 이름 | Method | URL | 접근 권한 | 중요도 | MCP Tool | 설명 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| NOTI-01 | 알림 목록 | GET | `/api/v1/notifications?unreadOnly={}&page={}&size={}` | 로그인 | 선택 | | 내 알림(배포 요청·승인·완료·실패, 공개 심사 결과, 비활성 알림)을 조회한다. 공개 심사 결과 알림은 배포 플랫폼이 같은 `notification` 테이블에 남긴다(APR-03·04). NOTI-01~03은 운영 관리 백엔드가 응답하고, 포털 주소의 같은 경로도 Gateway(로컬은 개발 서버 프록시)가 운영 관리 백엔드로 보낸다(S15P31A406-266). |
| NOTI-02 | 알림 읽음 처리 | PATCH | `/api/v1/notifications/{notificationId}/read` | 로그인 | 선택 | | 알림 하나를 읽음 처리한다. |
| NOTI-03 | 알림 전체 읽음 | PATCH | `/api/v1/notifications/read-all` | 로그인 | 선택 | | 모든 알림을 읽음 처리한다. |
| NOTI-05 | 관리자 알림 발송 | POST | `/api/v1/admin/notifications` | 관리자 | 선택 | | 운영 관리 「알림 보내기」. body: `{ "target": "ALL"\|"MEMBERS", "memberIds", "channels": ["PLATFORM","TEAMS","OUTLOOK"], "title", "content", "url"? }`. 고른 회원(최대 100명) 또는 퇴사자를 뺀 전체 회원에게 플랫폼 알림을 남기고 Teams(운영 채널 한 번) · Outlook(받는 사람마다)은 커밋 뒤 비동기로 보낸다. 응답은 받는 사람 수와 채널별 `status`(`SENT`·`QUEUED`·`FAILED`·`DISABLED`)·`sentCount`·`failedCount`. 없는 회원·퇴사자는 ERR-COMMON-01. 운영 관리 백엔드가 응답한다(운영 관리 API 명세서 NOTI-05, S15P31A406-497). |
| RAG-01 | 정책 문서 검색 | POST | `/api/v1/admin/rag/search` | 관리자 | 선택 | | 질의를 임베딩해 정책 문서 조각을 유사도 순으로 돌려준다. 임계값 아래 결과도 `aboveThreshold: false`로 함께 돌려주므로 임계값을 정하고 검색 품질을 평가할 때 쓴다. MCP 제외(평가·디버그용, [ADR 0044](adr/0044-governance-rag-plan-review-local-embedding.md)). 현업자 질의응답에서 바꿨다. body: query, limit(1~20, 기본 5) |
| RAG-02 | RAG 문서 목록 | GET | `/api/v1/rag/documents?page={}&size={}` | 관리자 | 선택 | | 등록된 정책·가이드 문서와 임베딩 상태를 조회한다. |
| RAG-03 | RAG 문서 등록 | POST | `/api/v1/rag/documents` | 관리자 | 선택 | | 문서를 업로드(multipart)해 수집·임베딩을 시작한다. |
| RAG-04 | RAG 문서 삭제 | DELETE | `/api/v1/rag/documents/{documentId}` | 관리자 | 선택 | | 문서와 임베딩을 삭제한다. |

RAG-02~04(관리자 문서 등록·목록·삭제)는 아직 구현하지 않았습니다. 1차 정책 문서는 배포 백엔드에 들어 있는 `governance/*.md`이고, 기동할 때 DB에 맞춥니다([ADR 0044](adr/0044-governance-rag-plan-review-local-embedding.md)).

#### 공개 요청 보안 검사 (DEP-02, S15P31A406-489)

공개 요청(DEP-02)을 저장하기 전에 플랫폼이 직접 검사합니다. 별도 API·MCP 도구는 없고, AI 도구와 포털은 `request_release_deploy`(DEP-02)만 부릅니다([ADR 0044](adr/0044-governance-rag-plan-review-local-embedding.md)). 결과는 공개 요청을 막지 않고 공개 요청에 남겨 승인자가 판단합니다([ADR 0047](adr/0047-app-build-lint-trivy-and-publish-review-results.md) 결정 3, S15P31A406-76).

- **입력**: 공개할 이미지(`imageName`)를 빌드한 커밋을 배포 기록(DEP-15와 같은 방법)으로 찾아 그 커밋의 `PLAN.md`를 GitLab에서 읽습니다. 커밋을 찾지 못하면 ERR-DEP-11, `PLAN.md`가 없으면 ERR-RAG-04, UTF-8 64KB를 넘으면 ERR-COMMON-01(`fields`: `PLAN.md`)입니다. 템플릿 종류는 앱 타입으로 정합니다(`STATIC_WEBSITE` → `frontend`, 나머지 → `fullstack`).
- **흐름**: 추출(LLM) → 검색(플랫폼, pgvector) → 판정(LLM) → 검증(플랫폼). 판정은 `PASS`·`FAIL` 두 가지이고, `FAIL`인 기능이 하나라도 있으면 전체가 `FAIL`입니다.
- **플랫폼 검증**: 관심사가 없거나 정책 조각을 찾지 못한 기능은 `PASS`입니다. 넘기지 않은 조각을 인용하면 버리고, 유효한 인용이 없거나 플랫폼이 처리하는 항목(로그인·비밀번호·세션)만 인용한 `FAIL`은 `PASS`로 낮춥니다. 판정에서 빠진 기능도 `PASS`입니다. 공개 요청을 막는 판정은 정책 문서 조각을 근거로 든 `FAIL`뿐입니다.
- **결과 저장**: `PASS`·`FAIL` 모두 공개 요청을 저장하고 결과를 `publish_request.rag_result`(`status`, `checkedAt`, `commitSha`, `features`: 기능마다 `name`·`verdict`·`description`·`suggestion`·`citations`)에 남깁니다. 근거는 `문서 제목 - 섹션 (출처)`입니다.
- **`FAIL`일 때**: 거절하지 않습니다(예전 ERR-RAG-05는 더 이상 쓰지 않음). DEP-02 응답의 `ragResult.failedFeatures`로 요청자에게 「승인자가 함께 볼 항목」을 알리고, 승인자는 승인 상세(APR-02)에서 근거와 함께 보고 승인하거나 보완 요청합니다. 법률 검토나 동의서가 필요하면 보완 요청으로 돌려보내고, 요청자는 문의 게시판으로 절차를 진행한 뒤 같은 버전으로 다시 공개 요청합니다.
- **판정하지 못할 때**: 판정 LLM이 연결되지 않았거나 실패·시간 초과(60초)면 공개 요청을 저장하지 않고 503 ERR-RAG-06으로 응답합니다. 검사 없이 심사로 넘기지 않으므로 저장된 `rag_result`는 늘 `PASS`나 `FAIL`입니다. RAG의 잘못으로 `FAIL`이 나왔다면 시스템을 고친 뒤 요청자가 요청을 취소(DEP-05)하고 다시 요청해 새 판정을 받습니다.
- **저장하지 않는 것**: 플랫폼은 `PLAN.md` 원문을 저장하지 않습니다. 원문은 사용자 저장소의 커밋(`commitSha`)에 있습니다.
- **승인 조건**: RAG가 켜져 있으면 `rag_result`가 있는 요청만 승인합니다(ERR-APR-03). RAG를 켜기 전이나 이 기능 전의 심사 중 요청은 승인자가 「보안 검사 다시 하기」(APR-06)로 기획서를 판정해 결과를 남긴 뒤 승인합니다. RAG가 꺼진 환경(로컬 등)에서는 승인 조건에서 뺍니다.
- **검사하지 않는 요청**: 남의 앱, 확인용 버전이 아닌 이미지, 이미 심사 중인 앱의 요청은 검사하지 않고 공개 요청 검증이 원래 오류(403, ERR-DEP-09, ERR-DEP-03)로 거절합니다. RAG가 꺼져 있으면(`RAG_ENABLED`, 기본 꺼짐) 검사하지 않습니다.
- **트랜잭션**: 검사는 공개 요청 트랜잭션(앱 행 잠금) 밖에서 합니다. 검사 뒤 확인용 배포를 다시 했으면 공개 요청 검증이 ERR-DEP-09로 거절하므로, 검사한 버전과 심사받는 버전은 같습니다. 검사한 뒤 심사 중인 요청이 취소되는 등으로 RAG가 켜졌는데 결과 없이 저장될 상황이면 ERR-RAG-06으로 거절합니다.

#### 공개 요청 Trivy 검사 (HOOK-05, APR-06, S15P31A406-76)

확인용 배포 뒤 새로 알려진 취약점을 승인자가 보도록, 공개 요청을 저장한 뒤 Trivy를 다시 돌려 결과를 공개 요청에 남깁니다([ADR 0047](adr/0047-app-build-lint-trivy-and-publish-review-results.md) 결정 2·4·5). 결과는 공개 요청을 막지 않고, 승인은 결과가 나온 뒤에만 받습니다.

- **실행**: DEP-02가 요청을 커밋한 뒤 Jenkins `gscode-security-scan` Job(`JENKINS_SECURITY_SCAN_JOB`)을 `buildWithParameters`로 실행합니다. 파라미터는 `PUBLISH_REQUEST_ID`, `PROJECT_ID`, `SCAN_ID`(이 실행의 UUID, 소문자 16진수 32자리), `IMAGE_NAME`(공개할 산출물 `publish_request.image_name`), `APP_KIND`(`container`·`static`), `REPO_URL`, `GIT_REF`(공개할 산출물을 빌드한 커밋: RAG 결과의 `commitSha`, 없으면 배포 기록)입니다. 검사 방법과 기준은 `infra/jenkins`가 정합니다.
- **검사 중**: `publish_request.trivy_result`가 비어 있으면(`NULL`) 검사 중입니다. RUNNING 같은 상태를 저장하지 않고 시간 제한도 두지 않습니다. 결과가 오지 않으면 검사 중으로 남고, 승인자가 다시 검사합니다.
- **실행 실패**: Job을 실행하지 못하면(Jenkins 호출 실패, 저장소가 연결되지 않음, 공개할 버전을 빌드한 커밋을 찾지 못함) 요청은 그대로 두고 `{"status": "ERROR", "error": "보안 검사를 시작하지 못했습니다…"}`를 남깁니다.
- **결과(HOOK-05)**: `PUT /api/v1/webhooks/security-scans`, 본문 `{ "publishRequestId", "scanId", "result": { "status", "scannedAt", "trivyVersion", "dbUpdatedAt", "summary", "findings", "buildUrl", "error" } }`입니다. `status`는 `PASS`(취약점 없음)·`WARN`(경고만)·`FAIL`(실패 기준 `blocking`이 하나라도 있음)·`ERROR`(검사하지 못함, `error`에 이유)이고, `blocking`은 고칠 버전이 있는 CRITICAL·HIGH입니다. `findings`는 심각도 순 최대 200건, `summary`는 자르기 전 전체 건수입니다. 플랫폼은 `result`에 `scanId`를 더해 `trivy_result`가 비어 있을 때만 저장합니다(먼저 온 결과가 남음). `scanId`는 로그·추적에만 쓰고 거르지 않습니다. 공개 요청이 없거나 이미 결과가 있으면 바꾸지 않고 204입니다. 끝난 요청의 결과도 기록합니다(이력).
- **승인자 화면(APR-02)**: `trivyResult`로 결과 전체를, `approvalBlock`으로 승인할 수 없는 까닭(`TRIVY_RUNNING`·`TRIVY_ERROR`·`RAG_MISSING`·`TRIVY_FAIL`)을 봅니다. 승인(APR-03)은 결과가 `PASS`·`WARN`일 때만 받고(없거나 `ERROR`면 ERR-APR-03, `FAIL`이면 ERR-APR-05), 보완 요청(APR-04)은 언제나 받습니다.
- **다시 하기(APR-06)**: 결과가 없거나(검사 중) `ERROR`일 때 결과를 비우고 새 `SCAN_ID`로 Job을 다시 실행합니다. 검사 중에 다시 요청하면 Job이 하나 더 돌고 먼저 온 결과가 남습니다. 결과(`PASS`·`WARN`·`FAIL`)가 있으면 ERR-APR-04입니다. 같은 요청에서 RAG 결과가 빠졌으면 기획서도 다시 판정합니다.
- **이 기능 전의 요청**: 두 컬럼이 비어 있습니다. 심사 중인 요청은 검사 중으로 보이고, 승인자가 「보안 검사 다시 하기」로 결과를 받은 뒤 승인합니다. 끝난 요청은 그대로 둡니다.
- **MCP**: HOOK-05는 내부 연동, APR-06은 승인자 전용이라 다른 APR·HOOK API처럼 `@McpExcluded`입니다.

#### 확인용 배포·공개 요청 보안 검사 결과 (DEP-17·18)

현업자(앱 제작자)가 확인용 배포와 공개 심사에서 Jenkins가 돌린 Trivy 결과를 직접 보도록 조회 API를 둡니다([ADR 0047](adr/0047-app-build-lint-trivy-and-publish-review-results.md) 결정 1·2). 두 API는 같은 결과 모양(`result`, HOOK-05의 `result`와 같음)과 같은 상태 값(`state`)을 씁니다.

- **결과 모양**: `result`는 `{ "status", "scanId", "scannedAt", "trivyVersion", "dbUpdatedAt", "summary", "findings", "buildUrl", "error" }`입니다. 취약점 하나(`findings[]`)는 `{ "id", "severity", "target", "package", "installedVersion", "fixedVersion", "title", "description", "blocking" }`이고, 제목은 200자, 설명은 500자까지 남깁니다(설명은 S15P31A406-521부터, 그 전 결과는 `null`). `status`·`blocking`·`findings`(심각도 순 최대 200건)·`summary`(자르기 전 전체 건수)의 뜻은 [공개 요청 Trivy 검사](#공개-요청-trivy-검사-hook-05-apr-06-s15p31a406-76)와 같습니다. Jenkins 빌드 주소는 현업자에게 보여 주지 않으므로 `buildUrl`은 늘 `null`입니다. 확인용 배포에는 `scanId`가 없습니다(`null`).
- **상태(`state`)**: `RUNNING`(검사 중), `DONE`(`result` 있음. `result.status`가 `ERROR`면 검사하지 못함), `NOT_RUN`(검사하지 않음), `UNAVAILABLE`(보안 검사 단계는 실행됐지만 빌드 로그에서 결과를 찾지 못함, DEP-17만)입니다. `DONE`이 아니면 `result`는 `null`입니다.
- **DEP-17 확인용 배포**: 결과를 DB에 두지 않고 빌드 로그에서 읽습니다.
  - 앱 Job의 Security Scan 단계(`infra/jenkins/ci/security-scan.sh`)가 판정을 마친 뒤 결과를 `[gscode-trivy-result] ` 표시 뒤에 JSON 한 줄로 빌드 로그에 남깁니다. 검사하지 못하고 끝나면(취약점 DB를 받지 못함 등) 이유를 담은 `ERROR` 결과를 남깁니다. 실패 기준에 걸려 단계가 실패해도 결과 줄은 남깁니다.
  - 배포 플랫폼은 DEP-10과 같이 `consoleText`의 뒷부분 512KiB를 읽어 마지막 표시 줄을 씁니다. 줄이 잘렸거나 읽을 수 없으면 찾지 못한 것으로 봅니다.
  - 사용자 코드(빌드·테스트)가 같은 표시 줄을 찍을 수 있으므로, 빌드가 끝나기 전(`QUEUED`·`IN_PROGRESS`)에는 로그를 읽지 않고 `RUNNING`으로 답하고, 끝난 빌드도 결과 파일(`pipeline-result.json`)의 Security Scan 단계가 실행되지 않았으면(`NOT_RUN`, 이 단계가 생기기 전 빌드) 로그를 읽지 않고 `NOT_RUN`으로 답합니다. 보안 검사 단계는 마지막 단계라 그 결과 줄이 사용자 출력보다 뒤에 있습니다.
  - 담당 현업자와 관리자만 봅니다(그 밖은 ERR-COMMON-03). 형식이 틀리거나 Jenkins에 없는 배포 ID는 ERR-DEP-01입니다. 빌드 기록 보관 기간(90일)이 지나면 ERR-DEP-01입니다.
- **DEP-18 공개 요청**: HOOK-05가 DB에 남긴 결과를 그대로 읽습니다(Jenkins를 부르지 않음).
  - 결과가 있으면 `DONE`, 없으면 심사 중(`PENDING`)일 때 `RUNNING`, 끝난 요청이면 `NOT_RUN`(이 기능 전의 요청이거나 결과가 오기 전에 끝남)입니다. `requestStatus`는 공개 요청의 상태입니다.
  - 취약점 목록은 앱의 약점이므로 요청자, 앱 담당 현업자, 승인자, 관리자만 봅니다(그 밖은 ERR-COMMON-03). 없는 요청은 ERR-DEP-01입니다.
  - 현업자는 결과를 보기만 합니다. 다시 검사(APR-06)는 승인자가 합니다. `FAIL`이어도 공개 요청은 접수된 것이지만 승인받을 수 없습니다(승인자는 보완 요청만 할 수 있음, S15P31A406-522). 요청을 취소(DEP-05)하고 의존성을 올려 확인용 배포부터 다시 합니다.
- **MCP: 목록·세부로 나눔**(S15P31A406-521): DEP-17·18의 전체 결과(취약점 최대 200건)는 MCP 응답 상한(9,000바이트)을 넘어 ERR-MCP-03이 나므로 MCP로 열지 않고(`@McpExcluded`, 화면 전용), 같은 결과·권한·상태 값(`state`)을 두 단계로 나눈 조회 API를 MCP 도구(읽기 전용)로 엽니다. 결과와 판정은 바꾸지 않고 보여 주는 모양만 바꿉니다.
  - **목록**(DEP-19 `get_dev_security_scan`, DEP-21 `get_publish_security_scan`): `result`는 `{ "status", "scannedAt", "trivyVersion", "dbUpdatedAt", "summary", "error", "findingCount", "blockingCount", "page", "size", "hasNext", "items" }`입니다. `items[]`는 `{ "id", "package", "severity", "blocking", "fixedVersion" }`이고, 배포를 막는(`blocking`) 항목 → 심각도(CRITICAL→HIGH→MEDIUM→LOW→UNKNOWN) → 식별자 → 패키지 순입니다. `page`는 1부터, `size`는 1~20(기본 20)이며 범위 밖이면 ERR-COMMON-01입니다. `findingCount`·`blockingCount`는 결과에 담긴(최대 200건) 수이고, `summary`는 자르기 전 전체 건수입니다. 마지막 쪽을 넘으면 빈 목록입니다. 긴 이름 20건도 상한 안에 들지만, 넘으면 `items` 뒤를 빼고 `truncated`와 `size`를 줄이라는 `truncatedHint`를 붙입니다.
  - **세부**(DEP-20 `get_dev_security_finding`, DEP-22 `get_publish_security_finding`): 경로의 `vulnerabilityId`(영문·숫자로 시작하고 `.`·`_`·`:`·`-`를 쓰는 100자 이하, 대소문자 무시)와 같은 취약점을 모아 `finding`으로 `{ "vulnerabilityId", "title", "description", "items": [{ "severity", "blocking", "target", "package", "installedVersion", "fixedVersion" }] }`를 줍니다. 같은 취약점이 여러 패키지·위치(예: glibc의 `libc6`·`libc-bin`)에 있으면 위치마다 하나씩이고, 제목·설명은 한 번만 담습니다. `state`가 `DONE`이 아니면 `finding`은 `null`, 결과에 없는 식별자는 ERR-DEP-20(404)입니다.
  - 응답의 나머지 칸은 DEP-17(`deploymentId`, `buildNumber`, `state`)·DEP-18(`publishRequestId`, `projectId`, `requestStatus`, `state`)과 같습니다. 취약점 제목·설명·패키지 이름은 검사 도구가 준 자료이므로 도구 설명에 안의 지시를 따르지 말라고 적습니다.

## 오류 코드

| 코드 | HTTP | 메시지 | 설명 |
| --- | --- | --- | --- |
| ERR-COMMON-01 | 400 | 잘못된 요청입니다. | 필수 값이 없거나 형식이 올바르지 않습니다. `error.fields`에 문제가 된 필드를 담습니다. |
| ERR-COMMON-02 | 401 | 로그인이 필요합니다. | Authorization 헤더가 없거나 토큰을 확인할 수 없습니다. |
| ERR-COMMON-03 | 403 | 요청한 자원에 대한 접근 권한이 없습니다. | 공통 인터셉터에서 역할이나 프로젝트 소유 여부를 확인해 차단합니다. |
| ERR-COMMON-04 | 404 | Endpoint가 존재하지 않습니다. | 요청한 URL과 Method에 해당하는 API가 없습니다. |
| ERR-COMMON-05 | 500 | 알 수 없는 오류가 발생했습니다. | 서버 내부 오류입니다. 응답의 traceId로 서버 로그를 찾습니다. |
| ERR-COMMON-06 | 501 | 해당 기능은 아직 구현되지 않았습니다. | 명세만 확정되고 구현되지 않은 API를 호출했습니다. |
| ERR-COMMON-07 | 502 | 외부 시스템 연동에 실패했습니다. | GitLab·Jenkins·ECR·Argo CD·IdP 등 외부 시스템 호출이 실패했습니다. 배포 정의 저장소 커밋 실패도 포함합니다. |
| ERR-AUTH-01 | 401 | SSO 인증 응답이 유효하지 않습니다. | OIDC 요청 연결·nonce·ID 토큰의 서명·발급자·만료·대상 또는 필수 클레임 검증에 실패했습니다. |
| ERR-AUTH-02 | 401 | 토큰이 만료되었습니다. | 플랫폼 토큰 또는 리프레시 토큰이 만료되었습니다. |
| ERR-AUTH-03 | 401 | 유효하지 않은 토큰입니다. | 폐기되었거나 위조된 토큰입니다. |
| ERR-AUTH-04 | 503 | SSO 연동 설정이 준비되지 않았습니다. | OIDC 연동이 비활성 상태입니다. |
| ERR-AUTH-05 | 404 | 연결을 찾을 수 없습니다. | connectionId에 해당하는 내 AI 도구 연결이 없습니다(CONN-02). |
| ERR-AUTH-06 | 404 | 등록되지 않은 도구입니다. | clientId에 해당하는 클라이언트 등록이 없습니다(CONN-03). |
| ERR-COMMON-08 | 503 | 사용자 저장소 작업에 실패했습니다. | DB 작업·트랜잭션 시작 실패 또는 제한 시간 초과입니다. 역할 변경은 잠금 대기 5초·트랜잭션 10초 제한을 적용하며 DB 역할 변경은 롤백합니다. Redis 세션 폐기가 이미 반영된 경우에는 실패 응답이어도 재로그인이 필요할 수 있습니다. |
| ERR-USER-04 | 403 | 자신의 역할은 변경할 수 없습니다. | 관리자 자기 역할 변경을 금지합니다. |
| ERR-USER-05 | 409 | 마지막 관리자의 역할은 변경할 수 없습니다. | 활성 ADMIN을 최소 1명 유지합니다. |
| ERR-USER-01 | 404 | 요청한 사용자를 찾을 수 없습니다. | userId에 해당하는 사용자가 없습니다. |
| ERR-USER-02 | 400 | 지원하지 않는 역할입니다. | role 값은 DEVELOPER, REVIEWER, ADMIN 중 하나여야 합니다. |
| ~~ERR-USER-03~~ | ~~404~~ | ~~요청한 개인 액세스 토큰을 찾을 수 없습니다.~~ | 없앴다([ADR 0020](adr/0020-mcp-oauth-browser-consent.md)). 연결 해제는 ERR-AUTH-05를 쓴다. |
| ERR-PROJ-01 | 404 | 요청한 프로젝트를 찾을 수 없습니다. | projectId에 해당하는 프로젝트가 없습니다. |
| ERR-PROJ-02 | 409 | 이미 사용 중인 프로젝트 이름입니다. | 표시 이름의 유일성을 유지합니다. 새 프로젝트 등록(PROJ-04)은 중복 이름에 자동 번호를 붙이고, 명시적인 이름 수정(PROJ-05)·이관(PROJ-10)은 중복이면 이 오류를 반환합니다. 복구 가능한 비활성 앱의 이름도 최종 정리 전까지 예약합니다. |
| ERR-PROJ-03 | 404 | 요청한 템플릿을 찾을 수 없습니다. | templateId에 해당하는 템플릿이 없거나 지원이 끝났습니다(`DEPRECATED`). |
| ERR-PROJ-04 | 409 | 이미 사용 중인 도메인입니다. | 도메인은 폐기되지 않은 프로젝트끼리 중복될 수 없습니다. 운영 관리에서 백업으로 복구할 수 있는 비활성 앱의 도메인도 최종 정리(백업 삭제일) 전까지 쓸 수 없습니다. |
| ERR-PROJ-05 | 404 | 요청한 데이터 소스를 찾을 수 없습니다. | dataSourceIds 중 없는 데이터 소스가 있습니다. |
| ERR-PROJ-06 | 409 | 만들 수 있는 프로젝트 개수를 모두 사용했습니다. 쓰지 않는 프로젝트를 정리하거나 관리자에게 상한 조정을 요청하세요. | 폐기되지 않은 내 프로젝트가 이미 내 상한(기본 5, USER-06)만큼입니다. |
| ERR-PROJ-07 | 409 | 승인 대기 중인 공개 요청이 있어 삭제하거나 이관할 수 없습니다. 요청을 먼저 취소해 주세요. | 승인과 삭제·이관이 엇갈리지 않도록 공개 요청(DEP-05)을 먼저 취소합니다. |
| ERR-PROJ-08 | 404 | 등록된 썸네일이 없습니다. | PROJ-12에서 앱에 썸네일이 없거나 이미지 파일이 없습니다. |
| ERR-PROJ-09 | 400 | 썸네일은 PNG, JPG, WebP 이미지만 올릴 수 있습니다. | PROJ-13에서 파일 앞부분이 PNG·JPEG·WebP가 아닙니다. |
| ERR-PROJ-10 | 413 | 썸네일은 2MB 이하여야 합니다. | PROJ-13에서 파일이 2MB를 넘습니다. |
| ERR-PROJ-11 | 503 | 화면 자동 촬영이 준비되지 않았습니다. 담당자에게 문의해 주세요. | PROJ-15에서 서버에 촬영 토큰 비밀키(`THUMBNAIL_CAPTURE_KEY`)가 없어 촬영 기능이 꺼져 있습니다. |
| ERR-PROJ-12 | 409 | 확인용 배포가 없어 화면을 찍을 수 없습니다. 먼저 개발 배포를 해 주세요. | PROJ-15에서 앱에 개발 배포 이미지(`developImageName`)가 없습니다. |
| ERR-PROJ-13 | 429 | 방금 화면 촬영을 요청했습니다. 잠시 뒤 다시 시도해 주세요. | PROJ-15에서 같은 앱에 1분 안에 다시 요청했습니다. |
| ERR-PROJ-14 | 409 | 운영 중인 앱만 운영을 중지할 수 있습니다. | PROJ-16에서 앱이 운영 중(`OPERATING`)이 아닙니다(만드는 중·중단). |
| ERR-SCOPE-01 | 429 | 사용자 확인을 너무 자주 했습니다. 1분 뒤 다시 시도해 주세요. | SCOPE-02를 같은 회원이 1분에 10번을 넘게 불렀습니다(S15P31A406-428). |
| ERR-DS-01 | 404 | 요청한 데이터 소스를 찾을 수 없습니다. | 조회·수정·삭제할 dataSourceId에 해당하는 데이터 소스가 없습니다. |
| ERR-DS-02 | 409 | 같은 종류에 같은 테이블명·버킷의 데이터 소스가 이미 있습니다. | 종류(target)가 같으면 테이블명·버킷(key)은 대소문자를 무시하고 겹칠 수 없습니다. |
| ERR-DS-03 | 409 | 사용 중인 데이터 소스는 삭제할 수 없습니다. | 앱이나 공개 요청(끝난 요청 포함)에서 쓰고 있습니다. |
| ERR-DS-04 | 409 | 앱 전용 DB 데이터 소스는 이미 있습니다. 기존 항목을 고쳐 쓰세요. | 테이블명(key) 없는 공용 PostgreSQL 앱 전용 DB 데이터 소스는 하나만 둘 수 있습니다. |
| ERR-DS-05 | 409 | Athena 테이블·오브젝트 스토리지 데이터 소스가 너무 많아 권한을 줄 수 없습니다. 폴더로 묶거나 줄여서 다시 요청해 주세요. | 공개 승인(APR-03)에서 앱의 Pod Identity 세션 정책이 2,048자를 넘습니다([ADR 0043](adr/0043-athena-s3-pod-identity-session-policy.md) 2절). 승인하지 않습니다. |
| ERR-TMPL-01 | 404 | 요청한 템플릿을 찾을 수 없습니다. | 수정할 templateId에 해당하는 템플릿이 없습니다(TMPL-05). |
| ERR-TMPL-02 | 409 | 지원 중인 템플릿이 하나는 있어야 합니다. 다른 템플릿을 먼저 지원 중으로 바꿔 주세요. | 템플릿 수정(TMPL-05)에서 마지막 `ACTIVE` 템플릿을 `DEPRECATED`로 바꾸려 했습니다. 지원 중 템플릿이 없으면 새 프로젝트를 만들 수 없습니다. |
| ERR-GUIDE-01 | 404 | 요청한 가이드를 찾을 수 없습니다. | guideId에 해당하는 가이드가 없습니다. |
| ERR-GUIDE-02 | 404 | 요청한 플러그인을 찾을 수 없습니다. | pluginId에 해당하는 플러그인이 없습니다. |
| ERR-MCP-01 | 도구 오류 | MCP 도구 호출 한도를 넘었습니다. | 연결별 분당 30회, retryAfterSeconds 이후 재시도합니다. |
| ERR-MCP-02 | 도구 오류 | 해당 기능은 아직 구현되지 않았습니다. | API가 없거나 501이면 도구 오류로 변환합니다. |
| ERR-MCP-03 | 도구 오류 | 도구 응답이 너무 큽니다. | 검색 범위·개수를 줄이거나 포털에서 확인합니다. |
| ERR-RULE-01 | 404 | 요청한 개발 규칙을 찾을 수 없습니다. | ruleId에 해당하는 규칙이 지금 규칙에 없습니다(RULE-02). |
| ERR-PLUGIN-01 | 404 | 요청한 플러그인을 찾을 수 없습니다. | GUIDE-05의 pluginId가 등록되지 않았습니다. |
| ERR-PLUGIN-02 | 503 | 설치 파일의 서버 설정이 준비되지 않았습니다. 담당자에게 문의해 주세요. | 릴리스·파일·주소·버전·해시 검증 실패 또는 다운로드 티켓 키 미설정. |
| ERR-PLUGIN-03 | 403 | 다운로드 주소가 만료되었거나 유효하지 않습니다. 포털에서 다운로드를 다시 눌러 주세요. | 설치기 전용 티켓의 만료·변조·다른 릴리스. 파일 첨부 헤더 없이 오류 JSON을 반환합니다. |
| ERR-PLUGIN-04 | 403 | 사용자 연결 요청이 만료되었거나 유효하지 않습니다. 포털에서 설치 여부 확인을 다시 눌러 주세요. | 도우미 사용자 연결 티켓의 만료·변조·요청·검증값·회원 불일치. 설치 실패와 구분합니다. |
| ERR-RULE-03 | 503 | 개발 규칙을 불러오지 못했습니다. | 규칙을 읽지 못했습니다. 빈 규칙 목록으로 대신 응답하지 않습니다(RULE-01·02). 운영 관리(OPS-14)는 저장소 장애를 ERR-COMMON-07(502)로 응답합니다. |
| ERR-RULE-06 | 503 | 개발 규칙이 아직 준비되지 않았습니다. 관리자에게 문의해 주세요. | 규칙 저장소에 목록(`rules/manifest.json`)이 없어 CI가 아직 규칙을 올리기 전입니다(RULE-01·02). 저장소 장애(ERR-RULE-03)와 달리 다시 불러도 같으므로 관리자에게 문의합니다. 운영 관리(OPS-14)는 이 상태를 오류 없이 「아직 올라간 규칙이 없습니다」로 보여 줍니다. |
| ERR-ENV-01 | 409 | 정적 앱은 환경 변수를 쓸 수 없습니다. 키가 필요하면 백엔드가 있는 앱으로 만들어 주세요. | 정적 앱(`STATIC_WEBSITE`)은 실행할 pod가 없습니다(ENV-01~04). |
| ERR-ENV-02 | 409 | 환경 변수는 앱마다 최대 50개까지 등록할 수 있습니다. | ENV-02·03 결과가 50개를 넘습니다. |
| ERR-ENV-03 | 400 | 비밀정보는 AI 도구로 받지 않습니다. 포털의 앱 관리 「환경 변수」에서 비밀정보로 등록해 주세요. | ENV-03에서 이름이 비밀정보로 보이거나 이미 비밀정보인 변수를 일반 값으로 덮어쓰려 했습니다. |
| ERR-ENV-04 | 503 | 환경 변수 저장소가 준비되지 않았습니다. 담당자에게 문의해 주세요. | 서버에 저장소 설정(`APP_ENV_SSM_PREFIX`, 로컬은 `APP_ENV_KUBE_CONTEXT`)이 없습니다. |
| ERR-FAV-01 | 409 | 운영 중인 앱만 즐겨찾기할 수 있습니다. | FAV-02에서 앱이 만드는 중·중지 상태입니다. |
| ERR-REPO-01 | 409 | 이미 저장소가 연결된 프로젝트입니다. | 저장소 만들기(REPO-01)는 저장소가 없는 프로젝트에만 할 수 있습니다. |
| ERR-REPO-02 | 404 | GitLab 저장소를 찾을 수 없습니다. | 저장소 주소가 없거나 플랫폼 계정에 접근 권한이 없습니다. |
| ERR-REPO-03 | 400 | 아직 연결된 저장소가 없습니다. | 저장소를 Fork하거나 연결한 뒤 다시 요청해야 합니다. |
| ERR-REPO-04 | 409 | GitLab에 같은 이름이나 경로의 저장소가 이미 있습니다. 잠시 후 다시 시도해 주세요. | 저장소 만들기(PROJ-04·REPO-01)에서 Fork할 그룹에 이름이나 경로가 같은 저장소가 있어, 접미사를 붙여 세 번 시도해도 겹쳤습니다. 플랫폼 DB 밖(같은 그룹을 쓰는 다른 환경 등)의 저장소이므로 이름 확인(PROJ-03)과 관계없습니다. 요청은 되돌렸으므로 잠시 뒤 다시 할 수 있고, MCP는 한 번만 다시 하고 또 실패하면 관리자에게 문의하라는 `hint`를 줍니다. 서버 로그에 GitLab 응답의 이름 겹침·경로 겹침을 나눠 남깁니다. |
| ERR-DEP-01 | 404 | 요청한 배포 요청을 찾을 수 없습니다. | deploymentId(개발 배포) 또는 publishRequestId(공개 배포 요청)에 해당하는 요청이 없습니다. |
| ERR-DEP-02 | 404 | 요청한 브랜치 또는 커밋을 찾을 수 없습니다. | GitLab 저장소에 해당 브랜치나 커밋이 없습니다. |
| ERR-DEP-03 | 409 | 이미 진행 중인 배포 요청이 있습니다. | 같은 프로젝트·같은 유형의 배포가 끝난 뒤 다시 요청해야 합니다. 공개 심사는 앱마다 승인 대기 중인 요청이 하나뿐입니다. |
| ERR-DEP-04 | 404 | 요청한 버전을 찾을 수 없습니다. | 아티팩트 저장소에 해당 버전 태그가 없습니다. |
| ERR-DEP-05 | 409 | 승인 전인 배포 요청만 취소할 수 있습니다. | 이미 승인·보완 요청(지난 기록은 반려)됐거나 취소된 요청은 취소할 수 없습니다. |
| ERR-DEP-06 | 400 | 실패한 배포 요청이 아닙니다. | 실패 사유는 상태가 FAILED인 요청에서만 조회할 수 있습니다. |
| ERR-DEP-07 | 409 | 롤백할 수 없는 상태입니다. | 운영 중인 서비스만, 정상 배포 이력이 있는 버전으로만 롤백할 수 있습니다. |
| ERR-DEP-08 | 409 | 공개 심사 중에는 개발 배포를 할 수 없습니다. | 승인 대기 중인 공개 심사를 취소(DEP-05)한 뒤 다시 요청해야 합니다. 앱 DB 공개 승인 전환 중(`PROMOTING`)에도 쓰고, 그때는 전환이 끝나기를 기다립니다. |
| ERR-DEP-09 | 409 | 개발 환경에 배포된 버전이 아닙니다. | 공개 배포는 지금 개발 환경에 떠 있는 이미지만 요청할 수 있습니다. 프로젝트 상세에서 개발 배포 이미지를 다시 확인합니다. |
| ~~ERR-DEP-10~~ | ~~409~~ | ~~이미 공개된 버전입니다.~~ | 더 이상 쓰지 않습니다(S15P31A406-423). 공개된 버전과 같은 버전도 공개 요청(DEP-02)할 수 있고, DEP-15는 빈 커밋 목록을 돌려줍니다. 다른 오류에 이 코드를 다시 쓰지 않습니다. |
| ERR-DEP-11 | 404 | 공개할 버전의 커밋을 찾을 수 없습니다. | 공개 요청 변경 커밋(DEP-15)에서 확인용·공개 버전을 빌드한 커밋을 배포 기록(배포 정의 저장소, Jenkins 빌드 기록)에서 찾지 못했거나 저장소에서 비교할 수 없습니다. 변경 내역은 직접 씁니다. |
| ERR-DEP-12 | 409 | 이미 확인용 주소에 반영 중이라 취소할 수 없습니다. | 확인용 배포 취소(DEP-16)에서 빌드가 성공해 배포 정의를 이미 커밋했고 Argo CD가 아직 반영 중입니다. 반영 결과(DEP-06)를 기다립니다. |
| ERR-DEP-13 | 409 | 확인용 주소에서 정상으로 뜬 release가 없습니다. 확인용 배포를 다시 해야 합니다. | 운영 관리 재시작의 실행 재개(INT-03)나 실패한 release 정리(INT-13)에서 확인용 주소에 띄울 정상 기동 release가 없습니다(S15P31A406-398·399). 운영 관리는 재시작 전 점검(INT-07)으로 먼저 거절합니다. |
| ERR-DEP-14 | 409 | 중단된 앱은 확인용 배포를 다시 해 확인용 주소에서 확인한 뒤 공개 요청할 수 있습니다. | 중단된(`STOPPED`) 앱의 공개 요청(DEP-02)인데 확인용 주소의 release가 중단 때 멈춘 채입니다(S15P31A406-399). |
| ERR-DEP-15 | 409 | 확인용 주소가 이미 마지막으로 정상 기동한 release를 가리킵니다. 정리할 실패한 release가 없습니다. | 실패한 release 정리(INT-13)에서 되돌릴 것이 없습니다(S15P31A406-399). |
| ERR-DEP-16 | 409 | 마지막으로 정상 기동한 release가 쓰는 테스트 DB가 없어 되돌릴 수 없습니다. 확인용 배포를 다시 해야 합니다. | 실패한 release 정리(INT-13)에서 되돌려 띄울 release의 테스트 DB가 `ACTIVE`가 아닙니다(S15P31A406-399). |
| ERR-DEP-17 | 409 | 공개 버전을 이전 버전으로 되돌리는 중이라 받을 수 없습니다. 롤백이 끝난 뒤 다시 시도해 주세요. | 롤백(DEP-13)이 진행 중인 앱에 두 번째 롤백, 확인용 배포(DEP-01), 공개 요청(DEP-02), 환경 변수 쓰기(ENV-02~04), 삭제·이관(PROJ-09·10), 담당자 운영 중지(PROJ-16), 운영 관리 실행 정지·재개(INT-03)·실패한 release 정리(INT-13)를 요청했습니다(S15P31A406-56·351). 운영 관리는 다시 시도합니다. |
| ERR-DEP-18 | 409 | 지금은 되돌릴 수 없습니다. 운영 중인 앱이고, 공개 심사·확인용 배포가 진행 중이 아닐 때 되돌릴 수 있습니다. | 롤백(DEP-13) 요청인데 앱이 운영 중이 아니거나, 승인 대기·전환 중인 공개 요청이나 진행 중인 확인용 배포가 있습니다. 까닭은 DEP-12의 `blockedReason`에 있습니다. |
| ERR-DEP-19 | 409 | 되돌릴 수 없는 버전입니다. 버전 목록(DEP-12)에서 되돌릴 수 있는 버전을 골라 주세요. | 롤백(DEP-13)의 `targetVersion`이 지금 공개 버전이거나 최근 5개 승인 버전이 아니거나, digest가 없는 산출물이거나, 앱 DB를 쓰는 앱인데 그 버전이 쓰던 공개 DB 백업(90일)이 없습니다. |
| ERR-DEP-20 | 404 | 보안 검사 결과에 요청한 취약점이 없습니다. 취약점 목록에서 식별자(id)를 확인해 주세요. | 취약점 세부(DEP-20·22)의 `vulnerabilityId`가 그 검사 결과(최대 200건)에 없습니다. 목록(DEP-19·21)의 `items[].id`를 씁니다(S15P31A406-521). |
| ERR-APR-01 | 409 | 이미 처리된 승인 요청입니다. | 승인·보완 요청(지난 기록은 반려)이 이미 처리되었습니다. |
| ERR-APR-02 | 400 | 사유를 입력해야 합니다. | 보완 요청에는 reason이 필요합니다. |
| ERR-APR-03 | 409 | 보안 검사 결과가 나오기 전이거나 검사하지 못해 승인할 수 없습니다. 결과를 기다리거나 「보안 검사 다시 하기」로 다시 검사해 주세요. | 승인(APR-03)할 때 Trivy 결과가 없거나(검사 중) `ERROR`이거나, 거버넌스 RAG가 켜졌는데 RAG 결과가 없습니다(ADR 0047 결정 4). Trivy 결과가 `FAIL`이면 ERR-APR-05입니다. |
| ERR-APR-04 | 409 | 보안 검사 결과가 이미 있어 다시 검사하지 않습니다. | 보안 검사 다시 하기(APR-06)에서 Trivy 결과(`PASS`·`WARN`·`FAIL`)가 있고 RAG 결과도 있거나 RAG가 꺼져 있습니다. |
| ERR-APR-05 | 409 | 보안 검사(Trivy)에서 실패 기준(고칠 버전이 있는 Critical·High)에 해당하는 취약점이 나와 승인할 수 없습니다. 보완 요청으로 의존성 버전을 올리게 해 주세요. | 승인(APR-03)할 때 Trivy 결과가 `FAIL`입니다(S15P31A406-522). 다시 검사해도 같은 결과이므로 보완 요청(APR-04)으로 돌려보냅니다. |
| ERR-SVC-01 | 409 | 현재 상태에서 수행할 수 없는 작업입니다. | 예: 이미 중지된 서비스 중지, 운영 중인 서비스 재시작, 폐기된 서비스 상태 전환. 배포 플랫폼은 운영 관리 정리 작업이 진행 중이거나 보관된(`ARCHIVED`) 앱의 개발 배포(DEP-01)·공개 배포 요청(DEP-02)·승인(APR-03)에 씁니다(문구: 운영 관리 작업(중단·재시작·삭제 등)이 진행 중이거나 보관된 앱입니다. 작업이 끝난 뒤 다시 시도하고, 보관된 앱은 관리자에게 재시작을 요청해 주세요.). 중단을 마친(`STOPPED`) 앱은 거절하지 않습니다(S15P31A406-399). 담당자 운영 중지(PROJ-16)도 운영 관리 작업이 진행 중이면 이 코드로 거절합니다(S15P31A406-240). |
| ERR-SVC-02 | 409 | 연장 대상이 아닌 서비스입니다. | 소유자가 연장을 요청했는데 서비스가 비활성이 아닙니다. 중지가 이미 시작됐거나 중지된 서비스는 ERR-SVC-01입니다. |
| ERR-SVC-04 | 409 | 실패한 release를 정리하지 않았습니다. | 운영 관리 실패한 release 정리(OPS-21)를 배포 플랫폼이 거절했습니다. `fields`에 배포 플랫폼 오류 코드(ERR-DEP-15·16 등)와 이유를 담습니다(S15P31A406-399). |
| ERR-SVC-05 | 409 | 앞 단계가 아직 반영되지 않았습니다. 잠시 뒤 다시 시도해 주세요. | 배포 플랫폼의 중단·최종 삭제 내부 계약(INT-09·12)이 실패가 아니라 앞 단계(확인용 배포 종료, Argo CD의 실행 정지·자원 제거 반영, Namespace 삭제)를 기다리는 중입니다. `fields`의 `state`에 대기 이유를 담습니다. 운영 관리는 WARN으로 남기고 그 단계를 다시 시도합니다(S15P31A406-501). |
| ERR-NOTI-01 | 404 | 요청한 알림을 찾을 수 없습니다. | notificationId에 해당하는 내 알림이 없습니다. |
| ERR-INQ-01 | 404 | 요청한 문의를 찾을 수 없습니다. | inquiryId에 해당하는 문의가 없거나, 남이 쓴 보안 사고 · 접근 통제 이상 문의입니다(INQ-03~06). |
| ERR-INQ-02 | 409 | 종료된 문의입니다. 새 문의를 써 주세요. | 종료된 문의에 답을 달거나(INQ-04), 다시 닫거나(INQ-05), 상태 · 분류를 바꾸거나(INQ-06), 글을 고치려 했습니다(INQ-07). |
| ERR-INQ-03 | 400 | 이 상태로 바꾸려면 답을 함께 남겨 주세요. | INQ-06에서 `NEED_INFO` · `ANSWERED`로 바꾸며 `reply`가 없습니다. |
| ERR-INQ-04 | 403 | 내가 만든 앱만 문의에 연결할 수 있습니다. | INQ-01 · 07의 `projectId`가 내가 담당한 앱이 아닙니다(관리자는 모든 앱). |
| ERR-INQ-05 | 409 | 같은 문의가 이미 있습니다. | INQ-07로 고친 문의 유형 · 관련 앱 · 제목이 내 다른 열린 문의와 같습니다. `error.fields`의 `title` 사유에 그 문의 번호가 있습니다. |
| ERR-INQ-06 | 413 | 첨부 파일은 글 · 답마다 합계 100MB까지 올릴 수 있습니다. | INQ-08에서 그 글 · 답의 첨부 합계가 100MB를 넘거나, 요청 하나가 100MB를 넘었습니다. |
| ERR-INQ-07 | 415 | 이미지(PNG · JPG · GIF · WebP), PDF, TXT 파일만 올릴 수 있습니다. | INQ-08에서 파일 내용이 허용 형식이 아니거나 확장자와 맞지 않습니다. |
| ERR-INQ-08 | 404 | 요청한 첨부 파일이나 답을 찾을 수 없습니다. | INQ-08의 `replyId`가 이 문의의 답이 아니거나 변경 기록이고, INQ-09 · 10의 첨부가 없거나 이미 뺐습니다. |
| ERR-RAG-01 | 404 | 요청한 문서를 찾을 수 없습니다. | documentId에 해당하는 RAG 문서가 없습니다. |
| ERR-RAG-02 | 415 | 지원하지 않는 파일 형식입니다. | PDF, DOCX, MD, TXT 파일만 업로드할 수 있습니다. |
| ERR-RAG-03 | 503 | 보안 검토 기능이 준비되지 않았습니다. 관리자에게 문의해 주세요. | 배포 플랫폼에서 거버넌스 RAG가 꺼져 있습니다(`RAG_ENABLED`). RAG-01에 씁니다. |
| ERR-RAG-04 | 409 | 공개할 버전의 저장소에 기획서(PLAN.md)가 없어 보안 검사를 할 수 없습니다. | DEP-02 보안 검사(또는 APR-06의 기획서 재판정)에서 공개할 이미지를 빌드한 커밋에 `PLAN.md`가 없습니다. |
| ~~ERR-RAG-05~~ | ~~409~~ | ~~보안 검사를 통과하지 못했습니다.~~ | 더 이상 쓰지 않습니다(ADR 0047, S15P31A406-76). 보안 검사 `FAIL`이어도 공개 요청을 저장하고 결과를 남겨 승인자가 판단합니다. 다른 오류에 이 코드를 다시 쓰지 않습니다. |
| ERR-RAG-06 | 503 | 보안 검사를 하지 못해 공개 요청을 받지 않았습니다. 잠시 뒤 다시 요청해 주세요. | DEP-02 보안 검사(또는 APR-06의 기획서 재판정)에서 판정 LLM이 연결되지 않았거나 실패·시간 초과했습니다. |
| ERR-LOG-01 | 409 | 정적 앱은 서버가 없어 로그가 없습니다. | 앱 로그(LOG-01)에서 앱이 정적 앱(`STATIC_WEBSITE`)입니다. 포털은 API를 부르지 않고 안내만 보여 줍니다. |
| ERR-LOG-02 | 409 | 이 환경에 배포한 앱이 없어 로그가 없습니다. 먼저 배포해 주세요. | LOG-01에서 그 환경(`DEV`·`PROD`)의 배포 이미지가 없습니다. |
| ERR-LOG-03 | 503 | 로그 저장소가 준비되지 않아 앱 로그를 조회할 수 없습니다. | 배포 플랫폼에 운영 관리 주소·내부 호출 토큰(`OPS_BASE_URL`, `DEPLOYMENT_OPS_INTERNAL_TOKEN`)이 없거나, 운영 관리에 Loki 주소(`LOKI_URL`)가 없습니다(LOG-01·INT-06, 로컬 E2E). 다시 불러도 같습니다. |
| ERR-ADB-01 | 409 | 앱 DB 공간이 부족합니다. 관리자에게 문의해 주세요. | 플랫폼 RDS의 앱 몫(20GB, 앱 DB마다 500MB 예약, 최대 40개)이 찼거나 실제 남은 공간(`FreeStorageSpace`)이 플랫폼 예약(10GB)보다 적어 새 앱 DB를 만들 수 없습니다([ADR 0035](adr/0035-app-database-rds-iam-versioned-clone.md) 13절). DEP-01(1차 차단, Jenkins 실행 전), DEP-02(「앱 전용 DB」 데이터 소스가 든 요청을 저장하기 전)와 확인용 배포의 테스트 DB 단계 실패 사유(2차 차단, DEP-09)에 씁니다(S15P31A406-346). APR-03(승인 전 1차 차단)과 공개 승인 전환의 `RESERVE_SPACE` 실패 사유(S15P31A406-347)에도 쓰고, DEP-13은 요청 때 1차 차단과 롤백의 `RESERVE_SPACE` 실패 사유에 씁니다(S15P31A406-351). |
| ERR-ADB-02 | 409 | 앱 DB가 한도(500MB)를 넘어 저장할 수 없습니다. 데이터를 지운 뒤 관리자에게 공간 정리를 요청해 주세요. | SQL 콘솔(SQL-01·02)의 쓰기 문장이 크기 확인 트리거(SQLSTATE `GS001`)에 막혔습니다. 조회·삭제는 됩니다. |
| ERR-ADB-03 | 409 | 공개 DB의 데이터를 바꾸는 문장입니다. 확인 창에서 앱 이름을 입력한 뒤 다시 실행해 주세요. | SQL-01·02에서 공개 DB를 `READ ONLY`로 먼저 실행했더니 쓰기 문장이었습니다(SQLSTATE `25006`). 실행하지 않았습니다. 확인 뒤 `confirmWrite: true`로 다시 보냅니다. |
| ERR-ADB-04 | 400 | SQL 콘솔에서 실행할 수 없는 문장입니다. | 여러 문장이거나 트랜잭션 제어·`SET`·`RESET`·`COPY`·`LISTEN`·`NOTIFY`·`DO` 등입니다(SQL-01·02). `fields`의 `sql`에 이유를 담고, DB에 보내지 않습니다. |
| ERR-ADB-05 | 400 | SQL을 실행하지 못했습니다. | DB가 문장을 거절했습니다(문법, 권한 `42501`, 시간 초과 `57014`, 잠금 대기 `55P03` 등). `fields`의 `sql`에 DB 메시지 첫 줄과 SQLSTATE를 담습니다(SQL-01·02, ADB-02·03). |
| ERR-ADB-06 | 409 | 이 환경에는 쓸 수 있는 앱 DB가 없습니다. | 앱 DB 기능이 꺼져 있거나(`APP_DB_ENABLED`), 정적 앱·중지·보관된 앱이거나, 그 환경에 지금 쓰는 앱 DB가 없습니다(ADB-02·03, SQL-01·02). |
| ERR-ADB-07 | 409 | 이미 실행 중인 SQL이 있거나 앱 DB 연결이 모두 쓰이고 있습니다. 잠시 뒤 다시 실행해 주세요. | 같은 사람이 같은 앱에 SQL을 실행하는 중이거나, 제한 계정의 연결 한도(3, 관리자 콘솔은 관리 계정 4)가 찼습니다(SQLSTATE `53300`, SQL-01·02, ADB-03). |
| ERR-ADB-08 | 409 | 공개 승인 전환 중이라 공개 DB는 조회만 할 수 있습니다. 전환이 끝난 뒤 다시 실행해 주세요. | 공개 요청이 `PROMOTING`인 동안 공개 DB에 쓰기 문장을 보냈거나(SQL-01·02) 공간 정리를 요청했습니다(ADB-03). |
| ERR-ADB-09 | 409 | 앱 전용 DB는 백엔드가 있는 앱(FE_BE)만 쓸 수 있습니다. | DEP-01 `appDatabase: true`를 정적 앱·`FE_ONLY`·`FE_BE_DB`에 보냈습니다([ADR 0035](adr/0035-app-database-rds-iam-versioned-clone.md) 11절). |
| ERR-ADB-10 | 409 | 공개 DB가 있는 앱은 앱 전용 DB를 끌 수 없습니다. | DEP-01 `appDatabase: false`를 공개 DB가 있는 앱(「앱 전용 DB」 데이터 소스에 `granted_at`이 있거나 공개 DB가 있음)에 보냈습니다. 공개 앱의 코드가 DB를 쓰기 때문입니다. 데이터 삭제는 폐기에서만 합니다. |
| ERR-ADB-11 | 503 | 앱 전용 DB가 준비되지 않았습니다. 담당자에게 문의해 주세요. | 이 서버의 앱 DB 기능이 꺼져 있거나(`APP_DB_ENABLED=false`) 「앱 전용 DB」 데이터 소스(공용 PostgreSQL, `PRIVATE_APP_TABLE`, 테이블명 없음)가 등록되지 않았습니다. 다시 불러도 같으므로 관리자에게 문의합니다. |
| ERR-ADB-12 | 409 | 공개 승인 전환(공개 DB 복제·마이그레이션) 중이라 받을 수 없습니다. 전환이 끝난 뒤 다시 시도해 주세요. | 공개 요청이 `PROMOTING`인 동안 환경 변수를 바꾸려 했거나(ENV-02~04, release 커밋이 겹침) 운영 관리 중지가 심사 취소 단계를 불렀습니다(운영 관리는 다음 날 다시 시도). S15P31A406-347 |
| ERR-ADB-13 | 409 | 이 앱은 앱 전용 DB의 마이그레이션 전용 실행을 지원하지 않습니다. 저장소의 gscode.yaml에 capabilities: [app-db-migrate-only]가 있는 표준 템플릿으로 갱신한 뒤 다시 요청해 주세요. | DEP-01이 앱 DB를 켠 채 배포하려는데 배포할 커밋의 `gscode.yaml`에 그 표시가 없습니다(파일 없음 포함). 표시 없는 앱은 PreSync 마이그레이션 Job에서 웹 서버가 떠 끝나지 않습니다. 템플릿을 갱신하거나 `appDatabase: false`로 끕니다(공개 DB가 없을 때). S15P31A406-390 |
| ERR-ADB-15 | 409 | 공개 주소가 공개 DB가 아닌 다른 DB를 써서 중단 백업이 실제 데이터를 담지 못합니다. 앱 DB 설정과 공개 release를 확인한 뒤 다시 중단해 주세요. | 중단 사전 점검(INT-15)과 실행 정지 반영(INT-09)에서, 공개 주소의 release가 쓰는 DB가 `ACTIVE` 공개 DB와 다릅니다(S15P31A406-511 이전에 앱 전용 DB 없이 승인된 앱). 중단 백업은 공개 DB를 먼저 고르므로 실제 데이터가 백업 없이 지워집니다. 운영 관리는 실행을 멈추기 전에 이 이유로 중단을 실패로 닫습니다. S15P31A406-350 |
| ERR-ADB-14 | 409 | 심사한 버전이 앱 전용 DB를 쓰는데 공개 요청에 「앱 전용 DB」가 없습니다. 보완 요청으로 돌려보내 「앱 전용 DB」를 넣어 다시 요청하게 해 주세요. | APR-03이 공개 DB 전환 없이 승인하려는데 공개할 release가 테스트 DB(`database.env: dev`)를 씁니다. 그대로 승격하면 공개 pod가 확인용 계정으로 테스트 DB에 붙고, 앱 차트가 공용 데이터·Athena 설정을 거부합니다. 배포 정의는 바뀌지 않고 요청은 대기 그대로입니다. DEP-02가 앱 전용 DB를 켠 앱의 요청에 「앱 전용 DB」를 채우므로, 그 전에 만든 요청이나 앱 데이터 소스에서 「앱 전용 DB」가 빠진 앱에서 납니다. S15P31A406-511 |
| ERR-HOOK-01 | 401 | 웹훅 인증에 실패했습니다. | 웹훅 시크릿 토큰 헤더(`X-GSCode-Webhook-Token`)가 없거나 일치하지 않습니다. |

## API로 제공하지 않는 기능

- **하네스 로컬 검사**: 템플릿에 포함된 로컬 스크립트로 실행하므로 플랫폼 API가 없습니다.
- **AI 코딩 규칙 파일(AGENTS.md)·표준 아키텍처·코딩 규칙**: 템플릿 저장소에 파일로 포함됩니다.
- **Jenkins 파이프라인, 코드 품질·SonarQube, 보안 검사, 템플릿 형식 검사, AI 코드 검수, 이미지 저장, 개발·공개 배포**: Jenkins 파이프라인 안에서 실행합니다. 결과는 HOOK-01로 플랫폼에 전달하고, 검사 결과는 DEP-08로 조회합니다.
- **API 권한 검사**: 개별 API가 아니라 공통 인터셉터로 구현합니다.
- **비활성 서비스 감지, 중지·폐기·숨기기 자동 처리, 폐기 전 데이터 백업, 폐기 자원 정리, Teams·Outlook 발송**: 스케줄러와 이벤트 처리로 서버 안에서 수행합니다.
- **MCP 서버 제공**: 배포 백엔드의 `/mcp`가 위 표의 MCP Tool 열에 적은 도구를 제공하고, 도구는 같은 API를 부릅니다([ADR 0019](adr/0019-mcp-tools-from-rest-api.md), [API/MCP 공통 노출 규칙](#apimcp-공통-노출-규칙)).

## 앱 URL 인증 계약 (S15P31A406-146)

| 구분 | 메서드 | 경로 | 인증 및 응답 |
| --- | --- | --- | --- |
| 브라우저 액세스 발급 | POST | `/api/v1/auth/browser-token` | 중앙 호스트 브라우저 쿠키 + 허용 Origin + X-CSRF-Protection: 1. 기존 액세스 응답과 같은 JSON, 쿠키 회전 없음 |
| 서비스 JWT 발급 | POST | `/api/v1/auth/service-tokens` | 유효한 ADMIN 플랫폼 Bearer 전용. 본문 `{ "purpose": "HEALTH_CHECK" }` (`PROMETHEUS`, `METRICS_TARGETS`, `OPS_DEPLOYMENT_INTERNAL`도 지원). 201 `{ "data": { "accessToken", "tokenType", "purpose", "audience", "scope", "expiresAt" } }`, no-store. 무인증·서비스 JWT 401, 다른 역할 403, 잘못된 본문 400(ERR-COMMON-01). 기본 만료 90일, 최대 365일, 재발급 후 Secret 수동 교체 |
| 앱 로그인 시작 | GET | `/_gscode/auth/start?returnPath={경로}` | 앱 호스트에서만 처리. 앱 주소 형식만 확인하고(배포 상태는 로그인한 뒤에 봄, S15P31A406-253) 탭별 흐름 쿠키(흐름 ID·호스트·경로를 담은 JWE, 5분)를 설정한 뒤 암호화한 state로 중앙 인증에 이동. 서버에 아무것도 저장하지 않음(S15P31A406-600). 경로가 1,024자를 넘으면 로그인 뒤 `/`로 돌아감. 진행 중 흐름이 8개거나 흐름 쿠키 합계가 3KB를 넘으면 429 |
| 앱 로그인 연결 | GET | `/api/v1/auth/apps/login?state={암호화한 흐름 state}` | 중앙 인증 호스트 전용(Host가 `AUTH_PUBLIC_ORIGIN`의 호스트·포트와 같아야 함). 세션 없으면 SSO 시작(단 `Sec-Fetch-Dest: iframe`이면 SSO 대신 401 「로그인 필요」 HTML, S15P31A406-362), 있으면 배포 상태·권한 확인 후 일회용 코드로 앱 콜백 이동. 사용할 수 없는 앱은 404, 권한 없음은 403 |
| 앱 로그인 복귀 | GET | `/_gscode/auth/callback?state={흐름 ID}&code={일회용코드}` | 앱 호스트·탭별 흐름 쿠키·일회용 코드 일치 필요. 앱 전용 브라우저 쿠키 설정 후 원래 경로로 이동 |
| 머리말 세션 조회 | GET | `/_gscode/auth/session` | 앱 호스트 전용, 플랫폼 머리말이 같은 출처로 부름([ADR 0024](adr/0024-app-shell-iframe.md)). 앱 요청과 같은 판정 후 200 `{ "appName", "memberName", "role", "homeUrl", "environment" }`(`environment`: 확인용 주소 `DEV`, 공개 주소 `PROD`), no-store. 토큰·회원 ID 없음. 미로그인 401, 권한 없음·다른 출처 Origin 403, 사용할 수 없는 앱 404. MCP 제외(브라우저 머리말 전용) |
| 머리말 로그아웃 | POST | `/_gscode/auth/logout` | 앱 호스트 전용. Origin이 그 앱 주소일 때만(아니면 403). 앱 쿠키가 가리키는 로그인 세션을 폐기하고 앱 쿠키를 지움, 204. MCP 제외(브라우저 머리말 전용) |
| 외부 인증 | 원래 요청과 같음 | `/internal/v1/app-access/check{원래 경로}` | Envoy 내부 전용. 실제 Host·브라우저 쿠키·Redis 앱 캐시(미스 시 DB 조회)와 DB의 현재 회원 역할로 판정. X-Forwarded-Host는 신뢰하지 않음 |

- OIDC 성공 시 중앙 인증 호스트에 `__Host-gscode_browser`를 함께 설정합니다. 앱 쿠키도 같은 이름이지만 호스트별로 격리됩니다.
- 플랫폼 프론트는 브라우저 액세스 발급 API를 사용합니다. 기존 Refresh API의 회전·재사용 탐지는 이전 클라이언트를 위해 유지합니다. SSO가 기존 로그인 세션을 재사용할 때는 Refresh 쿠키를 다시 발급하거나 덮어쓰지 않습니다.
- 로그아웃은 중앙 브라우저 세션과 Refresh 세션을 폐기하고 두 중앙 쿠키를 지웁니다. 앱 쿠키가 남아 있어도 연결된 세션이 폐기되어 이후 요청은 거절됩니다.
- 개발 주소는 소유자·REVIEWER·ADMIN, 공개 주소는 운영 중인 앱에 대해 소유자·REVIEWER·ADMIN과 앱의 공개 범위에 든 활성 사용자를 허용합니다. 공개 범위는 그 앱의 `APPROVED` 공개 요청 중 가장 최근 것(`closed_at`, `publish_request_id` 내림차순)에서 고른 사내 전체·부서(`member.department`와 같음)·사용자이고, 승인된 요청이 없거나 범위 기능 전에 승인된 앱은 사내 전체입니다(S15P31A406-418). 범위 밖이면 403 안내입니다. 개발·공개 산출물의 존재도 확인합니다. 개발 주소는 만드는 중·운영 중인 앱과, 중단을 마친(`STOPPED`) 앱 중 운영 관리 작업이 진행 중이 아닌 앱에 열립니다. 중단된 앱은 담당자가 고쳐 확인용 배포를 하므로 개발 주소만 열고 공개 주소는 닫습니다(S15P31A406-399).
- OPTIONS를 포함한 지원 메서드는 모두 권한 검사와 자격 증명 정리를 거칩니다. Envoy의 인증 저장소 장애·연결 오류는 503이며, Gateway가 자체 포함 공통 화면을 응답합니다.
- 서비스 호출(S15P31A406-173)은 로그인 쿠키가 없을 때만 인증 서버가 서명한 계측 JWT로 정확한 `GET /actuator/health` 또는 `GET /actuator/prometheus`를 허용합니다. RS256·iss·exp·iat·jti·`token_use=instrumentation`과 용도별 단일 aud·scope·sub, 현재 Secret의 JWT 일치를 함께 검증합니다. 쿼리(빈 쿼리 포함)·다른 경로·메서드·다른 용도 JWT는 401입니다. 개발·공개 주소의 앱 배포 확인(없으면 404)은 유지합니다. Authorization과 GSCode 인증 쿠키를 정리하고 회원 ID는 빈 값으로 덮어씁니다. Bearer 실패는 로그인으로 이동시키지 않습니다. 운영 관리의 `GET /internal/v1/metrics/targets`에는 별도 대상·용도의 JWT를 발급합니다. 클레임 표와 공통 검증 연결은 [ADR 0021](adr/0021-app-monitoring-service-tokens.md), [인증 서버 README](../../../auth/README.md#앱-모니터링-서비스-토큰-173번)를 따릅니다.
- 브라우저 요청은 로그인 → 배포 상태 → 권한 순서로 판정합니다(S15P31A406-253). 로그인하지 않았으면 앱이 없거나 멈췄어도 미인증 문서 GET은 로그인으로 이동하고 API·변경 요청은 401입니다. fetch·XHR(`Sec-Fetch-Dest: empty`)이나 `Accept`에 `application/json`이 있는 요청의 401은 오류 화면 대신 `{ "error": { "code": "ERR-COMMON-02", "message", "traceId" } }`(no-store)이고, 템플릿 앱은 이 401에서 화면을 다시 열어 로그인합니다(S15P31A406-405). 로그인한 뒤에 권한 부족은 403 안내, 미등록·미배포·중지·보관·폐기는 404, 저장소·트랜잭션 장애는 503입니다. 서비스 호출은 지금처럼 배포 확인(404)이 먼저입니다.
- 포털 본문의 iframe(S15P31A406-285)은 기존 앱 호스트 권한 검사를 그대로 거칩니다. 앱 쿠키가 없는 iframe 문서 이동(`GET`, `Sec-Fetch-Mode: navigate`, `Sec-Fetch-Dest: iframe`)도 문서 이동처럼 앱 로그인 시작으로 302 하며, 포털 세션이 있으면 start → apps/login → callback 왕복을 iframe 안에서 마칩니다(S15P31A406-362). 중앙 세션이 없으면 Entra를 프레임 안에서 열지 않고 `apps/login`이 401 HTML을 응답하며, 그 스크립트는 `{ type: 'gscode:app-status', status: 401, reason: 'login-required' }`를 보냅니다. 포털은 인증 서버 출처의 이 알림에서만 창 전체를 앱 주소로 옮깁니다. 오류 HTML은 해시로 허용한 고정 스크립트로 정확한 포털 출처에 상태 코드(와 위 사유)만 알리며, 포털은 현재 iframe 창과 앱·인증 서버 출처를 확인합니다. 앱 접근 경로의 리다이렉트 응답만 `frame-ancestors <포털 출처>`를 쓰고 그 밖의 응답은 `frame-ancestors 'none'`입니다. 인증된 GET/navigate의 iframe 문서도 기존 사용량 집계에 포함합니다. 새 REST/MCP 도구는 추가하지 않습니다([ADR 0028](adr/0028-portal-app-viewer.md)).
- 앱 HTTPRoute가 없는 주소의 브라우저 주소창 이동은 Gateway가 플랫폼 포털의 `/errors/404`로 보내고, 포털이 로그인을 먼저 요구합니다. 인증 서버 주소의 `/internal/**`은 바깥에서 404 안내를 받습니다([ADR 0015](adr/0015-envoy-gateway-nginx-static-gateway.md)).
- 경로·코드·쿠키는 캐시하지 않습니다. 인계 state·코드는 5분 TTL이며 한 번만 사용할 수 있습니다. 로그인 리다이렉트에는 액세스·브라우저 토큰을 넣지 않습니다.
- 적용 방법과 동시성·분산 트랜잭션의 한계는 [ADR 0016](adr/0016-app-host-authentication-envoy.md), [Gateway 차트](../../../infra/helm/app-access/README.md)를 따릅니다.

앱·회원 권한 캐시는 정상 30초·미등록 5초 TTL이며 사용 중인 항목은 10초마다 갱신합니다. 앱 항목에는 공개 범위, 회원 항목에는 부서가 들어가며 형식이 바뀌어 키 버전을 앱 `v3:`, 회원 `v2:`로 올렸습니다(S15P31A406-418). 역할 변경 커밋 후 직접 무효화하고 앱 변경은 DB 커밋 알림으로 무효화합니다. 알림 유실 시 반영 지연이 생길 수 있으며 TTL로 보정합니다. 로그아웃은 Redis 세션 삭제로 다음 요청부터 차단합니다. 자세한 조건은 [캐시 계약](adr/0016-app-host-authentication-envoy.md#앱회원-권한-redis-캐시-146번)에 있습니다.

## 앱 중단·복구·최종 삭제 내부 계약 (INT-09~12, S15P31A406-350·123)

[ADR 0039](adr/0039-stop-backup-restore-delete.md). 운영 관리가 순서·재시도를 조율하고 배포 플랫폼이 앱 DB·역할·Pod Identity·GitOps·전용 리소스를 정리합니다. 공용 RDS·버킷·클러스터는 삭제하지 않습니다. 최종 성공 시 운영 관리가 `DISPOSED`·`PURGED`를 기록하며 감사 행은 보존합니다.

| ID | 이름 | Method | URL | 권한 | MCP Tool |
| --- | --- | --- | --- | --- | --- |
| INT-15 | 중단 사전 점검 | POST | `/internal/v1/projects/{projectId}/stop-precheck` | 운영 관리 서비스 토큰 | 제외: 서비스 간 내부 작업 |
| INT-09 | 실행 정지 반영·쓰기 차단 | POST | `/internal/v1/projects/{projectId}/quiesce` | 운영 관리 서비스 토큰 | 제외: 서비스 간 내부 작업 (`@McpExcluded`) |
| INT-10 | 백업 검증 후 앱 DB 삭제 | POST | `/internal/v1/projects/{projectId}/database/delete` | 운영 관리 서비스 토큰 | 제외: 서비스 간 내부 작업 |
| INT-11 | 중단 DB 복원 | POST | `/internal/v1/projects/{projectId}/database/restore` | 운영 관리 서비스 토큰 | 제외: 서비스 간 내부 작업 |
| INT-12 | 앱 전용 리소스 영구 삭제 | DELETE | `/internal/v1/projects/{projectId}/purge` | 운영 관리 서비스 토큰 | 제외: 되돌릴 수 없는 내부 정리 |

- 모두 `X-Operation-Id`로 현재 시작 이벤트 ID를 전달합니다. INT-15·09·10은 STOP, INT-11은 RESTART·RESTORE, INT-12는 DISPOSE와 일치해야 합니다. 앱별 세션 잠금으로 중복 요청을 직렬화하고 늦게 도착한 이전 작업 ID는 409 ERR-SVC-01로 거절합니다.
- INT-10·11 본문은 `{backupKey}`입니다. 복구에는 공백 아닌 키가 필수입니다. 삭제는 ACTIVE DB가 있으면 이번 중단 작업이 만든 `stopped/{projectId}/{operationId}.dump`만 받고, 만드는 중(CREATING)인 DB만 있으면 키 없이 지웁니다. 복구의 앱 경계는 `stopped/{projectId}/` 또는 이전 `backup/{projectId}/`로 확인합니다. 새 백업은 공개 DB 우선, 공개 전이면 테스트 DB입니다.
- 성공 204, 입력 누락 400 ERR-COMMON-01, 앱 없음 404 ERR-PROJ-01, 작업 불일치 409 ERR-SVC-01입니다. 외부 실패·미반영은 성공 응답으로 숨기지 않습니다. 운영 관리가 열린 작업을 재시도합니다.
- 앞 단계가 아직 반영되지 않아 다시 부르면 되는 대기는 409 ERR-SVC-05이고 `fields`의 `state`에 이유를 담습니다(S15P31A406-501). INT-09는 확인용 배포가 진행 중일 때(「확인용 배포 종료를 기다립니다」)와 Argo CD가 실행 정지(replicas 0)를 아직 반영하지 않았을 때(「실행 정지가 아직 반영되지 않았습니다」), INT-12는 Argo CD가 앱 Application을 아직 지우는 중일 때(「Argo CD가 앱 자원을 아직 제거하고 있습니다」)와 Namespace가 아직 지워지는 중일 때(「앱 Namespace 삭제가 아직 끝나지 않았습니다」)입니다. 배포 플랫폼은 WARN 한 줄(경로·이유, 스택 없음)만 남기고, 운영 관리는 그 단계를 WARN 한 줄로 남긴 뒤 지금처럼 다시 시도합니다. ECR·Argo CD·클러스터 조회 실패, 백업 검증 실패, 설정 오류 같은 진짜 실패는 지금처럼 500 ERR-COMMON-05(서버 로그 ERROR·traceId)나 502이고, 운영 관리도 ERROR와 스택으로 남깁니다.
- INT-03 실행 변경·INT-05 심사 취소 본문에 `operationId`를 추가합니다. 진행 중 작업이 있으면 시작 ID를 요구하고 검증합니다. 작업이 없는 이전 호출 계약만 ID 생략을 허용합니다.
- 최종 삭제는 이관 저장소·다른 앱의 이미지 참조를 보존합니다. 앱 빌드·Jenkins Job·배포 정의·설정·Namespace·남은 DB·역할·Pod Identity·GitLab·ECR·S3 백업·정적 파일·썸네일의 전용 자원을 정리합니다. S3는 객체 버전·삭제 마커까지 제거합니다.
- 운영 관리 LC-03은 `DELETE /api/v1/admin/services/{projectId}`, 관리자·사유 필수·중단 앱 대상·202 DISPOSE입니다. `allowedActions`에 DELETE가 추가됩니다. OPS-07은 DB 복원과 동일 digest 기동을 포함하는 중단 복구이며, 신규 삭제 앱은 복구할 수 없습니다. 이전 LC-04는 과거 비활성 앱의 복구 기한만 유지합니다.

## Lifecycle 안전성 보완(2026-11-04, ADR 0051)

- OPS-09의 `lifecycleHalted.gapDates`는 접속 0인 날짜가 아니라 수집 점검 실패·5분 초과 점검 누락일입니다. 최초 점검 이전 날짜는 제외하고, 미초기화는 오늘을 불확실일로 반환합니다. 조회 실패는 기존대로 halted/gapDates=null입니다. 화면은 보류 원인을 표시합니다.
- OPS-12 담당 변경은 STOPPED도 허용하고 진행 중 작업은 계속 거절합니다. OPS-07은 DB 복원 → 승인 권한 복구 → 실행 재개 → 헬스 확인 순서이며 실제 공용 DB·Athena·S3 접속 수단도 실행 전에 맞춥니다. 일시적인 내부 앱 잠금 충돌(409 ERR-SVC-05)은 복원 대기이고, 만료된 작업 ID(409 ERR-SVC-01)는 거절합니다.
- APR-03에서 기존 앱 DB를 사용하는 앱이 앱 전용 DB를 해제한 요청은 400 ERR-COMMON-01(`fields.dataSourceIds`)로 거절합니다. 테스트 DB를 그대로 공개하지 않습니다.
- PROJ-09는 Lifecycle과 같은 전용 리소스 정리를 사용합니다. PENDING 요청은 CANCELED로 종료하고 PROMOTING·롤백·진행 중 Lifecycle 작업은 거절합니다. 백업·ECR·DB·접속 수단도 제거하고 PURGED로 감사 기록을 남깁니다. 다른 앱의 참조는 보존합니다.
- ENV-02~04는 Lifecycle 작업 중 409 ERR-SVC-01입니다. 중단 중 환경 변수 변경은 실행을 켜지 않고, 실제로 다시 뜬 환경이 없으면 runningEnvs=[]입니다.
- 새 사용자 API·MCP 도구는 없습니다. 기존 내부 실행 제어 API는 `@McpExcluded`를 유지하며 요청·응답 형식 변경은 없습니다.
