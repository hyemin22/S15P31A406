package kr.co.gscode.deployment.mcp

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.env.Environment
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.util.UriUtils
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.http.HttpClient
import java.time.Duration

/**
 * MCP 도구 호출을 같은 REST API 호출로 바꿔 실행합니다. 요청한 사람의 인증 헤더를 그대로 넘기므로 권한·검증·오류가 API와 같습니다.
 * API 주소는 `gscode.mcp.api-base-url`이고, 비우면 이 서버(`http://localhost:<포트>`)를 부릅니다. MCP를 다른 서버로 옮겨도 주소만 바꾸면 됩니다.
 */
@Component
class McpToolExecutor(
    private val jsonMapper: JsonMapper,
    private val environment: Environment,
    @Value("\${gscode.mcp.api-base-url:}") private val apiBaseUrl: String,
    restClientBuilder: RestClient.Builder = RestClient.builder(),
) {
    private val responses = McpResponsePolicy(jsonMapper)
    private val log = LoggerFactory.getLogger(javaClass)
    private val restClient =
        restClientBuilder
            // HttpURLConnection 기반 팩토리는 PATCH를 보내지 못하므로 JDK HttpClient를 씁니다.
            .requestFactory(
                JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()).apply {
                    setReadTimeout(Duration.ofSeconds(30))
                },
            ).build()

    fun call(
        tool: McpToolDefinition,
        arguments: JsonNode,
        forwardedHeaders: Map<String, String>,
    ): McpToolResult {
        val missing = tool.inputs.filter { it.required && arguments.path(it.name).isMissingOrNull() }.map { it.name }
        if (missing.isNotEmpty()) {
            return responses.error(
                "ERR-COMMON-01",
                "필수 입력이 없습니다: ${missing.joinToString()}",
                "도구 입력 스키마의 필수 값을 채워 다시 요청하세요.",
                false,
            )
        }
        val unknown = arguments.propertyNames().filter { name -> tool.inputs.none { it.name == name } }
        if (unknown.isNotEmpty()) {
            return responses.error(
                "ERR-COMMON-01",
                "알 수 없는 입력입니다: ${unknown.joinToString()}",
                "도구 입력 스키마에 없는 필드를 빼세요.",
                false,
            )
        }

        val uri = baseUrl() + path(tool, arguments) + query(tool, arguments)
        val body = body(tool, arguments)
        return try {
            restClient
                .method(tool.httpMethod)
                .uri(java.net.URI.create(uri))
                .headers { headers ->
                    forwardedHeaders.forEach { (name, value) -> headers.set(name, value) }
                    headers.set(CLIENT_HEADER, CLIENT_MCP)
                }.apply { if (body != null) contentType(MediaType.APPLICATION_JSON).body(jsonMapper.writeValueAsString(body)) }
                .accept(MediaType.APPLICATION_JSON)
                .exchange { _, response ->
                    val text = response.bodyTo(String::class.java).orEmpty()
                    toResult(response.statusCode.value(), text, tool, arguments)
                }
        } catch (e: RestClientException) {
            log.warn("MCP API 통신 실패. tool={} exception={}", tool.name, e.javaClass.simpleName)
            responses.error("ERR-COMMON-07", "플랫폼 API 응답을 확인하지 못했습니다.", failureHint(tool), tool.annotation.readOnly, portalUrl(arguments))
        }
    }

    /** API 응답을 도구 결과로 바꿉니다. 오류면 API의 오류 코드와 메시지를 그대로 알려 줍니다. */
    private fun toResult(
        status: Int,
        text: String,
        tool: McpToolDefinition,
        arguments: JsonNode,
    ): McpToolResult {
        val json = text.takeIf { it.isNotBlank() }?.let { runCatching { jsonMapper.readTree(it) }.getOrNull() }
        if (status >= 400) {
            val error = json?.path("error")
            val originalCode = error?.path("code")?.asString("")?.ifBlank { null }
            val code = if (status == 501 || originalCode == "ERR-COMMON-04") "ERR-MCP-02" else originalCode ?: "ERR-COMMON-05"
            val message = error?.path("message")?.asString("")?.ifBlank { null } ?: "요청을 처리하지 못했습니다(HTTP $status)."
            val codeHint = CODE_HINTS[code]
            val hint =
                when {
                    codeHint != null -> codeHint
                    status == 401 -> "AI 도구 연결을 다시 로그인한 뒤 요청하세요."
                    status == 403 -> "현재 사용자의 권한과 프로젝트 담당자를 확인하세요. 포털에서도 같은 권한이 필요합니다."
                    status == 400 -> "입력값과 도구 스키마를 확인해 잘못된 값을 수정하세요."
                    else -> failureHint(tool)
                }
            return responses.error(
                code,
                message,
                hint,
                tool.annotation.readOnly && status >= 500 && code != "ERR-MCP-02" && codeHint == null,
                portalUrl(arguments),
                fields = error?.path("fields"),
            )
        }
        if (json == null) return McpToolResult(isError = false, text = "완료했습니다.", structured = null)
        return responses.success(json, tool.annotation.truncatedHint.ifBlank { null })
    }

    private fun failureHint(tool: McpToolDefinition): String =
        if (tool.annotation.readOnly) {
            "잠시 후 조회하거나 포털에서 상태를 확인하세요. 규칙 조회 실패를 규칙 없음으로 해석하지 마세요."
        } else {
            "자동으로 재요청하지 마세요. get_my_dashboard와 get_project로 처리 여부를 먼저 확인하고, 공개 요청이 있으면 get_publish_request로 조회하세요. 확인 후 포털의 해당 앱에서 이어서 진행하세요."
        }

    private fun portalUrl(arguments: JsonNode): String {
        val portal = environment.getProperty("gscode.mcp.portal-url", "https://localhost:5173").trimEnd('/')
        return if (arguments.path("projectId").isIntegralNumber) "$portal/apps/${arguments.path("projectId").asLong()}" else "$portal/"
    }

    private fun baseUrl(): String =
        apiBaseUrl.trimEnd('/').ifBlank {
            val port = environment.getProperty("local.server.port") ?: environment.getProperty("server.port", "8080")
            "http://localhost:$port"
        }

    private fun path(
        tool: McpToolDefinition,
        arguments: JsonNode,
    ): String =
        tool.inputs
            .filter { it.location == McpInput.Location.PATH }
            .fold(tool.path) { path, input ->
                path.replace("{${input.name}}", UriUtils.encodePathSegment(scalar(arguments.path(input.name)), Charsets.UTF_8))
            }

    /** 쿼리 파라미터입니다. 여러 값은 쉼표로 이어 보냅니다(예: `status=OPERATING,STOPPED`). */
    private fun query(
        tool: McpToolDefinition,
        arguments: JsonNode,
    ): String {
        val pairs =
            tool.inputs
                .filter { it.location == McpInput.Location.QUERY && !arguments.path(it.name).isMissingOrNull() }
                .map { input ->
                    val node = arguments.path(input.name)
                    val value = if (node.isArray) node.values().joinToString(",") { scalar(it) } else scalar(node)
                    "${input.name}=${UriUtils.encodeQueryParam(value, Charsets.UTF_8)}"
                }
        return if (pairs.isEmpty()) "" else "?" + pairs.joinToString("&")
    }

    private fun body(
        tool: McpToolDefinition,
        arguments: JsonNode,
    ): JsonNode? {
        val fields = tool.inputs.filter { it.location == McpInput.Location.BODY }
        if (fields.isEmpty()) return null
        val body = jsonMapper.createObjectNode()
        fields.forEach { input -> arguments.get(input.name)?.let { body.set(input.name, it) } }
        return body
    }

    private fun scalar(node: JsonNode): String = if (node.isString) node.stringValue() else node.toString()

    private fun JsonNode.isMissingOrNull() = isMissingNode || isNull

    companion object {
        /** 다시 불러도 같거나 다른 도구를 먼저 불러야 하는 오류의 안내입니다. 이 오류는 다시 시도할 수 없다고 알립니다. */
        private val CODE_HINTS =
            mapOf(
                // 첫 규칙 묶음을 발행하기 전이면 다시 불러도 같으므로 관리자 문의로 안내합니다.
                "ERR-RULE-06" to "관리자가 첫 개발 규칙 묶음을 발행하기 전입니다. 다시 부르지 말고 사용자에게 관리자에게 문의하라고 안내하세요.",
                // 썸네일 자동 촬영(PROJ-15)은 꺼진 서버, 확인용 배포 없음, 1분 안 연속 요청을 거절합니다.
                "ERR-PROJ-11" to
                    "이 서버는 화면 자동 촬영이 꺼져 있습니다. " +
                    "다시 부르지 말고 사용자에게 포털의 앱 상세에서 썸네일을 직접 올리거나 관리자에게 문의하라고 안내하세요.",
                "ERR-PROJ-12" to
                    "확인용 배포가 아직 없습니다. " +
                    "사용자 동의를 받아 request_dev_deploy로 확인용 배포를 하고 get_pipeline_status가 성공이면 다시 요청하세요.",
                "ERR-PROJ-13" to
                    "방금 이 앱의 촬영을 요청해 진행 중입니다. 다시 부르지 말고 1~2분 뒤 get_project의 thumbnailUrl이 바뀌었는지 확인하세요.",
                // 공개 범위의 사용자 확인(SCOPE-02)은 이름·사번 대입을 막으려고 회원마다 1분 횟수를 제한합니다(S15P31A406-428).
                "ERR-SCOPE-01" to
                    "사용자 확인 한도(1분 10번)를 넘었습니다. 이름이나 사번을 바꿔 가며 다시 부르지 말고, " +
                    "사용자에게 고를 사람의 이름과 사번을 정확히 확인받은 뒤 1분 뒤에 다시 부르세요.",
                // 앱 로그(LOG-01)는 정적 앱·배포 없는 환경·로그 저장소가 없는 서버에서 다시 불러도 같습니다.
                "ERR-LOG-01" to "정적 앱은 서버 로그가 없습니다. 다시 부르지 말고 브라우저 개발자 도구의 콘솔 오류를 사용자에게 물어보세요.",
                "ERR-LOG-02" to
                    "그 환경에 배포한 이미지가 없습니다. 확인용은 request_dev_deploy로 배포한 뒤, 공개는 공개 승인 뒤에 다시 부르세요. " +
                    "빌드가 실패했으면 get_failure_reason과 get_build_logs를 보세요.",
                "ERR-LOG-03" to "이 서버에는 로그 저장소가 연결되지 않았습니다(로컬 등). 다시 부르지 말고 사용자에게 관리자에게 문의하라고 안내하세요.",
                // 앱 전용 DB(DEP-01 appDatabase)는 공간·앱 타입·공개 DB·서버 설정이 바뀌기 전에는 다시 불러도 같습니다(ADR 0035).
                "ERR-ADB-01" to "앱 DB 공간이 부족해 테스트 DB를 만들 수 없습니다. 다시 부르지 말고 사용자에게 관리자에게 문의하라고 안내하세요.",
                "ERR-ADB-09" to "앱 전용 DB는 백엔드가 있는 앱만 쓸 수 있습니다. appDatabase를 빼고 다시 요청할지 사용자에게 물어보세요.",
                "ERR-ADB-10" to "공개 DB가 있는 앱은 앱 전용 DB를 끌 수 없습니다. appDatabase를 빼고 다시 요청할지 사용자에게 물어보세요.",
                "ERR-ADB-11" to "이 서버는 앱 전용 DB가 준비되지 않았습니다. 다시 부르지 말고 사용자에게 관리자에게 문의하라고 안내하세요.",
                // 공개 요청 보안 검사(DEP-02, ADR 0044)는 기획서나 판정이 바뀌기 전에는 다시 불러도 같습니다.
                "ERR-RAG-04" to
                    "저장소에 PLAN.md가 없습니다. 다시 부르지 말고 사용자와 기획서를 정리해 PLAN.md로 커밋한 뒤, " +
                    "사용자 동의를 받아 확인용 배포부터 다시 하라고 안내하세요.",
                "ERR-RAG-05" to
                    "보안 검사에서 FAIL이 나와 공개 요청을 받지 않았습니다. error.fields의 기능별 설명·수정 제안·근거를 사용자에게 그대로 보여 주고, " +
                    "고칠 범위를 확인받아 기획과 코드를 고친 뒤 확인용 배포부터 다시 하세요. 같은 버전으로 다시 부르지 마세요.",
                "ERR-RAG-06" to
                    "판정 LLM이 없거나 실패해 검사하지 못했고 공개 요청은 저장되지 않았습니다. " +
                    "잠시 뒤 사용자 동의를 받아 한 번만 다시 요청하고, 또 실패하면 관리자에게 문의하라고 안내하세요.",
                // 저장소 만들기(PROJ-04·REPO-01)는 실패하면 되돌리므로, GitLab의 다른 저장소와 겹쳤을 때 한 번은 다시 해 볼 수 있습니다.
                "ERR-REPO-04" to
                    "프로젝트 이름·도메인 문제가 아니라 GitLab 그룹의 다른 저장소와 이름이나 경로가 겹친 것이며, 이번 요청은 반영되지 않았습니다. " +
                    "잠시 뒤 사용자 동의를 받아 같은 요청을 한 번만 다시 하고, 또 실패하면 관리자에게 문의하라고 안내하세요.",
            )

        /** API로 넘길 요청 헤더입니다. 운영은 Bearer 토큰, local 프로필은 임시 회원 헤더(`X-Member-Id`)를 씁니다. */
        val FORWARDED_HEADERS = listOf(HttpHeaders.AUTHORIZATION, "X-Member-Id")

        /** MCP 도구가 부른 API 요청에 붙이는 헤더입니다. 문의 접수(INQ-01)가 접수 경로(`MCP`)를 남길 때 씁니다. 권한 판단에는 쓰지 않습니다. */
        const val CLIENT_HEADER = "X-GSCode-Client"
        const val CLIENT_MCP = "mcp"
    }
}

/** 도구 실행 결과입니다. [structured]는 API가 돌려준 JSON 본문입니다. */
data class McpToolResult(
    val isError: Boolean,
    val text: String,
    val structured: JsonNode?,
) {
    companion object {
        fun error(message: String) = McpToolResult(isError = true, text = message, structured = null)
    }
}
