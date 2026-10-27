package kr.co.gscode.auth

import kr.co.gscode.auth.instrumentation.InstrumentationTokenController
import kr.co.gscode.common.auth.InstrumentationJwt
import kr.co.gscode.common.auth.InstrumentationPurpose
import org.junit.jupiter.api.Test
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertEquals

class InstrumentationTokenControllerTests {
    @Test
    fun `발급 API는 ops 내부 호출 용도를 역직렬화하고 전용 JWT를 반환한다`() {
        val mvc = MockMvcBuilders.standaloneSetup(InstrumentationTokenController(InstrumentationTestTokens.issuer())).build()
        val response =
            mvc
                .post("/api/v1/auth/service-tokens") {
                    contentType = MediaType.APPLICATION_JSON
                    content = """{"purpose":"OPS_DEPLOYMENT_INTERNAL"}"""
                }.andExpect {
                    status { isCreated() }
                    header { string("Cache-Control", "no-store") }
                    jsonPath("$.data.tokenType") { value("Bearer") }
                    jsonPath("$.data.purpose") { value("OPS_DEPLOYMENT_INTERNAL") }
                    jsonPath("$.data.audience") { value("gscode-deployment-internal") }
                    jsonPath("$.data.scope") { value("deployment:internal") }
                    jsonPath("$.data.expiresAt") { exists() }
                }.andReturn()
                .response
        val value =
            JsonMapper
                .builder()
                .build()
                .readTree(response.contentAsString)
                .path("data")
                .path("accessToken")
                .asString()
        val token =
            InstrumentationJwt
                .decoder(
                    InstrumentationTestTokens.key.toRSAPublicKey(),
                    InstrumentationTestTokens.jwtProperties.issuer,
                    InstrumentationPurpose.OPS_DEPLOYMENT_INTERNAL,
                ).decode(value)
        assertEquals("ops-backend", token.subject)
    }
}
