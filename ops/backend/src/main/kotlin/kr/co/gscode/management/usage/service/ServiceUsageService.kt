package kr.co.gscode.management.usage.service

import kr.co.gscode.management.app.repository.AppRepository
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.service.CurrentMemberService
import kr.co.gscode.management.usage.domain.UsageRange
import kr.co.gscode.management.usage.dto.ServiceUsageResponse
import kr.co.gscode.management.usage.dto.UsageDayResponse
import kr.co.gscode.management.usage.repository.AppDailyAccessRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDate

/**
 * 앱 활용도를 조회합니다(OPS-05, 기능 명세서 9.2.2). 접속 기록 테이블에서 조회할 때 계산하고, 일별 값은 저장하지 않습니다.
 * 기간은 오늘(KST)을 포함한 N일이고, 접속이 없는 날도 0으로 채웁니다. 관리자·승인자의 접속은 질의에서 뺍니다.
 */
@Service
@Transactional(readOnly = true)
class ServiceUsageService(
    private val currentMemberService: CurrentMemberService,
    private val appRepository: AppRepository,
    private val appDailyAccessRepository: AppDailyAccessRepository,
    private val clock: Clock,
) {
    /**
     * 앱의 일별 사용자 수와 기간 사용자 수, 마지막 접속 시각을 조회한다.
     *
     * @param projectId 앱 ID
     * @param env 환경. null이면 DEV·PROD 합산
     * @param range 조회 범위
     * @return 활용도
     * @throws BusinessException 회원을 알 수 없을 때 (401, ERR-COMMON-02), 관리자·승인자가 아닐 때 (403, ERR-COMMON-03),
     *   앱이 없을 때 (404, ERR-PROJ-01)
     */
    fun usage(
        projectId: Long,
        env: AppEnv?,
        range: UsageRange,
    ): ServiceUsageResponse {
        currentMemberService.requireRole(MemberRole.ADMIN, MemberRole.REVIEWER)
        val app = appRepository.findById(projectId).orElse(null) ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)

        val to = LocalDate.now(clock)
        val from = to.minusDays(range.days - 1)
        val counts = appDailyAccessRepository.findDailyUserCounts(projectId, env, from, to)
        val days =
            generateSequence(from) { it.plusDays(1) }
                .takeWhile { !it.isAfter(to) }
                .map { UsageDayResponse(it, counts[it] ?: 0) }
                .toList()
        // 접속 기록은 100일만 남으므로, 기록이 없으면 배치가 갱신해 둔 앱의 마지막 접속(DEV·PROD 합산)을 씁니다.
        val lastAccessedAt = appDailyAccessRepository.findLastAccessedAt(projectId, env) ?: app.lastAccessedAt.takeIf { env == null }
        return ServiceUsageResponse(
            range = range.param,
            env = env,
            lastAccessedAt = lastAccessedAt,
            totalUsers = appDailyAccessRepository.countUsers(projectId, env, from, to),
            days = days,
        )
    }
}
