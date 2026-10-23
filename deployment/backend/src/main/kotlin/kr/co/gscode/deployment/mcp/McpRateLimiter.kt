package kr.co.gscode.deployment.mcp

import org.springframework.stereotype.Component
import java.time.Clock
import java.util.concurrent.ConcurrentHashMap

/** 도구 실행만 연결별로 세고, 한도를 넘으면 HTTP 429 대신 ERR-MCP-01 결과를 돌려줍니다. */
@Component
class McpRateLimiter(
    private val properties: McpResourceProperties,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val windows = ConcurrentHashMap<String, Window>()

    fun retryAfter(connection: String): Int? {
        val now = clock.millis()
        val minute = now / 60_000
        if (windows.size > 10_000) windows.entries.removeIf { it.value.minute < minute }
        val window =
            checkNotNull(
                windows.compute(connection) { _, old ->
                    if (old?.minute == minute) Window(minute, old.count + 1) else Window(minute, 1)
                },
            )
        return if (window.count > properties.requestsPerMinute) ((60_000 - now % 60_000 + 999) / 1000).toInt() else null
    }

    private data class Window(
        val minute: Long,
        val count: Int,
    )
}
