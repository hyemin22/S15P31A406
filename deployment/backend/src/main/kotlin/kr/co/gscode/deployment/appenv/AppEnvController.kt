package kr.co.gscode.deployment.appenv

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.Valid
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpApi
import kr.co.gscode.deployment.mcp.McpExcluded
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * 앱 환경 변수·비밀정보(ENV-01~04)입니다. 포털은 ENV-01·02, AI 도구는 ENV-01·03·04를 씁니다.
 * 비밀정보 값은 AI 대화를 지나가면 안 되므로 비밀정보를 받는 ENV-02는 MCP로 열지 않고, MCP 쓰기 도구는 일반 값만 받습니다(ADR 0034).
 */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/env")
class AppEnvController(
    private val appEnvService: AppEnvService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** ENV-01 목록(비밀정보 값은 null) */
    @McpApi(
        name = "get_env_variables",
        apiId = "ENV-01",
        description =
            "앱 백엔드가 실행할 때 받는 환경 변수 목록을 봅니다. 비밀정보는 이름만 보이고 값은 null입니다(값을 다시 볼 수 없음). " +
                "코드에서 쓰는 환경 변수가 등록됐는지 확인할 때 씁니다. runningEnvs는 값을 바꾸면 다시 시작되는 환경입니다. 정적 앱은 ERR-ENV-01입니다.",
        readOnly = true,
    )
    @GetMapping
    fun list(
        @PathVariable projectId: Long,
    ): ApiResponse<AppEnvResponse> = ApiResponse(appEnvService.list(currentMemberProvider.currentMemberId(), projectId))

    /** ENV-02 등록·수정·삭제(포털) */
    @McpExcluded("비밀정보 값을 받으므로 AI 대화를 지나가지 않게 포털에서만 부릅니다. AI 도구는 일반 값만 받는 ENV-03·ENV-04를 씁니다.")
    @PatchMapping
    fun update(
        @PathVariable projectId: Long,
        @Valid @RequestBody request: UpdateAppEnvRequest,
    ): ApiResponse<AppEnvResponse> = ApiResponse(appEnvService.update(currentMemberProvider.currentMemberId(), projectId, request))

    /** ENV-03 일반 값 하나 등록·수정(MCP) */
    @McpApi(
        name = "set_env_variable",
        apiId = "ENV-03",
        description =
            "앱 백엔드의 일반 환경 변수(외부 API 주소, 기능 켜기 같은 비밀이 아닌 값) 하나를 등록하거나 고칩니다. 저장하면 확인용·공개 앱이 새 값으로 다시 시작됩니다. " +
                "비밀번호·API 키·토큰 같은 비밀정보는 이 도구로 넣지 말고 값을 묻지도 마세요. 코드는 환경 변수로 읽게 쓰고, " +
                "값은 사용자가 포털 앱 관리의 「환경 변수」에서 비밀정보로 직접 등록하라고 안내하세요. 비밀정보로 보이는 이름은 ERR-ENV-03입니다.",
    )
    @PutMapping("/{key}")
    fun set(
        @PathVariable projectId: Long,
        @PathVariable @Schema(description = "변수 이름. 대문자로 시작하고 대문자·숫자·밑줄만, 64자 이하") key: String,
        @Valid @RequestBody request: SetAppEnvValueRequest,
    ): ApiResponse<AppEnvResponse> =
        ApiResponse(appEnvService.setPlain(currentMemberProvider.currentMemberId(), projectId, key, request.value))

    /** ENV-04 변수 하나 삭제(멱등) */
    @McpApi(
        name = "delete_env_variable",
        apiId = "ENV-04",
        description =
            "앱 환경 변수 하나를 지웁니다. 일반 값과 비밀정보 모두 지울 수 있고, 지운 비밀정보는 되살릴 수 없습니다. " +
                "저장하면 확인용·공개 앱이 다시 시작되고 코드가 그 변수를 쓰면 시작에 실패할 수 있으니 사용자 동의를 받고 부르세요. 없는 이름이어도 성공합니다.",
        destructive = true,
    )
    @DeleteMapping("/{key}")
    fun delete(
        @PathVariable projectId: Long,
        @PathVariable @Schema(description = "지울 변수 이름") key: String,
    ): ApiResponse<AppEnvResponse> = ApiResponse(appEnvService.delete(currentMemberProvider.currentMemberId(), projectId, key))
}
