package kr.co.gscode.management.lifecycle.backup

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BackupTableTest {
    @Test
    fun `테이블 하나를 정확하게 선택하고 스키마가 없으면 public을 쓴다`() {
        assertEquals("\"public\".\"orders\"", BackupTable.parse("orders").pattern)
        assertEquals("\"app_data\".\"OrderItems\"", BackupTable.parse("app_data.OrderItems").pattern)
    }

    @Test
    fun `전체 DB 덤프가 되거나 패턴이 확장될 수 있는 대상은 거절한다`() {
        listOf(null, "", "*", "public.*", "--table=other", "a.b.c", "public.a;DROP TABLE b", "a\"b", "a".repeat(64))
            .forEach { assertFailsWith<IllegalArgumentException> { BackupTable.parse(it) } }
    }
}
