package kr.co.gscode.deployment.rules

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
            "기획을 확정하기 전과 코드를 쓰기 전에 먼저 불러 앱 형태(frontend/fullstack)의 규칙 요약과 버전을 받습니다. " +
                "원문이 필요하면 같은 policySetVersion으로 get_rule을 부릅니다. " +
                "조회 실패를 규칙 없음으로 해석하지 않습니다. " +
                "ERR-RULE-06은 관리자가 첫 규칙 묶음을 발행하기 전이라는 뜻이니 다시 부르지 말고 관리자에게 문의하라고 안내합니다.",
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
        description = "get_rules가 준 규칙 ID와 버전으로 원문·예시·고치는 방법을 받습니다. 탐지 방법은 제공하지 않습니다. 이전에 본 규칙은 같은 policySetVersion으로 조회합니다.",
    )
    @GetMapping("/{ruleId}")
    fun get(
        @PathVariable ruleId: String,
        @RequestParam(required = false) policySetVersion: String?,
    ): ApiResponse<RuleResponse> {
        member.currentMemberId()
        return ApiResponse(service.get(ruleId, policySetVersion))
    }
}
