package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.global.response.ErrorResponse
import kr.co.gscode.management.global.response.PageResponse
import kr.co.gscode.management.lifecycle.domain.Stage
import kr.co.gscode.management.lifecycle.dto.ActorResponse
import kr.co.gscode.management.lifecycle.dto.LifecycleEventItem
import kr.co.gscode.management.lifecycle.dto.LifecycleListItem
import kr.co.gscode.management.lifecycle.repository.AppRuntimeRepository
import kr.co.gscode.management.lifecycle.repository.LifecycleEventRepository
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.repository.MemberRepository
import kr.co.gscode.management.member.service.CurrentMemberService
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate

/** 정리 화면의 조회: 정리 현황(LC-01)과 처리 이력(OPS-11). 관리자와 승인자가 봅니다. */
@Service
@Transactional(readOnly = true)
class LifecycleQueryService(
    private val currentMemberService: CurrentMemberService,
    private val lifecycleStateRepository: LifecycleStateRepository,
    private val appRuntimeRepository: AppRuntimeRepository,
    private val lifecycleEventRepository: LifecycleEventRepository,
    private val memberRepository: MemberRepository,
    private val clock: Clock,
) {
    /**
     * 정리 단계에 있는 앱을 남은 일수 적은 순으로 돌려줍니다(LC-01, 기능 명세서 9.3.13). 폐기는 폐기일 최신순입니다.
     *
     * @param stage 비활성·중지·보관·폐기 중 하나
     * @param page 1부터 시작하는 페이지 번호
     * @throws BusinessException 관리자가 아닐 때 (403, ERR-COMMON-03). 토큰이 관리자여도 DB의 지금 역할이 관리자가 아니면 거절, 정리 단계가 아닌 값일 때 (400, ERR-COMMON-01)
     */
    fun list(
        stage: Stage,
        page: Int,
        size: Int,
    ): PageResponse<LifecycleListItem> {
        currentMemberService.requireRole(MemberRole.ADMIN)
        if (stage == Stage.ACTIVE) {
            throw BusinessException(
                ErrorCode.INVALID_REQUEST,
                listOf(ErrorResponse.FieldError("stage", "INACTIVE·STOPPED·ARCHIVED·DISPOSED 중 하나")),
            )
        }
        val today = LocalDate.now(clock)
        val states = lifecycleStateRepository.findByStage(stage, today, (page - 1).toLong() * size, size)
        val apps = appRuntimeRepository.findSummaries(states.map { it.appId }).associateBy { it.runtime.appId }
        val actors =
            memberRepository
                .findAllById(states.mapNotNull { it.currentOperation?.actorId })
                .associate { checkNotNull(it.id) to ActorResponse(checkNotNull(it.id), it.name) }
        val items =
            states.map { state ->
                LifecycleListItem.of(checkNotNull(apps[state.appId]), state, state.currentOperation?.actorId?.let(actors::get), today)
            }
        return PageResponse(items, page, lifecycleStateRepository.countByStage(stage, today))
    }

    /**
     * 앱의 처리 이력을 최신순으로 돌려줍니다(OPS-11, 기능 명세서 9.1.3).
     *
     * @param page 1부터 시작하는 페이지 번호
     * @throws BusinessException 관리자가 아닐 때 (403, ERR-COMMON-03). 토큰이 관리자여도 DB의 지금 역할이 관리자가 아니면 거절, 앱이 없을 때 (404, ERR-PROJ-01)
     */
    fun events(
        projectId: Long,
        page: Int,
        size: Int,
    ): PageResponse<LifecycleEventItem> {
        currentMemberService.requireRole(MemberRole.ADMIN)
        appRuntimeRepository.find(projectId) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
        val result = lifecycleEventRepository.findByAppId(projectId, PageRequest.of(page - 1, size, Sort.by(Sort.Order.desc("id"))))
        return PageResponse(result.content.map(LifecycleEventItem::from), page, result.totalElements)
    }
}
