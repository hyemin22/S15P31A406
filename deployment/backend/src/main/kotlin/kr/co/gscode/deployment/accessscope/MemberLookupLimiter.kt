package kr.co.gscode.deployment.accessscope

import org.springframework.stereotype.Component
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap

/**
 * 공개 범위의 사용자 확인(SCOPE-02)을 회원마다 1분에 [LOOKUPS_PER_MINUTE]번까지만 받습니다(S15P31A406-428).
 * 이름·사번 조합을 바꿔 가며 대입하지 못하게 하는 pod 메모리의 간단한 제한입니다. pod가 여럿이면 pod마다 따로 셉니다.
 */
@Component
class MemberLookupLimiter(
    private val clock: Clock = Clock.systemUTC(),
) {
    private val windows = ConcurrentHashMap<Long, Window>()

    /** 이번 조회를 세고, 한도 안이면 true입니다. */
    fun tryAcquire(memberId: Long): Boolean {
        val minute = clock.millis() / 60_000
        if (windows.size > MAX_TRACKED) windows.entries.removeIf { it.value.minute < minute }
        val window =
            checkNotNull(
                windows.compute(memberId) { _, old ->
                    if (old?.minute == minute) Window(minute, old.count + 1) else Window(minute, 1)
                },
            )
        return window.count <= LOOKUPS_PER_MINUTE
    }

    private data class Window(
        val minute: Long,
        val count: Int,
    )

    companion object {
        const val LOOKUPS_PER_MINUTE = 10
        private const val MAX_TRACKED = 10_000
    }
}
