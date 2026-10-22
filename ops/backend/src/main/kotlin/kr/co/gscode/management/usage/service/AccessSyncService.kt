package kr.co.gscode.management.usage.service

import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.app.repository.AppRepository
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.repository.MemberRepository
import kr.co.gscode.management.notification.service.NotificationMessage
import kr.co.gscode.management.notification.service.NotificationRecipients
import kr.co.gscode.management.notification.service.NotificationSender
import kr.co.gscode.management.usage.client.AccessEventClient
import kr.co.gscode.management.usage.domain.AccessSyncResult
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate

/**
 * 접속 반영과 수집 공백일(기능 명세서 9.2.1). 정리(B)의 00:30 배치가 첫 단계로 [sync]를 부르고,
 * 운영 현황 요약(OPS-09)이 [gapDates]로 자동 정리 중단 여부를 보여 줍니다. 일별 결과는 저장하지 않고 매번 최근 30일을 다시 봅니다.
 */
@Service
class AccessSyncService(
    private val accessEventClient: AccessEventClient,
    private val appRepository: AppRepository,
    private val memberRepository: MemberRepository,
    private val notificationSender: NotificationSender,
    private val transactionTemplate: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * 최근 30일 접속으로 가동 중인 앱의 `last_accessed_at`을 더 클 때만 갱신하고, 수집 공백일을 구한다.
     * 실패하면 예외를 던지지 않고 실패 결과를 돌려주며, 관리자에게 `[접속 반영 실패]`를 보낸다.
     *
     * @param today KST 기준 오늘. 그 전날까지 30일을 본다.
     * @return 성공 여부와 수집 공백일
     */
    fun sync(today: LocalDate): AccessSyncResult =
        try {
            val excluded = excludedMemberIds()
            val lastAccess = accessEventClient.lastAccessByApp(firstDay(today), lastDay(today), excluded)
            transactionTemplate.executeWithoutResult {
                lastAccess.forEach { (appId, accessedAt) -> appRepository.updateLastAccessedAtIfLater(appId, accessedAt, RUNNING_STATUSES) }
            }
            AccessSyncResult(success = true, gapDates = gapDates(today, excluded))
        } catch (e: Exception) {
            log.error("접속 반영에 실패했습니다. 오늘 현업자 알림·자동 중지를 건너뜁니다. today={}", today, e)
            notifyFailure(today)
            AccessSyncResult(success = false, gapDates = emptyList())
        }

    /**
     * 최근 30일 중 플랫폼 전체 접속이 0인 날(수집 공백일)을 구한다.
     *
     * @param today KST 기준 오늘. 그 전날까지 30일을 본다.
     * @return 오래된 날부터 정렬한 공백일
     */
    fun gapDates(today: LocalDate): List<LocalDate> = gapDates(today, excludedMemberIds())

    private fun gapDates(
        today: LocalDate,
        excluded: Set<Long>,
    ): List<LocalDate> {
        val counts = accessEventClient.dailyVisitCounts(firstDay(today), lastDay(today), excluded)
        return generateSequence(firstDay(today)) { it.plusDays(1) }
            .takeWhile { !it.isAfter(lastDay(today)) }
            .filter { (counts[it] ?: 0L) == 0L }
            .toList()
    }

    // 관리자·승인자의 접속은 활용도·비활성 판정에서 뺍니다(9.2.1). 역할은 회원 테이블에서 읽어 질의 조건으로 넘깁니다.
    private fun excludedMemberIds(): Set<Long> = memberRepository.findAllByRoleIn(EXCLUDED_ROLES).mapNotNull { it.id }.toSet()

    private fun notifyFailure(today: LocalDate) {
        try {
            notificationSender.send(
                NotificationMessage(
                    title = FAILURE_TITLE,
                    content = "$today 접속 반영(최근 30일 마지막 접속 갱신)에 실패해 오늘 현업자 알림·자동 중지를 건너뜁니다. 원인은 서버 로그에 있습니다.",
                ),
                NotificationRecipients(admins = true),
            )
        } catch (e: Exception) {
            log.error("[접속 반영 실패] 알림을 보내지 못했습니다. today={}", today, e)
        }
    }

    private fun firstDay(today: LocalDate): LocalDate = today.minusDays(WINDOW_DAYS)

    private fun lastDay(today: LocalDate): LocalDate = today.minusDays(1)

    private companion object {
        /** 접속을 보는 기간(일). 오늘을 빼고 그 전 30일입니다. */
        const val WINDOW_DAYS = 30L
        const val FAILURE_TITLE = "[접속 반영 실패]"
        val RUNNING_STATUSES = listOf(AppStatus.DEVELOPING, AppStatus.OPERATING)
        val EXCLUDED_ROLES = listOf(MemberRole.ADMIN, MemberRole.REVIEWER)
    }
}
