package kr.co.gscode.deployment

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.global.auth.CurrentMemberProvider
import kr.co.gscode.deployment.global.auth.JwtCurrentMemberProvider
import kr.co.gscode.deployment.global.response.ApiResponse
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups
import org.springframework.boot.health.registry.HealthContributorRegistry
import org.springframework.http.HttpHeaders
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import tools.jackson.databind.json.JsonMapper
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@IntegrationTest
class DeploymentApplicationTests(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val currentMemberProvider: CurrentMemberProvider,
    @Autowired private val jwtDecoder: JwtDecoder,
    @Autowired private val healthGroups: HealthEndpointGroups,
    @Autowired private val healthContributors: HealthContributorRegistry,
) {
    @Test
    fun `local이 아니면 플랫폼 JWT에서 회원 ID와 역할을 읽는다`() {
        val provider = assertIs<JwtCurrentMemberProvider>(currentMemberProvider)
        val jwt = jwtDecoder.decode(TestPlatformJwts.accessToken(42, setOf(PlatformRole.ADMIN)))
        SecurityContextHolder.getContext().authentication = JwtAuthenticationToken(jwt)
        try {
            assertEquals(42, provider.currentMemberId())
            assertEquals(setOf(PlatformRole.ADMIN), provider.currentPrincipal().roles)
        } finally {
            SecurityContextHolder.clearContext()
        }
    }

    @Test
    fun `토큰이 없거나 잘못되면 ERR-COMMON-02 JSON으로 응답한다`() {
        val forged = TestPlatformJwts.accessToken(1) { audience(listOf("other-service")) }
        listOf(null, "Bearer not-a-jwt", "Bearer $forged").forEach { authorization ->
            mockMvc
                .get("/api/v1/projects/1") { authorization?.let { header(HttpHeaders.AUTHORIZATION, it) } }
                .andExpect {
                    status { isUnauthorized() }
                    // AI 도구가 인가 서버를 찾도록 보호 자원 메타데이터 주소를 함께 알립니다(ADR 0020).
                    header {
                        string(
                            HttpHeaders.WWW_AUTHENTICATE,
                            "Bearer resource_metadata=\"https://deploy.test.gscode/.well-known/oauth-protected-resource/mcp\"",
                        )
                    }
                    jsonPath("$.error.code") { value("ERR-COMMON-02") }
                    jsonPath("$.error.message") { value("로그인이 필요합니다.") }
                }
        }
    }

    @Test
    fun `헬스체크는 토큰 없이 열린다`() {
        mockMvc.get("/actuator/health").andExpect { status { isOk() } }
    }

    @Test
    fun `상태 확인은 상태 값만 답하고 프로브 그룹은 토큰 없이 열린다`() {
        // 모의해킹 L-03(S15P31A406-574): 구성요소·상세를 숨기고 k8s 프로브 그룹(liveness·readiness)은 그대로 엽니다.
        mockMvc.get("/actuator/health").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("UP") }
            jsonPath("$.components") { doesNotExist() }
            jsonPath("$.details") { doesNotExist() }
        }
        mockMvc.get("/actuator/health/liveness").andExpect { status { isOk() } }
        mockMvc.get("/actuator/health/readiness").andExpect { status { isOk() } }
    }

    @Test
    fun `생존·준비 확인 그룹은 DB를 보지 않고 전체 상태만 본다`() {
        // S15P31A406-596: 바쁘거나 DB가 느리다는 이유로 재시작하거나 빠지지 않게 k8s 프로브 그룹은 앱 상태만 봅니다.
        assertNotNull(healthContributors.getContributor("db"))
        assertTrue(healthGroups.primary.isMember("db"))
        val liveness = assertNotNull(healthGroups.get("liveness"))
        val readiness = assertNotNull(healthGroups.get("readiness"))
        assertTrue(liveness.isMember("livenessState"))
        assertTrue(readiness.isMember("readinessState"))
        assertFalse(liveness.isMember("db"))
        assertFalse(readiness.isMember("db"))
    }

    @Test
    fun `관리 엔드포인트 목록과 앱 정보는 토큰 없이 열리지 않고 토큰이 있어도 노출하지 않는다`() {
        // 모의해킹 L-03(S15P31A406-574): 정찰에 쓰이는 목록(/actuator)과 앱 정보(info)는 열지 않습니다.
        for (path in listOf("/actuator", "/actuator/info")) {
            mockMvc.get(path).andExpect { status { isUnauthorized() } }
            mockMvc
                .get(path) { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1)) }
                .andExpect { status { isNotFound() } }
        }
    }

    @Test
    fun `지표 주소는 토큰 없이 열리지 않고 토큰이 있어도 노출하지 않는다`() {
        // 플랫폼 백엔드 지표는 수집하지 않으므로 열지 않습니다. 클러스터 안의 다른 Pod가 읽지 못하게 합니다(S15P31A406-557).
        mockMvc.get("/actuator/prometheus").andExpect { status { isUnauthorized() } }
        mockMvc
            .get("/actuator/prometheus") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1)) }
            .andExpect { status { isNotFound() } }
    }

    @Test
    fun `없는 URL은 ERR-COMMON-04 JSON으로 응답한다`() {
        mockMvc
            .get("/api/v1/unknown") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(1)) }
            .andExpect {
                status { isNotFound() }
                jsonPath("$.error.code") { value("ERR-COMMON-04") }
                jsonPath("$.error.message") { value("Endpoint가 존재하지 않습니다.") }
            }
    }

    @Test
    fun `일시는 한국 시간대 오프셋으로 직렬화한다`() {
        val utc = OffsetDateTime.of(2026, 10, 19, 1, 0, 0, 0, ZoneOffset.UTC)

        assertEquals("""{"data":"2026-10-19T10:00:00+09:00"}""", jsonMapper.writeValueAsString(ApiResponse(utc)))
    }
}
