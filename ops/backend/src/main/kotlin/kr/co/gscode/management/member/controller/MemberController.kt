package kr.co.gscode.management.member.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import kr.co.gscode.management.global.response.ApiResponse
import kr.co.gscode.management.member.dto.MemberSearchItem
import kr.co.gscode.management.member.service.MemberSearchService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@Tag(name = "회원", description = "담당 현업자 변경 후보 검색")
@RestController
@RequestMapping("/api/v1/admin/members")
class MemberController(
    private val memberSearchService: MemberSearchService,
) {
    @Operation(
        summary = "OPS-13 회원 검색",
        description =
            "권한: 관리자. 이름·사번·부서·이메일의 일부로 활동 중인 회원을 찾습니다(대소문자 무시, 퇴사자 제외). 이름순 최대 20명입니다. " +
                "검색어가 없거나 비었으면 400 ERR-COMMON-01.",
    )
    @GetMapping
    fun search(
        @RequestParam keyword: String,
    ): ApiResponse<List<MemberSearchItem>> = ApiResponse(memberSearchService.search(keyword))
}
