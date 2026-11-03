package kr.co.gscode.management.rule.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import kr.co.gscode.management.global.response.ApiResponse
import kr.co.gscode.management.rule.dto.RuleOverviewResponse
import kr.co.gscode.management.rule.service.RuleAdminService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@Tag(name = "개발 규칙", description = "get_rules·get_rule이 돌려주는 지금 개발 규칙 조회(배포 확인용)")
@RestController
@RequestMapping("/api/v1/admin/rules")
class RuleAdminController(
    private val ruleAdminService: RuleAdminService,
) {
    @Operation(
        summary = "OPS-14 지금 개발 규칙",
        description =
            "권한: 관리자. master CI가 S3 rules/에 올린 지금 규칙의 목록과 원문, 올린 커밋과 시각입니다(ADR 0040). " +
                "규칙은 플랫폼 Git 저장소에서 고치며 이 API는 조회만 합니다. 아직 올리지 않았으면 uploaded false, rules 빈 목록입니다. " +
                "저장소 장애는 502 ERR-COMMON-07.",
    )
    @GetMapping
    fun overview(): ApiResponse<RuleOverviewResponse> = ApiResponse(ruleAdminService.overview())
}
