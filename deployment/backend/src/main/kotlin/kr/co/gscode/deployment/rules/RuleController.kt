package kr.co.gscode.deployment.rules

import io.swagger.v3.oas.annotations.media.Schema
import kr.co.gscode.common.rules.RuleResponse
import kr.co.gscode.common.rules.RulesResponse
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpApi
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/rules")
class RuleController(
    private val service: RuleService,
    private val member: CurrentMemberProvider,
) {
    @McpApi(
        name = "get_rules",
        apiId = "RULE-01",
        readOnly = true,
        description =
            "기획을 확정하기 전과 코드를 쓰기 전에 먼저 불러 앱 형태(frontend/fullstack)의 지금 규칙 요약을 받습니다. " +
                "원문이 필요하면 규칙 ID로 get_rule을 부릅니다. " +
                "조회 실패를 규칙 없음으로 해석하지 않습니다. " +
                "ERR-RULE-06은 플랫폼에 규칙이 아직 올라가지 않았다는 뜻이니 다시 부르지 말고 관리자에게 문의하라고 안내합니다.",
    )
    @GetMapping
    fun list(
        @RequestParam projectType: String,
    ): ApiResponse<RulesResponse> {
        member.currentMemberId()
        return ApiResponse(service.list(projectType))
    }

    @McpApi(
        name = "get_rule",
        apiId = "RULE-02",
        readOnly = true,
        description = "get_rules가 준 규칙 ID로 지금 규칙의 원문·예시·고치는 방법을 받습니다. 탐지 방법은 제공하지 않습니다.",
    )
    @GetMapping("/{ruleId}")
    fun get(
        @PathVariable ruleId: String,
        @Schema(description = "이전 플러그인 호환용입니다. 규칙 버전은 없어져(ADR 0040) 값을 넘겨도 무시하고 지금 규칙을 돌려줍니다.")
        @RequestParam(required = false)
        @Suppress("UNUSED_PARAMETER")
        policySetVersion: String?,
    ): ApiResponse<RuleResponse> {
        member.currentMemberId()
        return ApiResponse(service.get(ruleId))
    }
}
