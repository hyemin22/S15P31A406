package kr.co.gscode.deployment.accessscope

import io.swagger.v3.oas.annotations.media.Schema
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpApi
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * 공개 요청(DEP-02)에서 공개 범위의 부서·사용자를 고를 때 쓰는 조회입니다(S15P31A406-418). 로그인한 사용자 누구나 부릅니다.
 * 직원 정보를 모으지 못하도록 부서는 이름만, 사용자는 이름과 사번이 모두 맞는 한 명만 줍니다(S15P31A406-428).
 */
@RestController
@RequestMapping("/api/v1/access-scope")
class AccessScopeController(
    private val accessScopeService: AccessScopeService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** SCOPE-01 공개 범위 부서 목록 */
    @McpApi(
        name = "list_departments",
        apiId = "SCOPE-01",
        description =
            "공개 요청(request_release_deploy)의 공개 범위로 고를 수 있는 부서 이름을 이름순으로 봅니다. " +
                "사용자가 말한 부서를 이 목록의 department 값 그대로 accessScope.departments에 넣습니다.",
        readOnly = true,
    )
    @GetMapping("/departments")
    fun departments(): ApiResponse<List<DepartmentResponse>> {
        currentMemberProvider.currentMemberId()
        return ApiResponse(accessScopeService.departments())
    }

    /** SCOPE-02 공개 범위 사용자 확인 */
    @McpApi(
        name = "find_member",
        apiId = "SCOPE-02",
        description =
            "공개 요청(request_release_deploy)의 공개 범위로 고를 사용자를 사용자가 알려 준 이름과 사번으로 확인합니다. " +
                "둘 다 정확히 맞는 활동 중인 회원만 found: true와 memberId·이름·부서를 주고, 아니면 found: false입니다. " +
                "이름이나 사번을 짐작해 바꿔 가며 다시 부르지 말고, 찾지 못하면 사용자에게 이름과 사번을 다시 확인받습니다. " +
                "찾은 memberId를 accessScope.memberIds에 넣습니다.",
        readOnly = true,
    )
    @GetMapping("/member")
    fun member(
        @Schema(description = "이름(앞뒤 공백을 빼고 정확히 일치)") @RequestParam name: String,
        @Schema(description = "사번(앞뒤 공백을 빼고 정확히 일치, 영문 대소문자 무시)") @RequestParam employeeNo: String,
    ): ApiResponse<MemberLookupResponse> {
        val memberId = currentMemberProvider.currentMemberId()
        return ApiResponse(accessScopeService.findMember(memberId, name, employeeNo))
    }
}
