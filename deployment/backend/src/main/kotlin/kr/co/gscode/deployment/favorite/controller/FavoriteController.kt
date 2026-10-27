package kr.co.gscode.deployment.favorite.controller

import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import kr.co.gscode.deployment.favorite.dto.FavoriteProjectResponse
import kr.co.gscode.deployment.favorite.service.FavoriteService
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.response.PageResponse
import kr.co.gscode.deployment.mcp.McpApi
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** 로그인한 사람의 앱 즐겨찾기입니다. 경로에 회원 ID를 받지 않으므로 다른 사람의 즐겨찾기는 보거나 바꿀 수 없습니다. */
@RestController
@RequestMapping("/api/v1/favorites")
class FavoriteController(
    private val favoriteService: FavoriteService,
    private val currentMemberProvider: CurrentMemberProvider,
) {
    /** FAV-01 내 즐겨찾기 목록 */
    @McpApi(
        name = "list_favorite_projects",
        apiId = "FAV-01",
        description =
            "내가 즐겨찾기한 운영 중인 앱을 최근 30일 조회수가 많은 순(같으면 이름순)으로 봅니다. keyword로 이름·도메인을 찾습니다. " +
                "중지·보관·폐기된 앱은 보이지 않습니다.",
        readOnly = true,
    )
    @GetMapping
    fun list(
        @RequestParam(required = false) keyword: String?,
        @RequestParam(defaultValue = "1") @Min(1, message = "1 이상이어야 합니다.") page: Int,
        @RequestParam(defaultValue = "20") @Min(1, message = "1 이상이어야 합니다.") @Max(100, message = "100 이하여야 합니다.") size: Int,
    ): PageResponse<FavoriteProjectResponse> = favoriteService.list(currentMemberProvider.currentMemberId(), keyword, page, size)

    /** FAV-02 즐겨찾기 추가(멱등) */
    @McpApi(
        name = "add_favorite_project",
        apiId = "FAV-02",
        description = "운영 중인 앱을 내 즐겨찾기에 더합니다. 이미 즐겨찾기한 앱이어도 성공합니다. 배포 포털 사이드바의 즐겨찾기에 보입니다.",
    )
    @PutMapping("/{projectId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun add(
        @PathVariable projectId: Long,
    ) = favoriteService.add(currentMemberProvider.currentMemberId(), projectId)

    /** FAV-03 즐겨찾기 해제(멱등) */
    @McpApi(
        name = "remove_favorite_project",
        apiId = "FAV-03",
        description = "앱을 내 즐겨찾기에서 뺍니다. 즐겨찾기하지 않은 앱이어도 성공합니다. 다시 더하려면 add_favorite_project를 부릅니다.",
    )
    @DeleteMapping("/{projectId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun remove(
        @PathVariable projectId: Long,
    ) = favoriteService.remove(currentMemberProvider.currentMemberId(), projectId)
}
