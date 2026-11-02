package kr.co.gscode.deployment.favorite.service

import kr.co.gscode.deployment.accessscope.AppAccessScopeRepository
import kr.co.gscode.deployment.favorite.dto.FavoriteProjectResponse
import kr.co.gscode.deployment.favorite.repository.AppFavoriteRepository
import kr.co.gscode.deployment.global.config.ServiceAddressProperties
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.response.PageResponse
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.project.domain.AppStatus
import kr.co.gscode.deployment.project.repository.AppRepository
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * 앱 즐겨찾기(FAV-01~03). 회원마다 자기 즐겨찾기만 보고 바꿉니다.
 * 운영 중인 앱만 즐겨찾기에 더할 수 있고, 목록도 지금 운영 중인 앱만 보여 줍니다. 중지·보관된 앱의 즐겨찾기는 지우지 않고 숨겨 두었다가
 * 다시 운영하면 보여 주고, 폐기된 앱은 다시 운영되지 않으므로 계속 숨깁니다.
 * 공개 범위 밖 앱(S15P31A406-424)도 같은 방식으로 숨기고, 새로 더하려 하면 없는 앱처럼 ERR-PROJ-01입니다.
 */
@Service
@Transactional(readOnly = true)
class FavoriteService(
    private val favoriteRepository: AppFavoriteRepository,
    private val appRepository: AppRepository,
    private val memberRepository: MemberRepository,
    private val addresses: ServiceAddressProperties,
    private val accessScopes: AppAccessScopeRepository,
) {
    /** FAV-01 내 즐겨찾기 목록. 조회수가 많은 순이고, 같으면 이름순입니다. [keyword]는 이름·도메인에서 찾습니다. */
    fun list(
        memberId: Long,
        keyword: String?,
        page: Int,
        size: Int,
    ): PageResponse<FavoriteProjectResponse> {
        val pattern = likePattern(keyword)
        return PageResponse(
            data =
                favoriteRepository
                    .findOperating(memberId, pattern, size, (page - 1).toLong() * size)
                    .map { FavoriteProjectResponse.of(it, addresses) },
            page = page,
            totalCount = favoriteRepository.countOperating(memberId, pattern),
        )
    }

    /**
     * FAV-02 즐겨찾기 추가. 이미 즐겨찾기한 앱이면 그대로 둡니다. 없거나 폐기된 앱, 공개 범위 밖 앱은 ERR-PROJ-01,
     * 운영 중이 아닌 앱은 ERR-FAV-01입니다.
     */
    @Transactional
    fun add(
        memberId: Long,
        projectId: Long,
    ) {
        memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive } ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
        val app =
            appRepository
                .findByIdOrNull(projectId)
                ?.takeUnless { it.isDisposed }
                ?.takeIf { accessScopes.allowed(projectId, memberId) }
                ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        if (app.status != AppStatus.OPERATING) throw BusinessException(ErrorCode.FAVORITE_NOT_OPERATING)
        favoriteRepository.add(memberId, projectId)
    }

    /** FAV-03 즐겨찾기 해제. 즐겨찾기하지 않았거나 없는 앱이어도 성공입니다. 중지된 앱도 뺄 수 있게 앱 상태를 보지 않습니다. */
    @Transactional
    fun remove(
        memberId: Long,
        projectId: Long,
    ) = favoriteRepository.remove(memberId, projectId)

    /** [projectIds] 가운데 [memberId]가 즐겨찾기한 앱입니다. PROJ-01·02·07의 `favorite` 값을 정합니다. */
    fun favoriteIds(
        memberId: Long,
        projectIds: Collection<Long>,
    ): Set<Long> = favoriteRepository.findFavoriteAppIds(memberId, projectIds)

    /** PROJ-01과 같은 검색 규칙입니다. `%`·`_`도 글자 그대로 찾도록 `!`로 이스케이프합니다. */
    private fun likePattern(keyword: String?): String {
        val trimmed = keyword?.trim()?.lowercase().orEmpty()
        if (trimmed.isEmpty()) return "%"
        return "%" + trimmed.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"
    }
}
