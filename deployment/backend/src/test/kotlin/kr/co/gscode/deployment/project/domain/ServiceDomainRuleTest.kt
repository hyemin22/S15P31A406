package kr.co.gscode.deployment.project.domain

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ServiceDomainRuleTest {
    @ParameterizedTest
    @ValueSource(strings = ["abc", "oil-stock", "a1b2", "sales-2026", "oil-dev", "sales-report-dev", "a23456789012345678901234567890"])
    fun `규칙에 맞는 도메인은 쓸 수 있다`(domain: String) {
        assertNull(ServiceDomainRule.check(domain))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "ab", // 2자
            "a234567890123456789012345678901", // 31자
            "1abc", // 숫자로 시작
            "-abc", // 하이픈으로 시작
            "abc-", // 하이픈으로 끝남
            "Oil", // 대문자
            "oil_stock", // 밑줄
            "oil.stock", // 점
            "유류재고", // 한글
            "",
        ],
    )
    fun `형식이 틀린 도메인은 INVALID_FORMAT이다`(domain: String) {
        assertEquals(DomainProblem.INVALID_FORMAT, ServiceDomainRule.check(domain))
    }

    @ParameterizedTest
    @ValueSource(strings = ["auth", "admin", "www", "api", "mcp", "dev"])
    fun `플랫폼과 개발 주소 영역이 쓰는 이름은 RESERVED다`(domain: String) {
        assertEquals(DomainProblem.RESERVED, ServiceDomainRule.check(domain))
    }
}
