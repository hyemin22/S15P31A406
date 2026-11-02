package kr.co.gscode.deployment.accessscope

import io.swagger.v3.oas.annotations.media.Schema
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import kr.co.gscode.deployment.mcp.McpApi
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/** 공개 요청(DEP-02)에서 공개 범위의 부서·사용자를 고를 때 쓰는 조회입니다(S15P31A406-418). 로그인한 사용자 누구나 부릅니다. */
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
            "공개 요청(request_release_deploy)의 공개 범위로 고를 수 있는 부서와 활동 중인 회원 수를 이름순으로 봅니다. " +
                "사용자가 말한 부서를 이 목록의 department 값 그대로 accessScope.departments에 넣습니다.",
        readOnly = true,
    )
    @GetMapping("/departments")
    fun departments(): ApiResponse<List<DepartmentResponse>> {
        currentMemberProvider.currentMemberId()
        return ApiResponse(accessScopeService.departments())
    }

    /** SCOPE-02 공개 범위 사용자 검색 */
    @McpApi(
        name = "search_members",
        apiId = "SCOPE-02",
        description =
            "공개 요청(request_release_deploy)의 공개 범위로 고를 활동 중인 사용자를 이름·부서·이메일로 찾습니다(이름순 최대 20명). " +
                "같은 이름이 여럿이면 부서·이메일을 사용자에게 보여 확인받고, 고른 memberId를 accessScope.memberIds에 넣습니다.",
        readOnly = true,
    )
    @GetMapping("/members")
    fun members(
        @Schema(description = "이름·부서·이메일의 일부(대소문자 무시)") @RequestParam keyword: String,
    ): ApiResponse<List<MemberCandidateResponse>> {
        currentMemberProvider.currentMemberId()
        return ApiResponse(accessScopeService.searchMembers(keyword))
    }
}
