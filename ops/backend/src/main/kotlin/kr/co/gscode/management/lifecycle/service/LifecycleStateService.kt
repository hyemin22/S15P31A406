package kr.co.gscode.management.lifecycle.service

import kr.co.gscode.management.lifecycle.domain.LifecycleState
import kr.co.gscode.management.lifecycle.domain.StageCounts
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

/**
 * 앱의 파생 상태(비활성·심사 중·진행 중 작업·정리 단계)를 조회한다.
 * 관측 쪽 API(OPS-01·09·10)와 정리 쪽 API·배치가 모두 이 결과를 쓴다.
 */
@Service
@Transactional(readOnly = true)
class LifecycleStateService(
    private val lifecycleStateRepository: LifecycleStateRepository,
) {
    /** 오늘 접속까지 포함해 자동 중단을 막을 최근 접속이 있는지 확인한다. */
    fun hasRecentAccess(
        appId: Long,
        today: LocalDate,
    ): Boolean = lifecycleStateRepository.hasRecentAccess(appId, today)

    /**
     * 앱 하나의 파생 상태를 조회한다.
     *
     * @param appId 앱 ID
     * @param today KST 기준 오늘
     * @return 파생 상태. 앱이 없으면 null
     */
    fun find(
        appId: Long,
        today: LocalDate,
    ): LifecycleState? = lifecycleStateRepository.findByAppIds(listOf(appId), today).firstOrNull()

    /**
     * 여러 앱의 파생 상태를 한 번에 조회한다. 목록 화면에서 현재 페이지의 앱을 채울 때 쓴다.
     *
     * @param appIds 앱 ID
     * @param today KST 기준 오늘
     * @return 앱 ID별 파생 상태. 없는 ID는 빠짐
     */
    fun findAll(
        appIds: Collection<Long>,
        today: LocalDate,
    ): Map<Long, LifecycleState> = lifecycleStateRepository.findByAppIds(appIds, today).associateBy { it.appId }

    /**
     * 정리 단계별 앱 수를 센다. 운영 현황 요약(OPS-09)의 카드 숫자에 쓴다.
     *
     * @param today KST 기준 오늘
     * @return 단계별 앱 수
     */
    fun countStages(today: LocalDate): StageCounts = lifecycleStateRepository.countStages(today)
}
