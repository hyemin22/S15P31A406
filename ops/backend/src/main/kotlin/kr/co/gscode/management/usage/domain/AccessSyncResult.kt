package kr.co.gscode.management.usage.domain

import java.time.LocalDate

/**
 * 접속 반영 결과입니다(기능 명세서 9.2.1). 정리(B)의 00:30 배치가 첫 단계로 받아, 현업자 알림·자동 중지를 할지 정합니다.
 *
 * @property success 접속 기록 테이블 조회와 `last_accessed_at` 갱신이 성공했는지
 * @property gapDates 최근 30일과 오늘의 수집 점검 실패·5분 초과 누락일. 조회 실패하면 빈 목록
 */
data class AccessSyncResult(
    val success: Boolean,
    val gapDates: List<LocalDate>,
) {
    /** 현업자 알림·자동 중지를 진행해도 되는지입니다. 성공하고 수집 공백일이 없을 때만 true입니다(0.5). */
    val autoCleanupAllowed: Boolean
        get() = success && gapDates.isEmpty()
}
