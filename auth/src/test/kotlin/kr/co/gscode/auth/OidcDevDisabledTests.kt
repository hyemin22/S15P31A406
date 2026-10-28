package kr.co.gscode.auth

import kr.co.gscode.auth.appaccess.repository.AppLoginFlowRepository
import kr.co.gscode.auth.appaccess.service.AppAccessService
import kr.co.gscode.auth.oidc.IdentityProvider
import kr.co.gscode.auth.session.service.SessionService
import org.junit.jupiter.api.Test
import org.mockito.BDDMockito.given
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get

// 개발이 끝나 AUTH_OIDC_DEV_ENABLED=false로 끈 환경입니다. 개발용 값이 남아 있어도 버튼과 시작·콜백 주소가 모두 닫힙니다.
@SpringBootTest(
    properties = [
        "server.ssl.enabled=false",
        "spring.sql.init.mode=never",
        "auth.access-cache.maintenance-enabled=false",
        "auth.oidc.redirect-base-url=" + TestOidc.BASE_URL,
        "auth.oidc.corp.issuer-uri=" + TestOidc.CORP_ISSUER,
        "auth.oidc.corp.client-id=" + TestOidc.CORP_CLIENT_ID,
        "auth.oidc.corp.client-secret=" + TestOidc.SECRET,
        "auth.oidc.dev.enabled=false",
        "auth.oidc.dev.issuer-uri=" + TestOidc.ISSUER,
        "auth.oidc.dev.client-id=" + TestOidc.CLIENT_ID,
        "auth.oidc.dev.client-secret=" + TestOidc.SECRET,
    ],
)
@ActiveProfiles("local")
@AutoConfigureMockMvc
class OidcDevDisabledTests {
    @Autowired lateinit var mvc: MockMvc

    @MockitoBean lateinit var registrations: ClientRegistrationRepository

    @MockitoBean lateinit var sessions: SessionService

    @MockitoBean lateinit var access: AppAccessService

    @MockitoBean lateinit var flows: AppLoginFlowRepository

    @MockitoBean lateinit var jdbc: JdbcTemplate

    @MockitoBean lateinit var dataSource: javax.sql.DataSource

    @MockitoBean lateinit var redis: StringRedisTemplate

    @Test
    fun onlyCorpLoginRemainsAndLoginGoesStraightToIt() {
        given(registrations.findByRegistrationId("entra-corp")).willReturn(TestOidc.registration(corp = true))
        mvc.get("/api/v1/auth/sso/providers").andExpect {
            status { isOk() }
            jsonPath("$.data.length()") { value(1) }
            jsonPath("$.data[0]") { value("CORP") }
        }
        // 켜진 등록 정보가 하나면 고르는 화면 없이 바로 보냅니다.
        mvc.get("/api/v1/auth/sso/login").andExpect { redirectedUrl(IdentityProvider.CORP.startPath) }
        mvc.get("/api/v1/auth/sso/login?provider=DEV").andExpect { status { isBadRequest() } }
        mvc.get(IdentityProvider.CORP.startPath).andExpect { status { isFound() } }
        // 꺼진 개발용 시작·콜백 주소는 OIDC 체인에 없어 인증 없이 열리지 않습니다.
        mvc.get(IdentityProvider.DEV.startPath).andExpect { status { isUnauthorized() } }
        mvc.get(IdentityProvider.DEV.callbackPath + "?state=s&code=c").andExpect { status { isUnauthorized() } }
    }
}
