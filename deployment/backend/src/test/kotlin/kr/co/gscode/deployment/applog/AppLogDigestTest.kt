package kr.co.gscode.deployment.applog

import org.junit.jupiter.api.Test
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppLogDigestTest {
    private val base = OffsetDateTime.parse("2026-10-28T10:00:00+09:00")

    @Test
    fun `같은 오류를 묶어 횟수와 처음·마지막 시각을 두고 최근 것부터 준다`() {
        val crash = "APPLICATION FAILED TO START"
        val lines =
            listOf(
                line(base.plusMinutes(3), crash, "Caused by: java.net.BindException: Address already in use"),
                line(base.plusMinutes(2), "다른 오류", null, level = AppLogLevel.WARN),
                line(base.plusMinutes(1), crash, "Caused by: java.net.BindException: Address already in use"),
            )

        val entries = AppLogDigest.entries(lines)

        assertEquals(2, entries.size)
        assertEquals(crash, entries[0].message)
        assertEquals(2, entries[0].count)
        assertEquals(base.plusMinutes(1), entries[0].firstAt)
        assertEquals(base.plusMinutes(3), entries[0].lastAt)
        assertEquals(AppLogLevel.WARN, entries[1].level)
        assertEquals(1, entries[1].count)
    }

    @Test
    fun `메시지·예외 스택의 비밀번호·토큰을 가리고, 가린 값이 달라도 같은 오류로 묶는다`() {
        val lines =
            listOf(
                line(base, "DB 연결 실패 password=hunter2-secret", "java.lang.IllegalStateException: Authorization: Bearer abc.def.ghi1234"),
                line(
                    base.plusSeconds(1),
                    "DB 연결 실패 password=other-secret",
                    "java.lang.IllegalStateException: Authorization: Bearer zzz.yyy.xxx9999",
                ),
            )

        val entry = AppLogDigest.entries(lines).single()

        assertEquals("DB 연결 실패 password=****", entry.message)
        assertEquals("java.lang.IllegalStateException: Authorization: Bearer ****", entry.stackTrace)
        assertEquals(2, entry.count)
    }

    @Test
    fun `예외 스택은 예외 줄마다 위치 다섯 줄만 남기고 길이를 줄인다`() {
        val frames = (1..20).joinToString("\n") { "\tat kr.example.App.step$it(App.kt:$it)" }
        val stack = "java.lang.RuntimeException: 바깥\n$frames\nCaused by: java.sql.SQLException: 안쪽\n$frames\n\t... 12 more"

        val compact = AppLogDigest.compactStackTrace(stack)

        val lines = compact.lines()
        assertEquals("java.lang.RuntimeException: 바깥", lines[0])
        assertEquals("\tat kr.example.App.step5(App.kt:5)", lines[5])
        assertEquals("\t... 15줄 생략", lines[6])
        assertEquals("Caused by: java.sql.SQLException: 안쪽", lines[7])
        assertEquals("\t... 16줄 생략", lines.last())
        assertFalse(compact.contains("step6("))

        val long = AppLogDigest.compactStackTrace((1..200).joinToString("\n") { "Caused by: E$it: " + "x".repeat(100) })
        assertTrue(long.length <= AppLogDigest.MAX_STACK_TRACE + 10)
        assertTrue(long.endsWith("... 생략"))
    }

    @Test
    fun `메시지는 1,000자까지만 둔다`() {
        val entry = AppLogDigest.entries(listOf(line(base, "가".repeat(3_000), null))).single()

        assertEquals(AppLogDigest.MAX_MESSAGE, entry.message.length)
    }

    private fun line(
        at: OffsetDateTime,
        message: String,
        stackTrace: String?,
        level: AppLogLevel = AppLogLevel.ERROR,
    ) = OpsAppLogLine(at, level, "BE", "kr.example.App", message, stackTrace)
}
