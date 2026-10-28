package kr.co.gscode.app.clienterror.service

import kr.co.gscode.app.clienterror.dto.ClientErrorRequest
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.stereotype.Service
import java.time.Clock

// 프론트엔드 오류를 source=FE로 기록합니다. 운영 관리 오류 탭이 Loki에서 이 로그를 찾습니다(가드레일 규칙 G-12).
@Service
class ClientErrorService(
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private var currentMinute = -1L
    private var countInMinute = 0

    fun record(request: ClientErrorRequest) {
        // 브라우저가 보낸 값은 믿지 않고 길이를 다시 자릅니다. 메시지와 화면은 한 줄로 남깁니다.
        val message = request.message?.let { singleLine(it).take(MAX_MESSAGE_LENGTH) }
        if (message.isNullOrBlank() || !tryAcquire()) return
        val page =
            request.page
                ?.substringBefore('?')
                ?.substringBefore('#')
                ?.let { singleLine(it).take(MAX_PAGE_LENGTH) }
                .orEmpty()
        val stack = request.stack?.take(MAX_STACK_LENGTH).orEmpty()

        MDC.putCloseable("source", "FE").use {
            log.error("프론트 오류: {} (화면: {})\n{}", message, page, stack)
        }
    }

    // pod 하나에서 1분에 60건까지만 기록합니다. 넘치면 버리고, 버렸다는 WARN은 그 분에 한 번만 남깁니다.
    @Synchronized
    private fun tryAcquire(): Boolean {
        val minute = clock.millis() / MILLIS_PER_MINUTE
        if (minute != currentMinute) {
            currentMinute = minute
            countInMinute = 0
        }
        countInMinute += 1
        if (countInMinute <= MAX_PER_MINUTE) return true
        if (countInMinute == MAX_PER_MINUTE + 1) {
            log.warn("프론트 오류가 1분에 {}건을 넘어 이번 분의 나머지는 기록하지 않습니다.", MAX_PER_MINUTE)
        }
        return false
    }

    private fun singleLine(value: String): String = value.replace(LINE_BREAKS, " ")

    companion object {
        const val MAX_MESSAGE_LENGTH = 500
        const val MAX_STACK_LENGTH = 4000
        const val MAX_PAGE_LENGTH = 300
        const val MAX_PER_MINUTE = 60
        private const val MILLIS_PER_MINUTE = 60_000L
        private val LINE_BREAKS = Regex("[\r\n]+")
    }
}
