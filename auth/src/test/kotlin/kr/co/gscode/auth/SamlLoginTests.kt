package kr.co.gscode.auth

import jakarta.servlet.http.Cookie
import kr.co.gscode.auth.session.controller.RefreshCookies
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.saml2.provider.service.web.HttpSessionSaml2AuthenticationRequestRepository
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import kotlin.test.assertTrue

@SpringBootTest(
    properties = [
        "server.ssl.enabled=false",
        "spring.sql.init.mode=always",
        "spring.sql.init.schema-locations=classpath:db/auth-schema.sql",
    ],
)
@ActiveProfiles("local")
@AutoConfigureMockMvc
@Import(AuthTestConfiguration::class)
class SamlLoginTests {
    @Autowired lateinit var mvc: MockMvc

    @Autowired lateinit var requests: HttpSessionSaml2AuthenticationRequestRepository

    private fun start(): Pair<MockHttpSession, String> {
        val result = mvc.get("/saml2/authenticate/azure").andExpect { status { is3xxRedirection() } }.andReturn()
        return (result.request.session as MockHttpSession) to requireNotNull(requests.loadAuthenticationRequest(result.request)?.id)
    }

    @Test
    fun `서명된 SAML 응답으로 로그인하고 쿠키를 사용해 액세스 토큰을 받는다`() {
        val (session, requestId) = start()
        val response =
            mvc
                .post("/api/v1/auth/sso/acs") {
                    this.session = session
                    contentType = MediaType.APPLICATION_FORM_URLENCODED
                    param("SAMLResponse", TestIdp.response(requestId))
                }.andExpect {
                    status { isFound() }
                    redirectedUrl("https://localhost:5173/auth/callback")
                }.andReturn()
                .response
        assertTrue(!requireNotNull(response.getHeader("Location")).contains("token"))
        val cookie = requireNotNull(response.getHeader("Set-Cookie"))
        assertTrue(cookie.contains("HttpOnly"))
        val value = cookie.substringAfter(RefreshCookies.SECURE_NAME + "=").substringBefore(";")
        mvc
            .post("/api/v1/auth/refresh") {
                header("Origin", "https://localhost:5173")
                header("X-CSRF-Protection", "1")
                cookie(Cookie(RefreshCookies.SECURE_NAME, value))
            }.andExpect {
                status { isOk() }
                jsonPath("$.data.accessToken") { isString() }
            }
    }

    @Test
    fun `미서명 대상오류 만료 요청불일치 속성누락 변조 응답을 거부한다`() {
        val variants =
            listOf<(String) -> String>(
                { TestIdp.response(it, signed = false) },
                { TestIdp.response(it, audience = "other-sp") },
                { TestIdp.response(it, expired = true) },
                { TestIdp.response("wrong-request") },
                { TestIdp.response(it, missingAttribute = true) },
                { TestIdp.response(it, tampered = true) },
            )
        variants.forEach { response ->
            val (session, id) = start()
            mvc
                .post("/api/v1/auth/sso/acs") {
                    this.session = session
                    contentType = MediaType.APPLICATION_FORM_URLENCODED
                    param("SAMLResponse", response(id))
                }.andExpect {
                    status { isUnauthorized() }
                    jsonPath("$.error.code") { value("ERR-AUTH-01") }
                }
        }
    }

    @Test
    fun `시작하지 않은 SAML 응답과 성공한 응답 재전송은 거부한다`() {
        mvc
            .post("/api/v1/auth/sso/acs") {
                contentType = MediaType.APPLICATION_FORM_URLENCODED
                param("SAMLResponse", TestIdp.response("unsolicited"))
            }.andExpect { status { isUnauthorized() } }
        val (session, id) = start()
        val encoded = TestIdp.response(id)
        mvc
            .post("/api/v1/auth/sso/acs") {
                this.session = session
                contentType = MediaType.APPLICATION_FORM_URLENCODED
                param("SAMLResponse", encoded)
            }.andExpect { status { isFound() } }
        mvc
            .post("/api/v1/auth/sso/acs") {
                contentType = MediaType.APPLICATION_FORM_URLENCODED
                param("SAMLResponse", encoded)
            }.andExpect { status { isUnauthorized() } }
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun samlProperties(registry: DynamicPropertyRegistry) {
            registry.add("auth.saml.enabled") { "true" }
            registry.add("auth.saml.metadata-location") { TestIdp.metadata.toUri().toString() }
            registry.add("auth.saml.entity-id") { "test-sp" }
            registry.add("auth.saml.acs-url") { "https://localhost/api/v1/auth/sso/acs" }
            registry.add("auth.saml.subject-attribute") { "subject" }
            registry.add("auth.saml.name-attribute") { "displayName" }
            registry.add("auth.saml.email-attribute") { "email" }
            registry.add("auth.saml.employee-number-attribute") { "employeeNo" }
        }
    }
}
