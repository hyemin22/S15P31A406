package kr.co.gscode.deployment.mcp

/**
 * 이 API를 MCP 도구로도 엽니다([ADR 0019](docs/wiki/02-architecture/adr/0019-mcp-tools-from-rest-api.md)).
 * 도구의 입력 스키마는 메서드의 `@PathVariable`·`@RequestParam`·`@RequestBody`에서 만들고, 호출하면 같은 API를 같은 토큰으로 부릅니다.
 *
 * 현업자가 부를 수 있는 `/api/v1/` API는 모두 이 표시를 달거나 [McpExcluded]로 이유를 적어야 합니다(`McpCoverageTest`가 확인).
 * [name]은 API 명세(`docs/wiki/02-architecture/api-spec.md`)의 [apiId] 행 MCP Tool 칸과 같아야 합니다.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class McpApi(
    /** 도구 이름입니다. 영문 소문자와 밑줄로 쓰고, 동사로 시작합니다(예: `create_project`). */
    val name: String,
    /** AI 도구가 언제 이 도구를 쓸지 판단할 설명입니다. */
    val description: String,
    /** API 명세의 ID입니다(예: `PROJ-04`). */
    val apiId: String,
    /** 아무것도 바꾸지 않는 조회 도구면 true입니다. */
    val readOnly: Boolean = false,
    /** 되돌릴 수 없게 지우거나 닫는 도구면 true입니다. AI 도구가 사용자에게 한 번 더 묻게 합니다. */
    val destructive: Boolean = false,
    /** 지원하는 AI 클라이언트가 호출마다 사용자 확인을 받게 하는 메타데이터입니다. */
    val requiresUserInteraction: Boolean = false,
    /** 응답이 MCP 크기 한도로 잘렸을 때(`truncated: true`) 결과에 `truncatedHint`로 덧붙일 안내입니다. 비우면 붙이지 않습니다. */
    val truncatedHint: String = "",
)

/** 이 API(또는 컨트롤러 전체)를 MCP 도구로 열지 않습니다. 현업자가 부를 수 없는 API(관리자·승인자 전용, 내부 연동)만 해당합니다. */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class McpExcluded(
    val reason: String,
)
