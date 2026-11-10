package kr.co.gscode.deployment.project.domain

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class ProjectNameRuleTest {
    @Test
    fun `사용하지 않는 이름은 앞뒤 공백만 제거한다`() {
        assertEquals("프로젝트", ProjectNameRule.available(" 프로젝트 ") { false })
    }

    @Test
    fun `같은 이름과 번호가 있으면 다음 번호를 선택한다`() {
        val used = setOf("프로젝트", "프로젝트-2")
        assertEquals("프로젝트-3", ProjectNameRule.available("프로젝트", used::contains))
    }

    @Test
    fun `번호 사이에 빈 이름이 있으면 재사용한다`() {
        val used = setOf("프로젝트", "프로젝트-3")
        assertEquals("프로젝트-2", ProjectNameRule.available("프로젝트", used::contains))
    }

    @Test
    fun `사용자가 이름에 넣은 숫자는 유지한다`() {
        val used = setOf("매출-2026", "매출-2026-2")
        assertEquals("매출-2026-3", ProjectNameRule.available("매출-2026", used::contains))
    }

    @Test
    fun `번호가 두 자리가 되어도 전체 이름은 100자 이하이다`() {
        val base = "가".repeat(100)
        val used = setOf(base) + (2..9).map { base.take(98) + "-$it" }
        val actual = ProjectNameRule.available(base, used::contains)
        assertEquals(base.take(97) + "-10", actual)
        assertEquals(100, actual.length)
    }

    @Test
    fun `긴 이름을 줄일 때 이모지의 서로게이트 쌍을 자르지 않는다`() {
        val base = "가".repeat(97) + "😀z"
        assertEquals("가".repeat(97) + "-2", ProjectNameRule.available(base) { it == base })
    }
}
