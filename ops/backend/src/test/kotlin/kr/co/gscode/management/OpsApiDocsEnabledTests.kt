package kr.co.gscode.management

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

/** 로컬 개발(bootRun)처럼 API 문서를 켠 경우입니다(S15P31A406-573). 기본값은 꺼짐이며 [OpsApplicationTests]가 확인합니다. */
@TestPropertySource(properties = ["springdoc.api-docs.enabled=true", "springdoc.swagger-ui.enabled=true"])
class OpsApiDocsEnabledTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Test
    fun `API 문서를 켜면 OpenAPI 문서를 제공한다`() {
        mockMvc
            .get("/v3/api-docs")
            .andExpect {
                status { isOk() }
                jsonPath("$.info.title") { value("GSCode 운영 관리 API") }
                jsonPath("$.components.securitySchemes.bearerAuth.scheme") { value("bearer") }
                jsonPath("$.security[0].bearerAuth") { exists() }
            }
    }
}
