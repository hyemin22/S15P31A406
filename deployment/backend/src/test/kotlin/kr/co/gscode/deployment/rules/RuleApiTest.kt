package kr.co.gscode.deployment.rules

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

@IntegrationTest
class RuleApiTest(
    @Autowired private val mvc: MockMvc,
) {
    @Test
    fun `규칙 목록과 상세는 로그인 뒤 조회하고 camelCase 계약을 따르며 버전을 주지 않는다`() {
        mvc.get("/api/v1/rules?projectType=frontend") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1)) }.andExpect {
            status { isOk() }
            jsonPath("$.data.policySetId") { value("gscode") }
            jsonPath("$.data.policySetVersion") { doesNotExist() }
            jsonPath("$.data.rules[0].ruleId") { value("G-01") }
        }
        // 이전 플러그인이 넘기는 버전은 무시하고 지금 규칙을 돌려줍니다(ADR 0040).
        mvc
            .get(
                "/api/v1/rules/G-01?policySetVersion=policy-v1.3",
            ) { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1)) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.ruleId") { value("G-01") }
                jsonPath("$.data.policySetVersion") { doesNotExist() }
                jsonPath("$.data.examples.valid") { isNotEmpty() }
                jsonPath("$.data.remediation.autoFixAllowed") { value(false) }
            }
        mvc.get("/api/v1/rules?projectType=frontend").andExpect { status { isUnauthorized() } }
        mvc.get("/api/v1/rules?projectType=wrong") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1)) }.andExpect {
            status { isBadRequest() }
        }
    }
}
