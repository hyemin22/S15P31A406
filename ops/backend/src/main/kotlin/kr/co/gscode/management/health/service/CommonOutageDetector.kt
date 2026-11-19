package kr.co.gscode.management.health.service

import java.time.OffsetDateTime

/**
 * 헬스체크 회차마다 공통 경로 장애인지 판단합니다(기능 명세서 9.1.5, S15P31A406-602). 리더 인스턴스의 메모리에만 둡니다.
 *
 * 한 회차에 실패한 환경이 [CommonOutageProperties.minFailedTargets]개 이상이면서 [CommonOutageProperties.minFailedRatio] 이상이면
 * 공통 경로 장애 회차입니다. 그 뒤 [CommonOutageProperties.holdWindow] 동안 공통 경로 장애 회차가 다시 없으면 끝난 것으로 봅니다.
 * 리더가 바뀌면 새 리더는 처음부터 다시 판단합니다.
 */
class CommonOutageDetector(
    private val properties: CommonOutageProperties,
) {
    private var since: OffsetDateTime? = null
    private var lastSeenAt: OffsetDateTime? = null
    private var alerted = false

    /**
     * 이번 회차의 결과를 반영합니다.
     *
     * @param checked 검사한 환경 수(재시작 작업 중인 환경 제외)
     * @param failed 그중 실패한 환경 수
     * @param at 검사한 시각
     */
    fun observe(
        checked: Int,
        failed: Int,
        at: OffsetDateTime,
    ): Round {
        if (properties.enabled && isCommonFailure(checked, failed)) {
            if (since == null) since = at
            lastSeenAt = at
        }
        val start = since ?: return Round.Normal
        val last = checkNotNull(lastSeenAt)
        if (at.isBefore(last.plus(properties.holdWindow))) return Round.Grouping(start)
        val ended = Round.Ended(start, last, alerted)
        reset()
        return ended
    }

    /** 이번 장애의 공통 경로 장애 알림을 보내야 하면 true를 돌려주고 보낸 것으로 기록합니다. 같은 장애에는 한 번만 true입니다. */
    fun markAlerted(): Boolean {
        if (since == null || alerted) return false
        alerted = true
        return true
    }

    /** 리더가 아니게 되면 지웁니다. 다시 리더가 됐을 때 오래된 장애를 이어받지 않게 합니다. */
    fun reset() {
        since = null
        lastSeenAt = null
        alerted = false
    }

    private fun isCommonFailure(
        checked: Int,
        failed: Int,
    ): Boolean = checked > 0 && failed >= properties.minFailedTargets && failed >= checked * properties.minFailedRatio

    /** 회차 판단 결과입니다. */
    sealed interface Round {
        /** 공통 경로 장애가 아닙니다. 앱별로 알립니다. */
        data object Normal : Round

        /**
         * 공통 경로 장애 중입니다(묶는 시간 포함). 앱별 장애 알림을 보내지 않습니다.
         *
         * @property since 공통 경로 장애를 처음 본 회차의 시각
         */
        data class Grouping(
            val since: OffsetDateTime,
        ) : Round

        /**
         * 이번 회차에 공통 경로 장애가 끝났습니다. 이번 회차부터 앱별로 알립니다.
         *
         * @property since 공통 경로 장애를 처음 본 회차의 시각
         * @property lastSeenAt 공통 경로 장애를 마지막으로 본 회차의 시각
         * @property alerted 공통 경로 장애 알림을 보냈는지. 보냈을 때만 복구를 알립니다.
         */
        data class Ended(
            val since: OffsetDateTime,
            val lastSeenAt: OffsetDateTime,
            val alerted: Boolean,
        ) : Round
    }
}
