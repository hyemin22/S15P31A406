package kr.co.gscode.auth

import jakarta.servlet.http.Cookie
import kr.co.gscode.auth.appaccess.controller.BrowserCookies
import kr.co.gscode.auth.appaccess.repository.AppDailyAccessRepository
import kr.co.gscode.auth.appaccess.repository.RedisDailyAccessGate
import kr.co.gscode.auth.appaccess.service.AppAccessEnvironment
import kr.co.gscode.auth.appaccess.service.AppAccessRecord
import kr.co.gscode.auth.appaccess.service.AppDailyAccessRecorder
import kr.co.gscode.auth.appaccess.service.AuthorizedAppAccess
import kr.co.gscode.auth.session.repository.RedisSessionRepository
import kr.co.gscode.auth.session.service.RefreshGrant
import kr.co.gscode.auth.session.service.SessionService
import kr.co.gscode.common.auth.PlatformPrincipal
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.testcontainers.containers.GenericContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import org.testcontainers.utility.MountableFile
import java.net.URI
import java.sql.Date
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@SpringBootTest(
    properties = [
        "server.ssl.enabled=false",
        "auth.app-access.enabled=true",
        "auth.app-access.base-domain=gscode.co.kr",
        "auth.app-access.auth-origin=https://auth.gscode.co.kr",
        "auth.access-cache.maintenance-enabled=false",
    ],
)
@ActiveProfiles("local")
@AutoConfigureMockMvc
@Import(AppAccessTestConfiguration::class)
class AppAccessIntegrationTests {
    @MockitoSpyBean
    lateinit var dailyRecords: AppDailyAccessRepository

    @Autowired lateinit var dailyGate: RedisDailyAccessGate

    @Autowired
    @Qualifier("appAccessRecordExecutor")
    lateinit var recordExecutor: ThreadPoolTaskExecutor

    private fun finishRecords() = recordExecutor.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS)

    companion object {
        @JvmStatic
        @org.springframework.test.context.DynamicPropertySource
        fun instrumentationProperties(registry: org.springframework.test.context.DynamicPropertyRegistry) {
            registry.add("auth.app-access.service-tokens.health-check") { InstrumentationTestTokens.health }
            registry.add("auth.app-access.service-tokens.prometheus") { InstrumentationTestTokens.prometheus }
            registry.add("auth.login-state.key") { LOGIN_STATE_KEY }
        }

        // 테스트용 합성 키(실행 중에 만든 값). 만료된 흐름을 같은 키로 만들어 보려고 고정합니다.
        val LOGIN_STATE_KEY: String =
            java.util.Base64
                .getEncoder()
                .encodeToString(ByteArray(32) { (it * 7 + 3).toByte() })
    }

    @Autowired lateinit var cache: kr.co.gscode.auth.accesscache.service.AccessCacheService

    @Autowired lateinit var sessions: SessionService

    @Autowired lateinit var loginSessions: RedisSessionRepository

    @Autowired lateinit var jdbc: JdbcTemplate

    @Autowired lateinit var redis: StringRedisTemplate

    @Autowired lateinit var mvc: MockMvc

    @Autowired lateinit var decoder: JwtDecoder
    private lateinit var owner: RefreshGrant
    private val host = "sales.dev.gscode.co.kr"

    @BeforeEach
    fun prepare() {
        finishRecords()
        requireNotNull(redis.connectionFactory).connection.use { it.serverCommands().flushDb() }
        jdbc.update("DELETE FROM app_daily_access")
        // 정리 기록은 지울 수 없는(append-only) 표라 TRUNCATE로 비웁니다.
        jdbc.update("TRUNCATE lifecycle_event")
        for (table in listOf("publish_request_access_member", "publish_request_access_department", "publish_request")) {
            jdbc.update("DELETE FROM $table")
        }
        jdbc.update("DELETE FROM app")
        jdbc.update("DELETE FROM template")
        jdbc.update("DELETE FROM member")
        owner = login("owner")
        val ownerId = jdbc.queryForObject("SELECT member_id FROM member WHERE sso_subject = 'owner'", Long::class.java)
        val templateId =
            jdbc.queryForObject(
                "INSERT INTO template (name, repo_url) VALUES ('test-template', 'https://example.invalid/template') RETURNING template_id",
                Long::class.java,
            )
        jdbc.update(
            "INSERT INTO app (name, domain, type, category, owner_id, template_id, status, develop_image_name, deploy_image_name) VALUES ('sales', 'sales', 'FE_ONLY', 'DASHBOARD', ?, ?, 'OPERATING', 'dev-image', 'public-image')",
            ownerId,
            templateId,
        )
    }

    private fun login(subject: String) = sessions.login(subject, "테스트 사용자", subject + "@example.invalid")

    private data class Pending(
        val url: String,
        val flowCookie: Cookie,
    )

    private fun pending(
        grant: RefreshGrant,
        appHost: String = host,
    ): Pending {
        val start =
            mvc
                .get("/_gscode/auth/start") {
                    header("Host", appHost)
                    param("returnPath", "/dashboard?a=1")
                }.andExpect {
                    status { isFound() }
                    header { string("Cache-Control", "no-store") }
                }.andReturn()
                .response
        val flowHeader = assertNotNull(start.getHeader("Set-Cookie"))
        assertTrue(flowHeader.contains("Secure") && flowHeader.contains("HttpOnly") && !flowHeader.contains("Domain="))
        // 흐름 쿠키는 앞과 같이 앱 호스트 전용·5분입니다.
        assertTrue(flowHeader.startsWith(BrowserCookies.FLOW_PREFIX) && flowHeader.contains("Max-Age=300") && flowHeader.contains("Path=/"))
        val flowCookie = Cookie(flowHeader.substringBefore('='), flowHeader.substringAfter('=').substringBefore(';'))
        val location = URI(assertNotNull(start.redirectedUrl))
        val central =
            mvc
                .get(location.rawPath + "?" + location.rawQuery) {
                    header("Host", "auth.gscode.co.kr")
                    cookie(Cookie(BrowserCookies.NAME, assertNotNull(grant.browserToken)))
                }.andExpect { status { isFound() } }
                .andReturn()
                .response
        return Pending(assertNotNull(central.redirectedUrl), flowCookie)
    }

    private fun callback(
        pending: Pending,
        appHost: String = host,
    ): org.springframework.test.web.servlet.ResultActionsDsl {
        val url = URI(pending.url)
        return mvc.get(url.rawPath + "?" + url.rawQuery) {
            header("Host", appHost)
            cookie(pending.flowCookie)
        }
    }

    private fun appCookie(
        grant: RefreshGrant,
        appHost: String = host,
    ): Cookie {
        val response =
            callback(pending(grant, appHost), appHost)
                .andExpect {
                    status { isFound() }
                    redirectedUrl("https://" + appHost + "/dashboard?a=1")
                }.andReturn()
                .response
        val header = response.getHeaders("Set-Cookie").first { it.startsWith(BrowserCookies.NAME + "=") }
        return Cookie(BrowserCookies.NAME, header.substringAfter('=').substringBefore(';'))
    }

    @Test
    fun appsBeingStoppedAreClosedOnBothHostsUntilTheStopEnds() {
        val token = "Bearer " + InstrumentationTestTokens.health
        val appId = requireNotNull(jdbc.queryForObject("SELECT app_id FROM app WHERE domain = 'sales'", Long::class.java))

        fun statuses() =
            listOf(host, "sales.gscode.co.kr").map { appHost ->
                mvc
                    .get("/internal/v1/app-access/check/actuator/health") {
                        header("Host", appHost)
                        header("Authorization", token)
                    }.andReturn()
                    .response.status
            }

        // 운영 관리가 중지를 시작하면(STOP_STARTED) 상태가 아직 OPERATING이어도 두 주소를 닫습니다.
        jdbc.update("INSERT INTO lifecycle_event (app_id, event_type) VALUES (?, 'STOP_STARTED')", appId)
        cache.invalidateApps()
        assertEquals(listOf(404, 404), statuses())

        // 중지가 실패해 끝나면 다시 엽니다.
        jdbc.update("INSERT INTO lifecycle_event (app_id, event_type, failed_step) VALUES (?, 'STOP_FAILED', 'BACKUP')", appId)
        cache.invalidateApps()
        assertEquals(listOf(200, 200), statuses())
    }

    @Test
    fun healthTokensReachStoppedAppsOnlyWhileTheyAreBeingRestarted() {
        val appId = requireNotNull(jdbc.queryForObject("SELECT app_id FROM app WHERE domain = 'sales'", Long::class.java))
        jdbc.update("UPDATE app SET status = 'STOPPED' WHERE app_id = ?", appId)

        fun statuses(token: String) =
            listOf(host, "sales.gscode.co.kr").map { appHost ->
                mvc
                    .get(
                        "/internal/v1/app-access/check" +
                            if (token == InstrumentationTestTokens.health) "/actuator/health" else "/actuator/prometheus",
                    ) {
                        header("Host", appHost)
                        header("Authorization", "Bearer " + token)
                    }.andReturn()
                    .response.status
            }

        // 운영 관리가 재시작을 시작하면(RESTART_STARTED) 상태가 아직 STOPPED여도 헬스체크·지표 토큰은 두 주소를 부를 수 있습니다.
        jdbc.update("INSERT INTO lifecycle_event (app_id, event_type) VALUES (?, 'RESTART_STARTED')", appId)
        cache.invalidateApps()
        assertEquals(listOf(200, 200), statuses(InstrumentationTestTokens.health))
        assertEquals(listOf(200, 200), statuses(InstrumentationTestTokens.prometheus))

        // 재시작이 실패해 끝나면 공개 주소는 다시 닫습니다. 중지된 앱의 확인용 주소는 작업이 없으면 열려 있습니다(S15P31A406-399).
        jdbc.update("INSERT INTO lifecycle_event (app_id, event_type, failed_step) VALUES (?, 'RESTART_FAILED', 'STARTUP_TIMEOUT')", appId)
        cache.invalidateApps()
        assertEquals(listOf(200, 404), statuses(InstrumentationTestTokens.health))

        // 보관 복구는 정리 2단계(ADR 0033)에서 없앴으므로, 지난 RESTORE_STARTED가 남아 있어도 열지 않습니다.
        jdbc.update("INSERT INTO lifecycle_event (app_id, event_type) VALUES (?, 'RESTORE_STARTED')", appId)
        cache.invalidateApps()
        assertEquals(listOf(404, 404), statuses(InstrumentationTestTokens.health))
    }

    @Test
    fun serviceTokensUseConfiguredSecretsAndRemoveCredentialsOnBothHosts() {
        for (appHost in listOf(host, "sales.gscode.co.kr")) {
            for ((path, token) in listOf(
                "/actuator/health" to InstrumentationTestTokens.health,
                "/actuator/prometheus" to InstrumentationTestTokens.prometheus,
            )) {
                mvc
                    .get("/internal/v1/app-access/check" + path) {
                        header("Host", appHost)
                        header("Authorization", "Bearer " + token)
                        header("X-GSCode-Member-Id", "999")
                        cookie(Cookie("__Host-gscode_refresh", "synthetic-refresh"), Cookie("preference", "dark"))
                    }.andExpect {
                        status { isOk() }
                        header {
                            string("Authorization", "")
                            string("Cookie", "preference=dark")
                            string("X-GSCode-Member-Id", "")
                        }
                    }
                mvc
                    .get("/internal/v1/app-access/check" + path) {
                        header("Host", appHost)
                    }.andExpect { status { isUnauthorized() } }
            }
        }
    }

    @Test
    fun serviceTokensCannotAuthorizeStoppedMissingOrUndeployedApps() {
        val token = "Bearer " + InstrumentationTestTokens.health
        mvc
            .get("/internal/v1/app-access/check/actuator/health") {
                header("Host", "unknown.gscode.co.kr")
                header("Authorization", token)
            }.andExpect { status { isNotFound() } }
        // 중지된 앱은 공개 주소를 닫습니다. 확인용 주소는 담당자가 고쳐 다시 배포할 수 있게 열어 둡니다(S15P31A406-399).
        jdbc.update("UPDATE app SET status = 'STOPPED' WHERE domain = 'sales'")
        cache.invalidateApps()
        mvc
            .get("/internal/v1/app-access/check/actuator/health") {
                header("Host", host)
                header("Authorization", token)
            }.andExpect { status { isOk() } }
        jdbc.update("UPDATE app SET status = 'ARCHIVED' WHERE domain = 'sales'")
        cache.invalidateApps()
        for (appHost in listOf(host, "sales.gscode.co.kr")) {
            mvc
                .get("/internal/v1/app-access/check/actuator/health") {
                    header("Host", appHost)
                    header("Authorization", token)
                }.andExpect { status { isNotFound() } }
        }
        jdbc.update("UPDATE app SET status = 'OPERATING', develop_image_name = NULL, deploy_image_name = NULL WHERE domain = 'sales'")
        cache.invalidateApps()
        mvc
            .get("/internal/v1/app-access/check/actuator/health") {
                header("Host", host)
                header("Authorization", token)
            }.andExpect { status { isNotFound() } }
    }

    @Test
    fun fullBrowserHandoffPreservesUrlAndCookieIsBoundToHostAndLoginSession() {
        val cookie = appCookie(owner)
        mvc
            .get("/internal/v1/app-access/check/") {
                header("Host", host)
                cookie(cookie)
            }.andExpect { status { isOk() } }
        mvc
            .get("/internal/v1/app-access/check/") {
                header("Host", "sales.gscode.co.kr")
                cookie(cookie)
            }.andExpect { status { isUnauthorized() } }
        sessions.logoutBrowser(owner.browserToken)
        mvc
            .get("/internal/v1/app-access/check/") {
                header("Host", host)
                cookie(cookie)
            }.andExpect { status { isUnauthorized() } }
        mvc
            .post("/api/v1/auth/browser-token") {
                header("Origin", "https://gscode.localhost:5173")
                header("X-CSRF-Protection", "1")
                cookie(Cookie(BrowserCookies.NAME, assertNotNull(owner.browserToken)))
            }.andExpect { status { isUnauthorized() } }
    }

    @Test
    fun appShellReadsNamesOnlyOnItsOwnHostAndLogoutEndsTheLoginSession() {
        val cookie = appCookie(owner)
        mvc
            .get("/_gscode/auth/session") {
                header("Host", host)
                cookie(cookie)
            }.andExpect {
                status { isOk() }
                header { string("Cache-Control", "no-store") }
                jsonPath("$.appName") { value("sales") }
                jsonPath("$.memberName") { value("테스트 사용자") }
                jsonPath("$.role") { value("DEVELOPER") }
                jsonPath("$.homeUrl") { value("https://gscode.localhost:5173/") }
                jsonPath("$.environment") { value("DEV") }
                jsonPath("$.memberId") { doesNotExist() }
            }
        // 공개 주소의 머리말은 PROD를 받아 Preview 배지를 붙이지 않습니다.
        mvc
            .get("/_gscode/auth/session") {
                header("Host", "sales.gscode.co.kr")
                cookie(appCookie(owner, "sales.gscode.co.kr"))
            }.andExpect {
                status { isOk() }
                jsonPath("$.environment") { value("PROD") }
            }
        mvc
            .get("/_gscode/auth/session") {
                header("Host", "sales.gscode.co.kr")
                cookie(cookie)
            }.andExpect { status { isUnauthorized() } }
        mvc
            .get("/_gscode/auth/session") {
                header("Host", host)
                header("Origin", "https://evil.gscode.co.kr")
                cookie(cookie)
            }.andExpect { status { isForbidden() } }
        // 다른 출처나 Origin 없는 로그아웃은 받지 않습니다.
        for (origin in listOf(null, "https://sales.gscode.co.kr")) {
            mvc
                .post("/_gscode/auth/logout") {
                    header("Host", host)
                    origin?.let { header("Origin", it) }
                    cookie(cookie)
                }.andExpect { status { isForbidden() } }
        }
        mvc
            .get("/internal/v1/app-access/check/") {
                header("Host", host)
                cookie(cookie)
            }.andExpect { status { isOk() } }
        val logout =
            mvc
                .post("/_gscode/auth/logout") {
                    header("Host", host)
                    header("Origin", "https://" + host)
                    cookie(cookie)
                }.andExpect { status { isNoContent() } }
                .andReturn()
                .response
        val cleared = assertNotNull(logout.getHeader("Set-Cookie"))
        assertTrue(cleared.startsWith(BrowserCookies.NAME + "=;") && cleared.contains("Max-Age=0"))
        mvc
            .get("/internal/v1/app-access/check/") {
                header("Host", host)
                cookie(cookie)
            }.andExpect { status { isUnauthorized() } }
        // 같은 로그인 세션이므로 플랫폼 쿠키도 끝납니다.
        mvc
            .post("/api/v1/auth/browser-token") {
                header("Origin", "https://gscode.localhost:5173")
                header("X-CSRF-Protection", "1")
                cookie(Cookie(BrowserCookies.NAME, assertNotNull(owner.browserToken)))
            }.andExpect { status { isUnauthorized() } }
        mvc
            .get("/_gscode/auth/session") {
                header("Host", host)
                cookie(cookie)
            }.andExpect { status { isUnauthorized() } }
    }

    @Test
    fun otherDeveloperCannotOpenDevelopmentButCanOpenPublicAndReviewerCanOpenDevelopment() {
        val other = login("other")
        val start = mvc.get("/_gscode/auth/start") { header("Host", host) }.andReturn().response
        val location = URI(assertNotNull(start.redirectedUrl))
        mvc
            .get(location.rawPath + "?" + location.rawQuery) {
                header("Host", "auth.gscode.co.kr")
                cookie(Cookie(BrowserCookies.NAME, assertNotNull(other.browserToken)))
            }.andExpect { status { isForbidden() } }
        appCookie(other, "sales.gscode.co.kr")
        jdbc.update("UPDATE member SET role = 'REVIEWER' WHERE sso_subject = 'other'")
        cache.invalidateMembers()
        appCookie(other)
    }

    /** Redis 권한 캐시의 회원 역할이 바뀌어 있어도 플랫폼 JWT와 앱 접근은 DB의 현재 역할을 따릅니다(V4-EDGE-01, S15P31A406-548). */
    @Test
    fun alteredMemberRoleInAccessCacheDoesNotChangeIssuedRoleOrAppAccess() {
        val other = login("other")
        val otherId = requireNotNull(jdbc.queryForObject("SELECT member_id FROM member WHERE sso_subject = 'other'", Long::class.java))
        val kind = kr.co.gscode.auth.accesscache.repository.AccessCacheKind.MEMBERS
        val generation = cacheStore.read(kind, otherId.toString(), System.currentTimeMillis()).generation
        redis.opsForHash<String, String>().putAll(
            "auth:{access-cache}:members:data:v2:$otherId",
            mapOf("generation" to generation, "value" to """{"id":$otherId,"role":"ADMIN","active":true}"""),
        )

        val token = sessions.browserAccess(other.browserToken).accessToken
        assertEquals(
            setOf(kr.co.gscode.common.auth.PlatformRole.DEVELOPER),
            PlatformPrincipal.from(decoder.decode(token)).roles,
        )
        // 확인용 주소는 담당자·심사자·관리자만 엽니다. DB 역할이 DEVELOPER이면 캐시가 ADMIN이어도 403입니다.
        val start = mvc.get("/_gscode/auth/start") { header("Host", host) }.andReturn().response
        val location = URI(assertNotNull(start.redirectedUrl))
        mvc
            .get(location.rawPath + "?" + location.rawQuery) {
                header("Host", "auth.gscode.co.kr")
                cookie(Cookie(BrowserCookies.NAME, assertNotNull(other.browserToken)))
            }.andExpect { status { isForbidden() } }
    }

    @Test
    fun publicAddressFollowsTheAccessScopeOfTheLatestApprovedPublishRequest() {
        val publicHost = "sales.gscode.co.kr"
        val other = login("other")
        val otherId = requireNotNull(jdbc.queryForObject("SELECT member_id FROM member WHERE sso_subject = 'other'", Long::class.java))
        val appId = requireNotNull(jdbc.queryForObject("SELECT app_id FROM app WHERE domain = 'sales'", Long::class.java))
        val ownerId = requireNotNull(jdbc.queryForObject("SELECT owner_id FROM app WHERE app_id = ?", Long::class.java, appId))

        fun request(
            status: String,
            closedHoursAgo: Long?,
            companyWide: Boolean,
            departments: List<String> = emptyList(),
            memberIds: List<Long> = emptyList(),
        ) {
            val id =
                requireNotNull(
                    jdbc.queryForObject(
                        """
                        INSERT INTO publish_request
                            (app_id, requester_id, image_name, change_log, status, closed_at, access_company_wide, promotion_step, promotion_error)
                        VALUES (?, ?, 'public-image', '변경', ?::publish_request_status, now() - make_interval(hours => ?), ?,
                            CASE WHEN ? = 'PROMOTION_FAILED' THEN 'MIGRATE'::promotion_step END,
                            CASE WHEN ? = 'PROMOTION_FAILED' THEN '마이그레이션 실패' END)
                        RETURNING publish_request_id
                        """.trimIndent(),
                        Long::class.java,
                        appId,
                        ownerId,
                        status,
                        closedHoursAgo?.toInt(),
                        companyWide,
                        status,
                        status,
                    ),
                )
            departments.forEach { jdbc.update("INSERT INTO publish_request_access_department VALUES (?, ?)", id, it) }
            memberIds.forEach { jdbc.update("INSERT INTO publish_request_access_member VALUES (?, ?)", id, it) }
            cache.invalidateApps()
        }

        fun centralStatus(): Int {
            val start = mvc.get("/_gscode/auth/start") { header("Host", publicHost) }.andReturn().response
            val location = URI(assertNotNull(start.redirectedUrl))
            return mvc
                .get(location.rawPath + "?" + location.rawQuery) {
                    header("Host", "auth.gscode.co.kr")
                    cookie(Cookie(BrowserCookies.NAME, assertNotNull(other.browserToken)))
                }.andReturn()
                .response.status
        }

        // 배포 플랫폼(앱 스토어·상세·MCP)이 쓰는 공유 DB 함수도 같은 답을 내야 합니다(S15P31A406-424).
        fun allowed(memberId: Long) = jdbc.queryForObject("SELECT app_access_allowed(?, ?)", Boolean::class.java, appId, memberId)

        fun expectOpen(open: Boolean) {
            assertEquals(if (open) 302 else 403, centralStatus())
            assertEquals(open, allowed(otherId))
        }

        // 승인된 공개 요청이 없거나 범위 기능 전 요청(기본값 사내 전체)만 있으면 사내 전체입니다.
        expectOpen(true)
        request("APPROVED", 10, companyWide = true)
        val cookie = appCookie(other, publicHost)

        // 최근 승인 요청이 담당자만 고른 범위면, 이미 받은 앱 쿠키도 다음 요청부터 403입니다.
        request("APPROVED", 5, companyWide = false, memberIds = listOf(ownerId))
        mvc
            .get("/internal/v1/app-access/check/") {
                header("Host", publicHost)
                cookie(cookie)
            }.andExpect { status { isForbidden() } }
        expectOpen(false)
        // 심사 중·보완 요청·전환 실패 요청은 범위를 바꾸지 않습니다.
        request("PENDING", null, companyWide = true)
        request("CHANGE_REQUIRED", 1, companyWide = true)
        request("PROMOTION_FAILED", 1, companyWide = true)
        expectOpen(false)

        // 부서로 고르면 회원의 부서로 판정합니다(회원 캐시가 부서를 담음). 담당자는 범위와 상관없이 엽니다.
        jdbc.update("UPDATE publish_request SET status = 'CANCELED', closed_at = now() WHERE status = 'PENDING'")
        request("APPROVED", 4, companyWide = false, departments = listOf("재무팀"))
        expectOpen(false)
        jdbc.update("UPDATE member SET department = '재무팀' WHERE member_id = ?", otherId)
        cache.invalidateMembers()
        expectOpen(true)
        appCookie(owner, publicHost)
        assertEquals(true, allowed(ownerId))

        // 기준은 승인(closed_at)이 가장 늦은 요청입니다. ID가 더 커도 먼저 승인된 요청이면 쓰지 않습니다.
        request("APPROVED", 6, companyWide = false, memberIds = listOf(ownerId))
        expectOpen(true)
        // 사용자로 고른 범위도 엽니다.
        jdbc.update("UPDATE member SET department = '영업팀' WHERE member_id = ?", otherId)
        cache.invalidateMembers()
        request("APPROVED", 3, companyWide = false, departments = listOf("재무팀"), memberIds = listOf(otherId))
        expectOpen(true)
    }

    @Test
    fun parallelCallbacksHaveExactlyOneWinnerAndCannotReuseCodeOrMoveItToAnotherBrowser() {
        val pending = pending(owner)
        val url = URI(pending.url)
        mvc.get(url.rawPath + "?" + url.rawQuery) { header("Host", host) }.andExpect { status { isBadRequest() } }
        val barrier = CyclicBarrier(2)
        val statuses =
            Executors.newFixedThreadPool(2).use { pool ->
                (1..2)
                    .map {
                        pool.submit(
                            Callable {
                                barrier.await()
                                callback(pending).andReturn().response.status
                            },
                        )
                    }.map { it.get() }
                    .sorted()
            }
        assertEquals(listOf(302, 400), statuses)
        callback(pending).andExpect { status { isBadRequest() } }
    }

    @Test
    fun independentTabFlowsFinishInEitherOrderAndRoleChangeOrAppStopIsImmediate() {
        val first = pending(owner)
        val second = pending(owner)
        callback(second).andExpect { status { isFound() } }
        callback(first).andExpect { status { isFound() } }
        val cookie = appCookie(owner)
        // 중지된 앱의 확인용 주소는 담당자에게 열려 있으므로(S15P31A406-399) 보관 상태로 닫히는지 봅니다.
        jdbc.update("UPDATE app SET status = 'ARCHIVED' WHERE domain = 'sales'")
        cache.invalidateApps()
        mvc
            .get("/internal/v1/app-access/check/") {
                header("Host", host)
                cookie(cookie)
            }.andExpect { status { isNotFound() } }
        jdbc.update("UPDATE app SET status = 'OPERATING' WHERE domain = 'sales'")
        cache.invalidateApps()
        sessions.revokeMember(
            requireNotNull(jdbc.queryForObject("SELECT member_id FROM member WHERE sso_subject = 'owner'", Long::class.java)),
        )
        cache.invalidateMembers()
        mvc
            .get("/internal/v1/app-access/check/") {
                header("Host", host)
                cookie(cookie)
            }.andExpect { status { isUnauthorized() } }
    }

    /** 로그인 전 앱 로그인 시작은 Redis에 아무것도 쓰지 않습니다(S15P31A406-600). 쿠키를 보내지 않아도 서버에 쌓이는 것이 없습니다. */
    @Test
    fun anonymousAppLoginStartsWriteNothingToRedisEvenWithoutCookies() {
        val before = redis.keys("*")
        repeat(30) {
            val start =
                mvc
                    .get("/_gscode/auth/start") {
                        header("Host", host)
                        param("returnPath", "/report")
                    }.andExpect { status { isFound() } }
                    .andReturn()
                    .response
            // 흐름 쿠키를 보내지 않는 클라이언트도 막을 필요가 없습니다. 상태는 브라우저 쪽에만 있습니다.
            val location = URI(assertNotNull(start.redirectedUrl))
            mvc
                .get(location.rawPath + "?" + location.rawQuery) { header("Host", "auth.gscode.co.kr") }
                .andExpect { status { isFound() } }
        }
        assertEquals(before, redis.keys("*"))
        assertTrue(redis.keys("auth:app-flow:*").isEmpty())
        // 중앙 로그인을 확인한 뒤에야 일회용 코드 하나를 둡니다.
        val pending = pending(owner)
        assertEquals(1, redis.keys("auth:app-flow:*").size)
        callback(pending).andExpect { status { isFound() } }
        assertTrue(redis.keys("auth:app-flow:*").isEmpty())
    }

    @Test
    fun appLoginStateAndFlowCookieAreEncryptedBoundToTheirFlowAndHostAndUsedOnce() {
        val first = pending(owner)
        val second = pending(owner)
        // state·흐름 쿠키는 JWE라 앱 호스트와 돌아갈 경로가 보이지 않습니다.
        val callbackUrl = URI(first.url)
        assertEquals(host, callbackUrl.host)
        assertFalse(first.flowCookie.value.contains("dashboard"))
        // 다른 흐름의 쿠키 값을 이 흐름 이름으로 보내면 거절합니다.
        callback(first.copy(flowCookie = Cookie(first.flowCookie.name, second.flowCookie.value)))
            .andExpect { status { isBadRequest() } }
        // 쿠키 없이·다른 앱 호스트로는 완료하지 못합니다.
        mvc.get(callbackUrl.rawPath + "?" + callbackUrl.rawQuery) { header("Host", host) }.andExpect { status { isBadRequest() } }
        callback(first, "sales.gscode.co.kr").andExpect { status { isBadRequest() } }
        // 코드를 바꾸면 거절하고, 맞는 값은 한 번만 성공합니다.
        val wrongCode = Regex("code=[a-f0-9]{64}").replace(first.url, "code=" + "0".repeat(64))
        callback(first.copy(url = wrongCode)).andExpect { status { isBadRequest() } }
        callback(first).andExpect { status { isFound() } }
        callback(first).andExpect { status { isBadRequest() } }
        callback(second).andExpect { status { isFound() } }
        // 고친 state는 인증 주소가 받지 않습니다.
        val start = mvc.get("/_gscode/auth/start") { header("Host", host) }.andReturn().response
        val login = URI(assertNotNull(start.redirectedUrl))
        val state = login.rawQuery.substringAfter("state=")
        val parts = state.split('.').toMutableList()
        parts[3] = parts[3].replaceRange(0, 1, if (parts[3][0] == 'A') "B" else "A")
        mvc
            .get("/api/v1/auth/apps/login?state=" + parts.joinToString(".")) {
                header("Host", "auth.gscode.co.kr")
                cookie(Cookie(BrowserCookies.NAME, assertNotNull(owner.browserToken)))
            }.andExpect { status { isBadRequest() } }
        // 같은 흐름을 두 번 연결하지 못합니다(두 번째 코드는 발급하지 않음).
        mvc
            .get(login.rawPath + "?" + login.rawQuery) {
                header("Host", "auth.gscode.co.kr")
                cookie(Cookie(BrowserCookies.NAME, assertNotNull(owner.browserToken)))
            }.andExpect { status { isFound() } }
        mvc
            .get(login.rawPath + "?" + login.rawQuery) {
                header("Host", "auth.gscode.co.kr")
                cookie(Cookie(BrowserCookies.NAME, assertNotNull(owner.browserToken)))
            }.andExpect { status { isConflict() } }
    }

    @Test
    fun expiredAppLoginStateIsRejectedAndLongReturnPathsFallBackToTheAppHome() {
        // 같은 키로 11분 전에 만든 흐름은 인증 주소가 받지 않습니다.
        val past = Clock.fixed(Instant.now().minus(Duration.ofMinutes(11)), ZoneOffset.UTC)
        val codec =
            kr.co.gscode.auth.loginstate.LoginStateCodec(
                kr.co.gscode.auth.loginstate
                    .LoginStateProperties(LOGIN_STATE_KEY),
                past,
            )
        val expired =
            kr.co.gscode.auth.appaccess.repository
                .AppLoginFlowRepository(redis, codec, past)
                .create(host, "/dashboard")
        mvc
            .get("/api/v1/auth/apps/login?state=" + expired.state) {
                header("Host", "auth.gscode.co.kr")
                cookie(Cookie(BrowserCookies.NAME, assertNotNull(owner.browserToken)))
            }.andExpect { status { isBadRequest() } }
        assertTrue(redis.keys("auth:app-flow:*").isEmpty())
        // 돌아갈 경로가 1,024자를 넘으면 흐름 쿠키가 커지지 않게 앱 첫 화면으로 돌아갑니다.
        val longPath = "/report?q=" + "a".repeat(1100)
        val start =
            mvc
                .get("/_gscode/auth/start") {
                    header("Host", host)
                    param("returnPath", longPath)
                }.andExpect { status { isFound() } }
                .andReturn()
                .response
        val flowHeader = assertNotNull(start.getHeader("Set-Cookie"))
        val flowCookie = Cookie(flowHeader.substringBefore('='), flowHeader.substringAfter('=').substringBefore(';'))
        val location = URI(assertNotNull(start.redirectedUrl))
        val central =
            mvc
                .get(location.rawPath + "?" + location.rawQuery) {
                    header("Host", "auth.gscode.co.kr")
                    cookie(Cookie(BrowserCookies.NAME, assertNotNull(owner.browserToken)))
                }.andReturn()
                .response
        callback(Pending(assertNotNull(central.redirectedUrl), flowCookie)).andExpect {
            status { isFound() }
            redirectedUrl("https://$host/")
        }
    }

    @Test
    fun pendingAppLoginsPerBrowserAreBoundedByCountAndCookieSize() {
        val cookies =
            (1..kr.co.gscode.auth.appaccess.controller.AppAccessController.MAX_FLOWS).map {
                val header =
                    assertNotNull(
                        mvc
                            .get("/_gscode/auth/start") { header("Host", host) }
                            .andReturn()
                            .response
                            .getHeader("Set-Cookie"),
                    )
                Cookie(header.substringBefore('='), header.substringAfter('=').substringBefore(';'))
            }
        mvc
            .get("/_gscode/auth/start") {
                header("Host", host)
                cookie(*cookies.toTypedArray())
            }.andExpect { status { isTooManyRequests() } }
        mvc
            .get("/_gscode/auth/start") {
                header("Host", host)
                cookie(*cookies.take(2).toTypedArray())
            }.andExpect { status { isFound() } }
        // 개수가 적어도 흐름 쿠키 합계가 크면(긴 경로) 새 로그인을 받지 않습니다.
        val large = Cookie(BrowserCookies.FLOW_PREFIX + "x".repeat(43), "y".repeat(3100))
        mvc
            .get("/_gscode/auth/start") {
                header("Host", host)
                cookie(large)
            }.andExpect { status { isTooManyRequests() } }
    }

    @Test
    fun crossOriginConcurrentAccessTokenRequestsDoNotRotateOrRevokeSession() {
        val tokens =
            Executors.newFixedThreadPool(8).use { pool ->
                (1..20).map { pool.submit(Callable { sessions.browserAccess(owner.browserToken).accessToken }) }.map { it.get() }
            }
        val principal = PlatformPrincipal.from(decoder.decode(tokens.first()))
        assertEquals(1L, assertNotNull(loginSessions.session(principal.sessionId)).version)
        assertTrue(tokens.all { PlatformPrincipal.from(decoder.decode(it)).sessionId == principal.sessionId })
        val pending = pending(owner)
        sessions.logoutBrowser(owner.browserToken)
        callback(pending).andExpect { status { isUnauthorized() } }
        assertFalse(sessions.isActive(principal.sessionId, principal.memberId))
    }

    @Test
    fun missingDomainIs404AndCookieEndpointsRequireCsrfEvenWhenBrowserIsLoggedIn() {
        mvc.get("/internal/v1/app-access/check/") { header("Host", "not-an-app.example.invalid") }.andExpect { status { isNotFound() } }
        mvc
            .post("/api/v1/auth/browser-token") {
                cookie(Cookie(BrowserCookies.NAME, assertNotNull(owner.browserToken)))
            }.andExpect { status { isForbidden() } }
        mvc
            .post("/api/v1/auth/browser-token") {
                header("Origin", "https://evil.gscode.co.kr")
                header("X-CSRF-Protection", "1")
                cookie(Cookie(BrowserCookies.NAME, assertNotNull(owner.browserToken)))
            }.andExpect { status { isForbidden() } }
    }

    @Test
    fun loggedOutBrowserIsSentToLoginBeforeLearningWhetherAppExistsOrIsStopped() {
        // 중지된 앱의 확인용 주소는 담당자에게 열리므로(S15P31A406-399) 닫힌 앱으로 보관된 앱을 씁니다.
        jdbc.update("UPDATE app SET status = 'ARCHIVED' WHERE domain = 'sales'")
        cache.invalidateApps()
        for (appHost in listOf(host, "unknown.gscode.co.kr", "unknown.dev.gscode.co.kr")) {
            mvc.get("/internal/v1/app-access/check/") { header("Host", appHost) }.andExpect { status { isUnauthorized() } }
            mvc
                .get("/internal/v1/app-access/check/report") {
                    header("Host", appHost)
                    header("Sec-Fetch-Mode", "navigate")
                    header("Sec-Fetch-Dest", "document")
                }.andExpect {
                    status { isFound() }
                    redirectedUrl("https://" + appHost + "/_gscode/auth/start?returnPath=%2Freport")
                }
            val start =
                mvc
                    .get("/_gscode/auth/start") {
                        header("Host", appHost)
                        param("returnPath", "/report")
                    }.andExpect { status { isFound() } }
                    .andReturn()
                    .response
            val location = URI(assertNotNull(start.redirectedUrl))
            assertEquals("auth.gscode.co.kr", location.host)
            // 중앙에서도 로그인하지 않았으면 SSO로 보내고, 로그인한 뒤에야 없는 앱·멈춘 앱의 404를 보여 줍니다.
            mvc
                .get(location.rawPath + "?" + location.rawQuery) { header("Host", "auth.gscode.co.kr") }
                .andExpect {
                    status { isFound() }
                    redirectedUrl("/api/v1/auth/sso/login?appState=" + location.rawQuery.substringAfter("state="))
                }
            mvc
                .get(location.rawPath + "?" + location.rawQuery) {
                    header("Host", "auth.gscode.co.kr")
                    cookie(Cookie(BrowserCookies.NAME, assertNotNull(owner.browserToken)))
                }.andExpect { status { isNotFound() } }
        }
    }

    @Autowired lateinit var browserProperties: kr.co.gscode.auth.session.config.AuthProperties

    @Test
    fun portalIframeCompletesAppLoginInsideTheFrameAndOnlyRedirectsMayBeFramedByThePortal() {
        val portal = URI(browserProperties.successUrl).let { it.scheme + "://" + it.rawAuthority }
        val framedRedirect = "default-src 'none'; frame-ancestors $portal; base-uri 'none'"
        val iframe: org.springframework.test.web.servlet.MockHttpServletRequestDsl.() -> Unit = {
            header("Sec-Fetch-Mode", "navigate")
            header("Sec-Fetch-Dest", "iframe")
        }
        // 앱 쿠키가 없는 iframe 요청도 문서 이동처럼 앱의 로그인 시작으로 보냅니다.
        mvc
            .get("/internal/v1/app-access/check/dashboard?a=1") {
                header("Host", host)
                iframe()
            }.andExpect {
                status { isFound() }
                redirectedUrl("https://" + host + "/_gscode/auth/start?returnPath=%2Fdashboard%3Fa%3D1")
                header { string("Content-Security-Policy", framedRedirect) }
            }
        val start =
            mvc
                .get("/_gscode/auth/start") {
                    header("Host", host)
                    param("returnPath", "/dashboard?a=1")
                    iframe()
                }.andExpect {
                    status { isFound() }
                    header { string("Content-Security-Policy", framedRedirect) }
                }.andReturn()
                .response
        // 흐름 쿠키는 앱 호스트 전용(__Host-)이고 SameSite=Lax라 같은 사이트의 포털 iframe에서도 저장·전송됩니다.
        val flowHeader = assertNotNull(start.getHeader("Set-Cookie"))
        assertTrue(flowHeader.startsWith(BrowserCookies.FLOW_PREFIX) && flowHeader.contains("SameSite=Lax"))
        val flowCookie = Cookie(flowHeader.substringBefore('='), flowHeader.substringAfter('=').substringBefore(';'))
        val login = URI(assertNotNull(start.redirectedUrl))
        val central =
            mvc
                .get(login.rawPath + "?" + login.rawQuery) {
                    header("Host", "auth.gscode.co.kr")
                    cookie(Cookie(BrowserCookies.NAME, assertNotNull(owner.browserToken)))
                    iframe()
                }.andExpect {
                    status { isFound() }
                    header { string("Content-Security-Policy", framedRedirect) }
                }.andReturn()
                .response
        val callback = URI(assertNotNull(central.redirectedUrl))
        assertEquals(host, callback.host)
        val done =
            mvc
                .get(callback.rawPath + "?" + callback.rawQuery) {
                    header("Host", host)
                    cookie(flowCookie)
                    iframe()
                }.andExpect {
                    status { isFound() }
                    redirectedUrl("https://" + host + "/dashboard?a=1")
                    header { string("Content-Security-Policy", framedRedirect) }
                }.andReturn()
                .response
        val appHeader = done.getHeaders("Set-Cookie").first { it.startsWith(BrowserCookies.NAME + "=") }
        assertTrue(appHeader.contains("SameSite=Lax") && appHeader.contains("Secure") && !appHeader.contains("Domain="))
        mvc
            .get("/internal/v1/app-access/check/dashboard?a=1") {
                header("Host", host)
                cookie(Cookie(BrowserCookies.NAME, appHeader.substringAfter('=').substringBefore(';')))
                iframe()
            }.andExpect {
                status { isOk() }
                // 리다이렉트가 아닌 응답은 계속 어느 프레임에도 열리지 않습니다.
                header { string("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'; base-uri 'none'") }
            }
    }

    @Test
    fun iframeWithoutCentralLoginGetsLoginRequiredPageWhileDocumentStillGoesToSso() {
        val start =
            mvc
                .get("/_gscode/auth/start") {
                    header("Host", host)
                    param("returnPath", "/")
                }.andReturn()
                .response
        val login = URI(assertNotNull(start.redirectedUrl))
        val path = login.rawPath + "?" + login.rawQuery
        // Entra는 iframe에 뜨지 않으므로 SSO로 보내지 않고, 포털이 창 전체 이동을 고르도록 로그인 필요를 알립니다.
        mvc
            .get(path) {
                header("Host", "auth.gscode.co.kr")
                header("Sec-Fetch-Mode", "navigate")
                header("Sec-Fetch-Dest", "iframe")
            }.andExpect {
                status { isUnauthorized() }
                header { doesNotExist("Location") }
                content { string(org.hamcrest.Matchers.containsString("status:401,reason:'login-required'}")) }
            }
        // 창 전체로 다시 연 문서 이동은 같은 흐름으로 SSO에 갑니다. 흐름 상태는 그대로 남습니다.
        mvc
            .get(path) {
                header("Host", "auth.gscode.co.kr")
                header("Sec-Fetch-Mode", "navigate")
                header("Sec-Fetch-Dest", "document")
            }.andExpect {
                status { isFound() }
                redirectedUrl("/api/v1/auth/sso/login?appState=" + login.rawQuery.substringAfter("state="))
            }
        // 없는 흐름은 iframe이어도 로그인 필요가 아니라 잘못된 요청입니다.
        mvc
            .get("/api/v1/auth/apps/login?state=" + "a".repeat(64)) {
                header("Host", "auth.gscode.co.kr")
                header("Sec-Fetch-Dest", "iframe")
            }.andExpect { status { isBadRequest() } }
    }

    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    lateinit var appQueries: kr.co.gscode.auth.appaccess.repository.AppAccessRepository

    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    lateinit var memberQueries: kr.co.gscode.auth.session.repository.AuthRepository

    @Autowired lateinit var cacheStore: kr.co.gscode.auth.accesscache.repository.RedisAccessCacheStore

    @Autowired lateinit var dataSource: javax.sql.DataSource

    @Autowired lateinit var transactionManager: org.springframework.transaction.PlatformTransactionManager

    @Autowired lateinit var memberMemory: kr.co.gscode.auth.accesscache.service.MemberMemoryCache

    /**
     * 앱 정보는 Redis 캐시를 쓰고, 권한을 만드는 회원 역할은 DB에서 읽어 pod 메모리에만 짧게(1초) 둡니다
     * (S15P31A406-548, ADR 0059). 회원 무효화는 다음 요청이 바로 DB를 다시 읽게 합니다.
     */
    @Test
    fun repeatedAuthorizedRequestsUseRedisForAppAndShortMemoryCacheForMemberRole() {
        val cookie = appCookie(owner)
        val ownerId = requireNotNull(jdbc.queryForObject("SELECT member_id FROM member WHERE sso_subject = 'owner'", Long::class.java))
        cache.invalidateMembers()
        org.mockito.Mockito.clearInvocations(appQueries, memberQueries)
        repeat(5) {
            mvc
                .get("/internal/v1/app-access/check/assets/main.js") {
                    header("Host", host)
                    cookie(cookie)
                }.andExpect { status { isOk() } }
        }
        org.mockito.Mockito.verifyNoInteractions(appQueries)
        // 다섯 요청이 1초 TTL 경계에 걸쳐도 두 번을 넘지 않습니다(예전에는 요청마다 다섯 번).
        val memberReads = {
            org.mockito.Mockito
                .mockingDetails(memberQueries)
                .invocations
                .count { it.method.name == "member" }
        }
        assertTrue(memberReads() in 1..2, "member 조회 " + memberReads() + "회")
        org.mockito.Mockito.clearInvocations(memberQueries)
        cache.invalidateMembers()
        mvc
            .get("/internal/v1/app-access/check/assets/main.js") {
                header("Host", host)
                cookie(cookie)
            }.andExpect { status { isOk() } }
        org.mockito.Mockito
            .verify(memberQueries, org.mockito.Mockito.times(1))
            .member(ownerId)
        cache.invalidateApps()
        mvc
            .get("/internal/v1/app-access/check/") {
                header("Host", host)
                cookie(cookie)
            }.andExpect { status { isOk() } }
        org.mockito.Mockito
            .verify(appQueries, org.mockito.Mockito.times(1))
            .find("sales")
    }

    /**
     * 앱 요청 판정은 Redis를 한 번만 오갑니다(S15P31A406-598). 예전에는 브라우저 세션 GET, 로그인 세션 HGETALL,
     * 회원 세대 GET, 앱 캐시 EVALSHA로 네 번이었습니다. Lettuce가 서버로 보내는 명령을 세어 확인합니다.
     */
    @Test
    fun appRequestDecisionReadsRedisInOneRoundTrip() {
        val cookie = appCookie(owner)
        val factory = requireNotNull(redis.connectionFactory) as org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory
        val client = requireNotNull(factory.nativeClient)
        val sent = java.util.concurrent.CopyOnWriteArrayList<String>()
        val listener =
            object : io.lettuce.core.event.command.CommandListener {
                override fun commandStarted(event: io.lettuce.core.event.command.CommandStartedEvent) {
                    sent += event.command.type.toString()
                }
            }
        client.addListener(listener)
        // 명령 기록기는 새 연결에만 붙으므로 공유 연결을 새로 엽니다.
        factory.resetConnection()
        try {
            fun check(status: Int) =
                mvc
                    .get("/internal/v1/app-access/check/assets/main.js") {
                        header("Host", host)
                        cookie(cookie)
                    }.andExpect { status { isEqualTo(status) } }
            // 첫 요청은 스크립트를 서버에 올리느라(EVALSHA 실패 → EVAL) 한 번 더 오갈 수 있습니다.
            check(200)
            val reads = setOf("GET", "HGETALL", "HMGET", "EVALSHA", "EVAL")
            sent.clear()
            check(200)
            assertEquals(listOf("EVALSHA"), sent.filter { it in reads })
            // 거절되는 요청(로그인 세션 회수)도 판정에 필요한 값은 한 번에 읽습니다.
            val ownerId = jdbc.queryForObject("SELECT member_id FROM member WHERE sso_subject = 'owner'", Long::class.java)
            sessions.revokeMember(requireNotNull(ownerId))
            sent.clear()
            check(401)
            assertEquals(listOf("EVALSHA"), sent.filter { it in reads })
        } finally {
            client.removeListener(listener)
            factory.resetConnection()
        }
    }

    /**
     * 별도 SQL로 회원을 바꾸고 `gscode_access_changed`의 members 알림을 보내면, 알림을 받은 즉시 메모리의 회원 값을 지워
     * 다음 판정이 새 값을 씁니다(ADR 0059). 캐시 TTL이 지나서가 아니라 알림으로 지웠음을 메모리가 비었는지로 확인합니다.
     */
    @Test
    fun membersNotificationDropsCachedMemberSoTheNextDecisionUsesTheNewValue() {
        val cookie = appCookie(owner)
        val listener =
            kr.co.gscode.auth.accesscache.service.AccessCacheMaintenance(
                cache,
                dataSource,
                kr.co.gscode.auth.accesscache.config
                    .AccessCacheProperties(),
            )
        try {
            listener.receiveChanges()
            mvc
                .get("/internal/v1/app-access/check/assets/main.js") {
                    header("Host", host)
                    cookie(cookie)
                }.andExpect { status { isOk() } }
            assertTrue(memberMemory.size > 0)
            org.springframework.transaction.support.TransactionTemplate(transactionManager).executeWithoutResult {
                jdbc.update("UPDATE member SET status = 'INACTIVE' WHERE sso_subject = 'owner'")
                jdbc.query("SELECT pg_notify('gscode_access_changed', 'members')") { _, _ -> Unit }
            }
            val deadline = System.nanoTime() + 2_000_000_000
            do {
                listener.receiveChanges()
                if (memberMemory.size == 0) break
                Thread.sleep(10)
            } while (System.nanoTime() < deadline)
            assertEquals(0, memberMemory.size)
            mvc
                .get("/internal/v1/app-access/check/assets/main.js") {
                    header("Host", host)
                    cookie(cookie)
                }.andExpect { status { isUnauthorized() } }
        } finally {
            listener.close()
        }
    }

    @Test
    fun generationAndLockOwnershipPreventOldLoaderFromRepopulatingRedis() {
        val kind = kr.co.gscode.auth.accesscache.repository.AccessCacheKind.APPS
        val generation = cacheStore.read(kind, "sales", System.currentTimeMillis()).generation
        assertTrue(cacheStore.lock(kind, "sales", "old-loader"))
        redis.delete("auth:{access-cache}:apps:lock:sales")
        assertTrue(cacheStore.lock(kind, "sales", "new-loader"))
        assertFalse(cacheStore.write(kind, "sales", generation, "old-loader", "old", java.time.Duration.ofSeconds(30)))
        cacheStore.unlock(kind, "sales", "old-loader")
        assertFalse(cacheStore.lock(kind, "sales", "third-loader"))
        cache.invalidateApps()
        assertFalse(cacheStore.write(kind, "sales", generation, "new-loader", "old", java.time.Duration.ofSeconds(30)))
        cacheStore.unlock(kind, "sales", "new-loader")
    }

    @Test
    fun postgresInvalidationNotificationIsDeliveredAfterCommitAndNotAfterRollback() {
        val listener =
            kr.co.gscode.auth.accesscache.service.AccessCacheMaintenance(
                cache,
                dataSource,
                kr.co.gscode.auth.accesscache.config
                    .AccessCacheProperties(),
            )
        val kind = kr.co.gscode.auth.accesscache.repository.AccessCacheKind.APPS
        try {
            listener.receiveChanges()
            val before = cacheStore.read(kind, "sales", System.currentTimeMillis()).generation
            org.springframework.transaction.support.TransactionTemplate(transactionManager).executeWithoutResult {
                jdbc.query("SELECT pg_notify('gscode_access_changed', 'apps')") { _, _ -> Unit }
                it.setRollbackOnly()
            }
            listener.receiveChanges()
            assertEquals(before, cacheStore.read(kind, "sales", System.currentTimeMillis()).generation)
            org.springframework.transaction.support.TransactionTemplate(transactionManager).executeWithoutResult {
                jdbc.query("SELECT pg_notify('gscode_access_changed', 'apps')") { _, _ -> Unit }
            }
            val deadline = System.nanoTime() + 2_000_000_000
            var after: String
            do {
                listener.receiveChanges()
                after = cacheStore.read(kind, "sales", System.currentTimeMillis()).generation
                if (after != before) break
                Thread.sleep(10)
            } while (System.nanoTime() < deadline)
            kotlin.test.assertNotEquals(before, after)
        } finally {
            listener.close()
        }
    }

    @Test
    fun recentUsageWritesAreThrottledAcrossServersAndResumeAfterThirtySeconds() {
        val secondServer =
            kr.co.gscode.auth.accesscache.repository
                .RedisAccessCacheStore(redis)
        val now = 1_000_000L
        for (kind in kr.co.gscode.auth.accesscache.repository.AccessCacheKind.entries) {
            seedUsageCache(kind, "usage")
            assertEquals("current", cacheStore.read(kind, "usage", now).value)
            val hotKey = "auth:{access-cache}:" + kind.value + ":hot"
            assertTrue(redis.expire(hotKey, java.time.Duration.ofSeconds(120)))
            val expiryBefore = redis.getExpire(hotKey, java.util.concurrent.TimeUnit.MILLISECONDS)
            val writesBefore = usageWriteCounts()
            Executors.newFixedThreadPool(8).use { pool ->
                (1..128)
                    .map { offset ->
                        pool.submit(
                            Callable {
                                val server = if (offset % 2 == 0) cacheStore else secondServer
                                assertEquals("current", server.read(kind, "usage", now + offset).value)
                            },
                        )
                    }.forEach { it.get(5, java.util.concurrent.TimeUnit.SECONDS) }
            }
            cacheStore.read(kind, "usage", now + 29_999)
            cacheStore.read(kind, "usage", now - 1)
            assertEquals(now.toDouble(), redis.opsForZSet().score(hotKey, "usage"))
            assertEquals(writesBefore, usageWriteCounts())
            assertTrue(redis.getExpire(hotKey, java.util.concurrent.TimeUnit.MILLISECONDS) in 1..expiryBefore)

            val barrier = CyclicBarrier(8)
            Executors.newFixedThreadPool(8).use { pool ->
                (1..8)
                    .map {
                        pool.submit(
                            Callable {
                                barrier.await(5, java.util.concurrent.TimeUnit.SECONDS)
                                secondServer.read(kind, "usage", now + 30_000)
                            },
                        )
                    }.forEach { it.get(5, java.util.concurrent.TimeUnit.SECONDS) }
            }
            assertEquals((now + 30_000).toDouble(), redis.opsForZSet().score(hotKey, "usage"))
            assertEquals(writesBefore.map { it + 1 }, usageWriteCounts())
        }
    }

    @Test
    fun onlyCurrentPositiveForegroundHitsRecordUsageWithoutExtendingDataExpiry() {
        val kind = kr.co.gscode.auth.accesscache.repository.AccessCacheKind.APPS
        val now = 1_000_000L
        val hotKey = "auth:{access-cache}:apps:hot"
        seedUsageCache(kind, "positive")
        seedUsageCache(kind, "negative", "__missing__")
        val dataKey = "auth:{access-cache}:apps:data:v3:positive"
        assertTrue(redis.expire(dataKey, java.time.Duration.ofSeconds(5)))
        val expiryBefore = redis.getExpire(dataKey, java.util.concurrent.TimeUnit.MILLISECONDS)
        val writesBefore = usageWriteCounts()

        assertEquals("current", cacheStore.read(kind, "positive", now, false).value)
        assertEquals("__missing__", cacheStore.read(kind, "negative", now).value)
        kotlin.test.assertNull(cacheStore.read(kind, "absent", now).value)
        assertEquals(writesBefore, usageWriteCounts())
        assertTrue(redis.opsForZSet().range(hotKey, 0, -1).isNullOrEmpty())

        cacheStore.read(kind, "positive", now)
        assertEquals(setOf("positive"), redis.opsForZSet().range(hotKey, 0, -1))
        assertTrue(redis.getExpire(dataKey, java.util.concurrent.TimeUnit.MILLISECONDS) in 1..expiryBefore)
        val writesAfterHit = usageWriteCounts()
        cache.invalidateApps()
        kotlin.test.assertNull(cacheStore.read(kind, "positive", now + 30_000).value)
        assertEquals(writesAfterHit, usageWriteCounts())
        assertEquals(now.toDouble(), redis.opsForZSet().score(hotKey, "positive"))
        assertTrue(redis.getExpire(dataKey, java.util.concurrent.TimeUnit.MILLISECONDS) in 1..expiryBefore)
    }

    private fun seedUsageCache(
        kind: kr.co.gscode.auth.accesscache.repository.AccessCacheKind,
        key: String,
        value: String = "current",
    ) {
        val generation = cacheStore.read(kind, key, 0, false).generation
        assertTrue(cacheStore.lock(kind, key, "usage-seed"))
        try {
            assertTrue(cacheStore.write(kind, key, generation, "usage-seed", value, java.time.Duration.ofSeconds(30)))
        } finally {
            cacheStore.unlock(kind, key, "usage-seed")
        }
    }

    private fun usageWriteCounts(): List<Long> =
        requireNotNull(redis.connectionFactory).connection.use { connection ->
            val stats = requireNotNull(connection.serverCommands().info("commandstats"))
            listOf("zadd", "expire", "zremrangebyrank").map { name ->
                stats
                    .getProperty("cmdstat_" + name)
                    ?.substringAfter("calls=")
                    ?.substringBefore(',')
                    ?.toLong()
                    ?: 0L
            }
        }

    @Test
    fun allowedDocumentRequestsRecordVerifiedAppMemberAndEnvironmentOnceWithinFiveMinutes() {
        val cookies = listOf(host to appCookie(owner), "sales.gscode.co.kr" to appCookie(owner, "sales.gscode.co.kr"))
        Mockito.clearInvocations(dailyRecords)
        for ((appHost, browserCookie) in cookies) {
            repeat(3) {
                mvc
                    .get("/internal/v1/app-access/check/dashboard") {
                        header("Host", appHost)
                        header("Sec-Fetch-Mode", "navigate")
                        header("Sec-Fetch-Dest", "document")
                        header("X-GSCode-Member-Id", "999999")
                        cookie(browserCookie)
                    }.andExpect { status { isOk() } }
            }
            for (path in listOf("/api/data", "/assets/main.js")) {
                mvc
                    .get("/internal/v1/app-access/check" + path) {
                        header("Host", appHost)
                        cookie(browserCookie)
                    }.andExpect { status { isOk() } }
            }
        }
        mvc
            .get("/internal/v1/app-access/check/actuator/health") {
                header("Host", host)
                header("Authorization", "Bearer " + InstrumentationTestTokens.health)
                header("Sec-Fetch-Mode", "navigate")
                header("Sec-Fetch-Dest", "document")
            }.andExpect { status { isOk() } }
        finishRecords()
        assertEquals(listOf("DEV", "PROD"), jdbc.queryForList("SELECT env::text FROM app_daily_access ORDER BY env", String::class.java))
        val memberId = jdbc.queryForObject("SELECT member_id FROM member WHERE sso_subject = 'owner'", Long::class.java)
        assertEquals(listOf(memberId, memberId), jdbc.queryForList("SELECT member_id FROM app_daily_access", Long::class.java))
        val appId = jdbc.queryForObject("SELECT app_id FROM app WHERE domain = 'sales'", Long::class.java)
        assertEquals(listOf(appId, appId), jdbc.queryForList("SELECT app_id FROM app_daily_access", Long::class.java))
        Mockito
            .verify(dailyRecords, Mockito.times(2))
            .upsert(anyAccessRecord())
    }

    @Test
    fun failedRecordingKeepsAuthenticationAllowedAndNextDocumentRequestRetries() {
        val browserCookie = appCookie(owner)
        Mockito
            .doThrow(DataAccessResourceFailureException("unavailable"))
            .doCallRealMethod()
            .`when`(dailyRecords)
            .upsert(anyAccessRecord())
        repeat(2) { attempt ->
            mvc
                .get("/internal/v1/app-access/check/") {
                    header("Host", host)
                    header("Sec-Fetch-Mode", "navigate")
                    header("Sec-Fetch-Dest", "document")
                    cookie(browserCookie)
                }.andExpect { status { isOk() } }
            finishRecords()
            assertEquals(attempt.toLong(), jdbc.queryForObject("SELECT count(*) FROM app_daily_access", Long::class.java))
            assertEquals(attempt, redis.keys("auth:daily-access:*").size)
        }
    }

    @Test
    fun redisGateCoordinatesServersForFiveMinutesAndKstMidnightStartsAnotherRow() {
        val access = verifiedAccess()
        val start = Instant.parse("2026-10-23T14:54:59Z")
        val record =
            kr.co.gscode.auth.appaccess.service
                .AppAccessRecord(access, start)
        val servers =
            (1..2).map {
                AppDailyAccessRecorder(
                    dailyRecords,
                    kr.co.gscode.auth.appaccess.repository
                        .RedisDailyAccessGate(redis),
                    Executor { task -> task.run() },
                    Clock.fixed(start, ZoneOffset.UTC),
                )
            }
        Mockito.clearInvocations(dailyRecords)
        Executors.newFixedThreadPool(8).use { pool ->
            val barrier = CyclicBarrier(8)
            (0..7)
                .map { index ->
                    pool.submit(
                        Callable {
                            barrier.await(5, TimeUnit.SECONDS)
                            repeat(8) { servers[index % 2].record(access) }
                        },
                    )
                }.forEach { it.get(5, TimeUnit.SECONDS) }
        }
        Mockito
            .verify(dailyRecords, Mockito.times(1))
            .upsert(record)
        val key = dailyGate.key(record)
        assertTrue(redis.getExpire(key, TimeUnit.MILLISECONDS) in 290_000..300_000)

        fun recordAt(instant: Instant) =
            kr.co.gscode.auth.appaccess.service
                .AppDailyAccessRecorder(
                    dailyRecords,
                    dailyGate,
                    Executor { it.run() },
                    Clock.fixed(instant, ZoneOffset.UTC),
                ).record(access)
        recordAt(start.plusMillis(299_999))
        assertEquals(start, jdbc.queryForObject("SELECT last_accessed_at FROM app_daily_access", OffsetDateTime::class.java)?.toInstant())
        recordAt(start.plusSeconds(300))
        assertEquals(
            start.plusSeconds(300),
            jdbc.queryForObject("SELECT last_accessed_at FROM app_daily_access", OffsetDateTime::class.java)?.toInstant(),
        )
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM app_daily_access", Long::class.java))
        val nextDay = Instant.parse("2026-10-23T15:00:00Z")
        recordAt(nextDay)
        assertEquals(2L, jdbc.queryForObject("SELECT count(*) FROM app_daily_access", Long::class.java))
        assertEquals(
            listOf(Date.valueOf("2026-10-23"), Date.valueOf("2026-10-24")),
            jdbc.queryForList("SELECT access_date FROM app_daily_access ORDER BY access_date", Date::class.java),
        )
    }

    @Test
    fun upsertUsesGreatestForOutOfOrderEventsAndEnvironmentTotalsDeduplicateMembers() {
        val access = verifiedAccess()
        val latest = Instant.parse("2026-10-23T12:00:00Z")
        dailyRecords.upsert(
            kr.co.gscode.auth.appaccess.service
                .AppAccessRecord(access, latest),
        )
        dailyRecords.upsert(
            kr.co.gscode.auth.appaccess.service
                .AppAccessRecord(access, latest.minusSeconds(60)),
        )
        assertEquals(
            latest,
            jdbc.queryForObject("SELECT last_accessed_at FROM app_daily_access", OffsetDateTime::class.java)?.toInstant(),
        )
        dailyRecords.upsert(
            AppAccessRecord(
                access.copy(environment = AppAccessEnvironment.PROD),
                latest,
            ),
        )
        assertEquals(2L, jdbc.queryForObject("SELECT count(*) FROM app_daily_access", Long::class.java))
        assertEquals(1L, jdbc.queryForObject("SELECT count(DISTINCT member_id) FROM app_daily_access", Long::class.java))
    }

    @Test
    fun failedWriterCannotReleaseAnotherServersGateAndSuppressionDoesNotExtendTtl() {
        val event = AppAccessRecord(verifiedAccess(), Instant.parse("2026-10-23T12:00:00Z"))
        val secondServer = RedisDailyAccessGate(redis)
        val key = dailyGate.key(event)
        assertTrue(dailyGate.acquire(event, "old-writer"))
        redis.expire(key, Duration.ZERO)
        assertTrue(secondServer.acquire(event, "new-writer"))
        dailyGate.release(event, "old-writer")
        assertEquals("new-writer", redis.opsForHash<String, String>().get(key, "token"))
        redis.expire(key, Duration.ofSeconds(120))
        val before = redis.getExpire(key, TimeUnit.MILLISECONDS)
        assertFalse(dailyGate.acquire(event, "third-writer"))
        assertTrue(redis.getExpire(key, TimeUnit.MILLISECONDS) in 1..before)
        secondServer.release(event, "new-writer")
        assertTrue(dailyGate.acquire(event, "retry-writer"))
    }

    @Test
    fun delayedOldRequestDoesNotSuppressARequestThatArrivedFiveMinutesLater() {
        val access = verifiedAccess()
        val first = Instant.parse("2026-10-23T12:00:00Z")
        var delayed: Runnable? = null
        AppDailyAccessRecorder(dailyRecords, dailyGate, Executor { delayed = it }, Clock.fixed(first, ZoneOffset.UTC))
            .record(access)
        val later = first.plusSeconds(301)
        // 첫 요청이 큐에서 5분 넘게 기다린 뒤, 최신 요청과 연이어 처리되는 상황입니다.
        assertNotNull(delayed).run()
        AppDailyAccessRecorder(dailyRecords, dailyGate, Executor { it.run() }, Clock.fixed(later, ZoneOffset.UTC))
            .record(access)
        Mockito.clearInvocations(dailyRecords)
        AppDailyAccessRecorder(dailyRecords, dailyGate, Executor { it.run() }, Clock.fixed(first, ZoneOffset.UTC))
            .record(access)
        Mockito.verifyNoInteractions(dailyRecords)
        assertEquals(
            later,
            jdbc.queryForObject("SELECT last_accessed_at FROM app_daily_access", OffsetDateTime::class.java)?.toInstant(),
        )
    }

    @Test
    fun oldAppCachePayloadIsNotReadAsTheNewAppIdModel() {
        val cookie = appCookie(owner)
        redis.delete("auth:{access-cache}:apps:data:v3:sales")
        val kind = kr.co.gscode.auth.accesscache.repository.AccessCacheKind.APPS
        val generation = cacheStore.read(kind, "sales", System.currentTimeMillis()).generation
        val legacyKey = "auth:{access-cache}:apps:data:sales"
        redis.opsForHash<String, String>().putAll(
            legacyKey,
            mapOf(
                "generation" to generation,
                "value" to "{\"ownerId\":999999,\"status\":\"STOPPED\"}",
            ),
        )
        redis.expire(legacyKey, Duration.ofSeconds(30))
        Mockito.clearInvocations(appQueries)
        mvc
            .get("/internal/v1/app-access/check/") {
                header("Host", host)
                cookie(cookie)
            }.andExpect { status { isOk() } }
        Mockito.verify(appQueries).find("sales")
        assertEquals(jdbc.queryForObject("SELECT app_id FROM app WHERE domain = 'sales'", Long::class.java), cache.app("sales")?.appId)
        assertTrue(redis.hasKey(legacyKey))
    }

    @Test
    fun sharedSchemaHasConfirmedDailyAccessTableWithForeignKeysAndIndex() {
        dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement
                    .executeQuery(
                        "SELECT count(*) FROM pg_constraint WHERE conrelid = 'app_daily_access'::regclass AND contype IN ('p', 'f')",
                    ).use {
                        assertTrue(it.next())
                        assertEquals(3, it.getInt(1))
                    }
                statement.executeQuery("SELECT to_regclass('ix_app_daily_access_access_date')").use {
                    assertTrue(it.next())
                    assertNotNull(it.getString(1))
                }
                statement.executeQuery("SELECT enumlabel FROM pg_enum WHERE enumtypid = 'app_env'::regtype ORDER BY enumsortorder").use {
                    val values = mutableListOf<String>()
                    while (it.next()) values.add(it.getString(1))
                    assertEquals(listOf("DEV", "PROD"), values)
                }
            }
        }
    }

    @Test
    fun recordingWithRestrictedDatabaseRoleRequiresSelectInsertAndUpdatePrivileges() {
        val first = AppAccessRecord(verifiedAccess(), Instant.parse("2026-10-23T12:00:00Z"))
        dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.execute("CREATE ROLE auth_daily_access_writer_test NOLOGIN")
                try {
                    statement.execute("GRANT USAGE ON SCHEMA public TO auth_daily_access_writer_test")
                    statement.execute("GRANT USAGE ON TYPE app_env TO auth_daily_access_writer_test")
                    val single =
                        org.springframework.jdbc.datasource
                            .SingleConnectionDataSource(connection, true)
                    val writer =
                        AppDailyAccessRepository(
                            single,
                            org.springframework.jdbc.datasource
                                .DataSourceTransactionManager(single),
                        )

                    fun denied() {
                        statement.execute("SET ROLE auth_daily_access_writer_test")
                        try {
                            val failure = kotlin.test.assertFailsWith<org.springframework.dao.DataAccessException> { writer.upsert(first) }
                            assertEquals("42501", (failure.cause as java.sql.SQLException).sqlState)
                        } finally {
                            statement.execute("RESET ROLE")
                        }
                    }
                    denied()
                    statement.execute("GRANT INSERT, UPDATE ON app_daily_access TO auth_daily_access_writer_test")
                    denied()
                    statement.execute("GRANT SELECT ON app_daily_access TO auth_daily_access_writer_test")
                    statement.execute("SET ROLE auth_daily_access_writer_test")
                    writer.upsert(first)
                    writer.upsert(first.copy(accessedAt = first.accessedAt.plusSeconds(300)))
                } finally {
                    statement.execute("RESET ROLE")
                    statement.execute("DROP OWNED BY auth_daily_access_writer_test")
                    statement.execute("DROP ROLE auth_daily_access_writer_test")
                }
            }
        }
        assertEquals(
            first.accessedAt.plusSeconds(300),
            jdbc.queryForObject("SELECT last_accessed_at FROM app_daily_access", OffsetDateTime::class.java)?.toInstant(),
        )
    }

    private fun verifiedAccess() =
        AuthorizedAppAccess(
            requireNotNull(jdbc.queryForObject("SELECT app_id FROM app WHERE domain = 'sales'", Long::class.java)),
            AppAccessEnvironment.DEV,
            requireNotNull(jdbc.queryForObject("SELECT member_id FROM member WHERE sso_subject = 'owner'", Long::class.java)),
        )

    private fun anyAccessRecord(): AppAccessRecord =
        org.mockito.ArgumentMatchers.any(AppAccessRecord::class.java)
            ?: AppAccessRecord(
                kr.co.gscode.auth.appaccess.service
                    .AuthorizedAppAccess(1, AppAccessEnvironment.DEV, 1),
                Instant.EPOCH,
            )
}

@TestConfiguration(proxyBeanMethods = false)
class AppAccessTestConfiguration {
    @Bean
    @org.springframework.context.annotation.Primary
    fun instrumentationTestSigningKey() = InstrumentationTestTokens.key

    @Bean
    @ServiceConnection(name = "redis")
    fun redisContainer() = GenericContainer("redis:7.4-alpine").withExposedPorts(6379)

    // PostgreSQL 함수 본문을 Spring의 세미콜론 분리 없이 원본 그대로 실행합니다.
    @Bean
    @ServiceConnection
    fun postgresContainer() =
        PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:0.8.1-pg16").asCompatibleSubstituteFor("postgres"))
            // glibc의 en_US 정렬은 한글을 가나다순으로 놓지 않아, compose와 같이 코드 순서(C.UTF-8)로 초기화합니다.
            .withEnv("POSTGRES_INITDB_ARGS", "--locale=C.UTF-8")
            .withCopyFileToContainer(
                MountableFile.forClasspathResource("db/schema.sql"),
                "/docker-entrypoint-initdb.d/01-schema.sql",
            )
}
