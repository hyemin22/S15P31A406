package kr.co.gscode.management.rule.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.validation.Valid
import kr.co.gscode.management.global.response.ApiResponse
import kr.co.gscode.management.rule.dto.RuleActivateRequest
import kr.co.gscode.management.rule.dto.RuleBundleResponse
import kr.co.gscode.management.rule.dto.RuleCurrentResponse
import kr.co.gscode.management.rule.dto.RuleDraftRequest
import kr.co.gscode.management.rule.dto.RuleOverviewResponse
import kr.co.gscode.management.rule.dto.RulePreviewResponse
import kr.co.gscode.management.rule.service.RuleAdminService
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

@Tag(name = "개발 규칙", description = "get_rules·get_rule이 돌려주는 개발 규칙 묶음의 조회, 미리보기, 발행, 되돌리기, 지우기")
@RestController
@RequestMapping("/api/v1/admin/rules")
class RuleAdminController(
    private val ruleAdminService: RuleAdminService,
) {
    @Operation(
        summary = "OPS-14 규칙 묶음 목록",
        description =
            "권한: 관리자. 지금 적용 중인 묶음 버전, 발행하면 붙을 Jenkins 검사 버전(latestCheckRef)과 자동 검사를 켤 수 있는 규칙, 올린 묶음 목록(최근 발행 순, 묶음마다 자동 검사 규칙)입니다. " +
                "첫 묶음을 발행하기 전(current.json 없음)은 currentVersion null, versions 빈 목록입니다. 저장소 장애는 502 ERR-COMMON-07.",
    )
    @GetMapping
    fun overview(): ApiResponse<RuleOverviewResponse> = ApiResponse(ruleAdminService.overview())

    @Operation(
        summary = "OPS-15 규칙 묶음 상세",
        description = "권한: 관리자. 묶음의 규칙 목록과 원문(source), 자동 검사 여부입니다. 없는 버전은 404 ERR-RULE-02.",
    )
    @GetMapping("/versions/{policySetVersion}")
    fun bundle(
        @PathVariable policySetVersion: String,
    ): ApiResponse<RuleBundleResponse> = ApiResponse(ruleAdminService.bundle(policySetVersion))

    @Operation(
        summary = "OPS-16 초안 미리보기",
        description =
            "권한: 관리자. 초안(남길 규칙 전체)을 발행과 같은 규칙으로 검증하고, AI가 받을 get_rules(앱 형태별)·get_rule 응답과 바뀐 점, 주의할 점을 줍니다. " +
                "저장하지 않습니다. 형식이 틀리거나 바꾼 규칙의 version을 올리지 않았으면 400 ERR-COMMON-01(fields의 field는 파일 경로).",
    )
    @PostMapping("/preview")
    fun preview(
        @Valid @RequestBody request: RuleDraftRequest,
    ): ApiResponse<RulePreviewResponse> = ApiResponse(ruleAdminService.preview(request))

    @Operation(
        summary = "OPS-17 규칙 묶음 발행",
        description =
            "권한: 관리자. 초안을 새 버전(서버가 정함, 예: policy-v1.1)으로 올리고 현재 버전으로 바꿉니다. 다음 배포 요청부터 적용됩니다. " +
                "검사 버전은 Jenkins가 지원하는 마지막 검사 버전이고, 머리말 auto_check: true 중 검사 구현이 있는 규칙만 자동 검사합니다. " +
                "자동 검사만 바꿔도 발행할 수 있습니다. " +
                "검증은 OPS-16과 같고, 바탕 묶음(baseVersion)이 지금 적용 중인 묶음이 아니면 409 ERR-RULE-04. " +
                "현재 버전이 없으면 baseVersion을 null로 보내 첫 묶음(올린 버전이 없으면 policy-v1.0)을 발행합니다.",
    )
    @PostMapping("/versions")
    @ResponseStatus(HttpStatus.CREATED)
    fun publish(
        @Valid @RequestBody request: RuleDraftRequest,
    ): ApiResponse<RuleCurrentResponse> = ApiResponse(ruleAdminService.publish(request))

    @Operation(
        summary = "OPS-18 현재 버전 바꾸기(되돌리기)",
        description = "권한: 관리자. 이미 올린 묶음을 현재 버전으로 다시 가리킵니다. 새 버전을 만들지 않습니다. 없는 버전은 404 ERR-RULE-02.",
    )
    @PutMapping("/current")
    fun activate(
        @Valid @RequestBody request: RuleActivateRequest,
    ): ApiResponse<RuleCurrentResponse> = ApiResponse(ruleAdminService.activate(request.policySetVersion))

    @Operation(
        summary = "OPS-19 지난 규칙 묶음 지우기",
        description =
            "권한: 관리자. 현재 버전이 아닌 묶음의 파일을 S3에서 지웁니다. 지운 버전은 목록·되돌리기·get_rule(그 버전 지정)에서 찾을 수 없고, " +
                "버전 이름은 다시 쓰지 않습니다. 현재 버전은 409 ERR-RULE-05, 없는 버전은 404 ERR-RULE-02.",
    )
    @DeleteMapping("/versions/{policySetVersion}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable policySetVersion: String,
    ) = ruleAdminService.delete(policySetVersion)
}
