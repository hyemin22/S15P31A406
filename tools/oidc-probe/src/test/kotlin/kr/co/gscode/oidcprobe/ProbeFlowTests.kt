package kr.co.gscode.oidcprobe

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizationRequestRepository
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@SpringBootTest
@AutoConfigureMockMvc
class ProbeFlowTests {
    @Autowired lateinit var mvc: MockMvc

    @MockitoBean lateinit var registrations: ClientRegistrationRepository

    @BeforeEach
    fun configure() {
        given(registrations.findByRegistrationId("entra-corp")).willReturn(
            ClientRegistration
                .withClientRegistration(TestOidc.registration(corp = true))
                .redirectUri("http://localhost:3000/auth/callback")
                .build(),
        )
    }

    private fun login(
        variant: TestOidc.Variant = TestOidc.Variant(),
        wrongState: Boolean = false,
    ): String {
        val start = mvc.get("/oauth2/authorization/entra-corp").andExpect { status { is3xxRedirection() } }.andReturn()
        val session = start.request.getSession(false) as MockHttpSession
        val authorization =
            requireNotNull(
                HttpSessionOAuth2AuthorizationRequestRepository().loadAuthorizationRequest(
                    org.springframework.mock.web.MockHttpServletRequest().apply {
                        setSession(session)
                        val query = requireNotNull(start.response.redirectedUrl).substringAfter('?')
                        setParameter("state", TestOidc.query(query).getValue("state"))
                    },
                ),
            )
        assertTrue(authorization.redirectUri == "http://localhost:3000/auth/callback")
        assertTrue(authorization.additionalParameters["code_challenge_method"] == "S256")
        val callback =
            mvc
                .get("/auth/callback") {
                    this.session = session
                    param("code", TestOidc.code(authorization, variant))
                    param("state", if (wrongState) "wrong-state" else requireNotNull(authorization.state))
                }.andExpect {
                    status { is3xxRedirection() }
                    redirectedUrl("/probe")
                }.andReturn()
        val resultSession = callback.request.getSession(false) as MockHttpSession
        val report =
            mvc
                .get("/probe") { this.session = resultSession }
                .andExpect {
                    status { isOk() }
                    header { string("Cache-Control", "no-store") }
                    header { string("Referrer-Policy", "no-referrer") }
                }.andReturn()
                .response.contentAsString
        assertTrue(resultSession.isInvalid)
        return report
    }

    @Test
    fun exchangesCodeWithPkceAndShowsVerifiedClaimsOnce() {
        val html = login()
        assertTrue(html.contains("Synthetic User"))
        assertFalse(html.contains("synthetic-access"))
        assertFalse(html.contains(TestOidc.SECRET))
        val next =
            mvc
                .get("/probe")
                .andReturn()
                .response.contentAsString
        assertFalse(next.contains("Synthetic User"))
    }

    @Test
    fun reportsMissingNameWithoutCreatingPlatformMember() {
        val html = login(TestOidc.Variant(missingClaim = "name"))
        assertTrue(html.contains("검증 완료"))
        assertTrue(html.contains("<th>name</th><td>누락"))
    }

    @Test
    fun rejectsUntrustedSignatureNonceIssuerAudienceExpiryAndState() {
        listOf(
            TestOidc.Variant(invalidSignature = true),
            TestOidc.Variant(wrongNonce = true),
            TestOidc.Variant(issuer = "https://example.invalid"),
            TestOidc.Variant(audience = "another-client"),
            TestOidc.Variant(expired = true),
            TestOidc.Variant(unsigned = true),
        ).forEach { variant ->
            val html = login(variant)
            assertTrue(html.contains("로그인 실패"))
            assertFalse(html.contains("Synthetic User"))
        }
        assertTrue(login(wrongState = true).contains("로그인 실패"))
    }

    @Test
    fun escapesUserValuesAndDoesNotRenderUnknownClaimValues() {
        val report = ProbeReport.from(mapOf("name" to "<script>alert(1)</script>", "secret" to "do-not-render"))
        assertFalse(report.html.contains("<script>"))
        assertFalse(report.html.contains("do-not-render"))
        assertTrue(report.html.contains("&lt;script&gt;"))
    }
}
