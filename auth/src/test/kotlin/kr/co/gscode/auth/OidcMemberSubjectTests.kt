package kr.co.gscode.auth

import com.jayway.jsonpath.JsonPath
import kr.co.gscode.auth.session.service.SessionService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

// 회원 식별자 <tid>:<oid>를 실제 DB에 저장·조회하고, 내 정보에 어느 테넌트로 로그인했는지 알려 주는지 확인합니다.
@SpringBootTest(
    properties = [
        "server.ssl.enabled=false",
        "auth.oidc.redirect-base-url=" + TestOidc.BASE_URL,
        "auth.oidc.corp.issuer-uri=" + TestOidc.CORP_ISSUER,
        "auth.oidc.corp.client-id=" + TestOidc.CORP_CLIENT_ID,
        "auth.oidc.corp.client-secret=" + TestOidc.SECRET,
        "auth.oidc.dev.issuer-uri=" + TestOidc.ISSUER,
        "auth.oidc.dev.client-id=" + TestOidc.CLIENT_ID,
        "auth.oidc.dev.client-secret=" + TestOidc.SECRET,
    ],
)
@ActiveProfiles("local")
@AutoConfigureMockMvc
@Import(AuthTestConfiguration::class)
class OidcMemberSubjectTests {
    @Autowired lateinit var sessions: SessionService

    @Autowired lateinit var jdbc: JdbcTemplate

    @Autowired lateinit var redis: StringRedisTemplate

    @Autowired lateinit var mvc: MockMvc

    // 외부 메타데이터를 조회하지 않도록 등록 정보 저장소만 대체합니다.
    @MockitoBean lateinit var registrations: ClientRegistrationRepository

    @BeforeEach
    fun clean() {
        requireNotNull(redis.connectionFactory).connection.use { it.serverCommands().flushDb() }
        jdbc.update("DELETE FROM member")
    }

    private fun memberId(subject: String) =
        jdbc.queryForObject("SELECT member_id FROM member WHERE sso_subject = ?", Long::class.java, subject)

    private fun identityProvider(
        subject: String,
        employeeNo: String,
    ) = mvc
        .get("/api/v1/users/me") {
            header(
                "Authorization",
                "Bearer " + sessions.refresh(sessions.login(subject, "사용자", "user@example.invalid", employeeNo).token).accessToken,
            )
        }.andExpect { status { isOk() } }
        .andReturn()
        .response.contentAsString

    @Test
    fun sameTenantAndObjectIdIsOneMemberAndEachTenantIsSeparate() {
        val dev = "${TestOidc.TENANT}:${TestOidc.OID}"
        val corp = "${TestOidc.CORP_TENANT}:${TestOidc.OID}"
        sessions.login(dev, "개발용", "user@example.invalid", "00000000-0000-4000-8000-0000000000e1")
        val devMember = memberId(dev)
        // 다시 로그인하면 같은 회원이고, 이름·이메일이 같아도 회사 계정은 다른 회원으로 만들어집니다.
        sessions.login(dev, "개발용", "user@example.invalid", "00000000-0000-4000-8000-0000000000e1")
        assertEquals(devMember, memberId(dev))
        sessions.login(corp, "개발용", "user@example.invalid", "C-0001")
        assertNotEquals(devMember, memberId(corp))
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM member", Int::class.java))
    }

    @Test
    fun currentUserTellsWhichTenantFromTheMemberSubject() {
        assertEquals(
            "DEV",
            Regex("\"identityProvider\":\"(\\w+)\"")
                .find(identityProvider("${TestOidc.TENANT}:${TestOidc.OID}", "E-1"))
                ?.groupValues
                ?.get(1),
        )
        assertEquals(
            "CORP",
            Regex("\"identityProvider\":\"(\\w+)\"")
                .find(identityProvider("${TestOidc.CORP_TENANT}:${TestOidc.OID}", "C-1"))
                ?.groupValues
                ?.get(1),
        )
        // 옮기기 전의 oid만 있는 식별자는 어느 테넌트인지 알 수 없습니다.
        assert(identityProvider(TestOidc.OID, "L-1").contains("\"identityProvider\":null"))
    }

    @Test
    fun userListAndDetailTellWhichTenantEachMemberLoggedInWith() {
        val corp = "${TestOidc.CORP_TENANT}:${TestOidc.OID}"
        val dev = "${TestOidc.TENANT}:${TestOidc.OID}"
        val legacy = TestOidc.OID
        sessions.login(corp, "회사", "corp@example.invalid", "C-1")
        jdbc.update("UPDATE member SET role = 'ADMIN' WHERE sso_subject = ?", corp)
        val admin = sessions.refresh(sessions.login(corp, "회사", "corp@example.invalid", "C-1").token).accessToken
        sessions.login(dev, "개발용", "dev@example.invalid", "E-1")
        sessions.login(legacy, "옛 회원", "legacy@example.invalid", "L-1")

        val list =
            mvc
                .get("/api/v1/users?size=10") { header("Authorization", "Bearer $admin") }
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString
        // 목록은 회원 ID 순서(회사, 개발용, 옛 형식)이고, 옛 형식은 어느 테넌트인지 알 수 없습니다.
        assertEquals(listOf("CORP", "DEV", null), JsonPath.read<List<String?>>(list, "$.data[*].identityProvider"))

        mvc
            .get("/api/v1/users/${memberId(dev)}") { header("Authorization", "Bearer $admin") }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.identityProvider") { value("DEV") }
            }
        mvc
            .get("/api/v1/users/${memberId(legacy)}") { header("Authorization", "Bearer $admin") }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.identityProvider") { value(null as Any?) }
            }
    }
}
