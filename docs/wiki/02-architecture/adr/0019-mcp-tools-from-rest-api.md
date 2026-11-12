# 0019. 현업자 API는 모두 MCP 도구로도 열고, 도구는 REST API에서 만든다

- 상태: 승인됨
- 날짜: 2026-10-21
- 결정자: 팀 OS
- 관련: MCP 서버 제공, 프로젝트 등록(기획 스킬), S15P31A406-155, [ADR 0018](0018-platform-owned-gitlab-repository.md)

## 배경

- 새 프로젝트는 포털 화면이 아니라 Codex·Claude Code의 기획 스킬(`gscode-plan`)이 MCP로 만듭니다. 포털의 새 앱 만들기 화면은 없애고, 버튼은 기획 스킬을 안내합니다.
- 현업자가 포털에서 할 수 있는 일은 AI 코딩 도구에서도 할 수 있어야 합니다. API를 추가할 때마다 MCP 도구를 따로 만들면 빠뜨리거나, 권한·검증이 API와 달라지기 쉽습니다.
- MCP 서버의 위치는 정하지 않은 상태였고(시스템 아키텍처 미결 사항), 플러그인은 Streamable HTTP(`/mcp`)와 Bearer 토큰으로 연결하도록 설정되어 있습니다.

## 검토한 선택지

1. **MCP 프로토콜을 직접 구현**: 의존성이 늘지 않습니다. `initialize`·`tools/list`·`tools/call`만 처리하면 되지만, 스펙 버전 변경과 인증(OAuth 보호 자원 메타데이터 등)을 직접 따라가야 합니다.
2. **Spring AI MCP 서버 + 서비스 메서드에 `@McpTool`**: Spring AI 방식 그대로입니다. 도구가 REST API를 거치지 않고 서비스를 바로 부르므로, 컨트롤러의 검증·보안 규칙과 달라질 수 있습니다.
3. **Spring AI MCP 서버 + REST API에서 도구 생성**: 프로토콜은 Spring AI가 처리하고, 도구는 컨트롤러 메서드에 단 `@McpApi`에서 만들어 같은 API를 같은 토큰으로 부릅니다.

## 결정

3번을 선택합니다.

- **위치·방식**: 배포 백엔드에 Spring AI MCP 서버(`spring-ai-starter-mcp-server-webmvc` 2.0.1, Spring Boot 4.1과 Jackson 3 지원)를 `/mcp`로 둡니다. 세션 없는 Stateless Streamable HTTP이고 SYNC 서버입니다.
- **도구 = API**: 현업자가 부를 수 있는 `/api/v1/` API 메서드에 `@McpApi(name, apiId, description, readOnly, destructive)`를 답니다. 입력 스키마는 `@PathVariable`·`@RequestParam`·`@RequestBody`에서 만들고(본문 필드는 최상위 입력으로 펼침, 필수는 `@NotBlank`·`@NotNull`·`@NotEmpty`), 설명은 `@Schema(description)`을 씁니다.
- **실행**: 도구를 부르면 같은 API를 HTTP로 부르고, 요청의 `Authorization`(local 프로필은 `X-Member-Id`) 헤더를 그대로 넘깁니다. 권한·검증·오류 코드가 API와 같고, 오류는 도구 오류(`isError`)에 `ERR-...` 코드와 메시지로 담습니다. API 주소(`gscode.mcp.api-base-url`)만 바꾸면 MCP를 다른 서버로 옮길 수 있습니다.
- **제외**: 현업자가 부를 수 없는 API(관리자·승인자 전용, 내부 연동)는 `@McpExcluded(reason)`을 답니다. 인증 서버(`auth/`)와 운영 관리(`ops/`)의 API는 이 결정의 범위 밖입니다.
- **규칙 강제**: `McpCoverageTest`가 `/api/v1/` API마다 `@McpApi` 또는 `@McpExcluded`가 있는지, 도구 이름이 [API 명세](../api-spec.md)의 MCP Tool 칸과 같은지 확인합니다. 새 API를 만들고 둘 중 하나를 빠뜨리거나 명세를 고치지 않으면 테스트가 실패합니다.
- **보안**: `/mcp`도 다른 API와 같은 보안 설정(Bearer 토큰)을 거칩니다. SDK가 처리하지 못한 요청의 500 응답과 읽지 못한 요청의 400 응답에 예외·스택 트레이스를 싣는 문제가 있어, `/mcp`의 5xx 본문은 JSON-RPC 내부 오류(-32603) 하나로, JSON-RPC 형식이 아닌 4xx 본문은 잘못된 요청(-32600) 하나로 바꿉니다(S15P31A406-577).

## 영향

- 배포 백엔드에 Spring AI BOM과 MCP Java SDK(Reactor 포함)가 들어갑니다. Jackson 2는 springdoc 때문에 이미 있으므로 새로 늘지 않습니다.
- 도구 이름은 API 명세가 원본이고 코드와 테스트가 맞춰 봅니다. 기획·배포 스킬은 이 이름을 씁니다.
- 지금은 플랫폼 액세스 토큰(15분)으로만 MCP를 부를 수 있습니다. 사용자가 토큰을 다루지 않도록 브라우저 동의(OAuth 2.1)로 연결하는 방식은 [ADR 0020](0020-mcp-oauth-browser-consent.md)에서 정합니다.
- 도구 호출은 API를 한 번 더 HTTP로 부르므로 요청마다 왕복 한 번이 늘어납니다.
- 삭제·이관은 MCP에서 제외하고 포털에서만 실행합니다(S15P31A406-169). 공개 배포 요청은 사용자 확인 메타데이터를 붙여 제공하고, 실패하면 접수 여부 확인 후 포털로 안내합니다. 개발 배포에는 destructiveHint를 표시합니다.
