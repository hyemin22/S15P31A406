package kr.co.gscode.auth

import jakarta.servlet.http.Cookie
import kr.co.gscode.auth.appaccess.controller.BrowserCookies
import kr.co.gscode.auth.session.config.AuthProperties
import kr.co.gscode.auth.session.service.SessionService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.net.URI
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

// S15P31A406-265: 검증된 SSO 정보의 저장부터 회원 API까지 실제 DB·Redis로 확인합니다.
@SpringBootTest(properties = ["server.ssl.enabled=false"])
@ActiveProfiles("local")
@AutoConfigureMockMvc
@Import(AuthTestConfiguration::class)
class LoginProfileSyncTests {
    @Autowired lateinit var sessions: SessionService

    @Autowired lateinit var jdbc: JdbcTemplate

    @Autowired lateinit var redis: StringRedisTemplate

    @Autowired lateinit var mvc: MockMvc

    @Autowired lateinit var browser: AuthProperties

    @BeforeEach
    fun clean() {
        requireNotNull(redis.connectionFactory).connection.use { it.serverCommands().flushDb() }
        jdbc.update("DELETE FROM member")
    }

    private fun profile(subject: String) =
        jdbc.queryForMap(
            """SELECT member_id, sso_subject, name, email, employee_no, department, role::text, status::text, created_at, updated_at
                FROM member WHERE sso_subject = ?""",
            subject,
        )

    @Test
    fun onlyTheRegistrationLoginCarriesTheNewMemberSignal() {
        val first = sessions.browserLogin("onboarding-first", "가입", "user@example.invalid", null)
        val memberId = assertNotNull(first.newMemberId)
        assertEquals(profile("onboarding-first")["member_id"], memberId)
        val reused = sessions.browserLogin("onboarding-first", "변경", "user@example.invalid", first.browserToken)
        assertEquals(first.browserToken, reused.browserToken)
        assertNull(reused.newMemberId)
        assertNull(sessions.browserLogin("onboarding-first", "변경", "user@example.invalid", null).newMemberId)
    }

    @Test
    fun concurrentRegistrationHasExactlyOneNewMemberSignal() {
        val barrier = CyclicBarrier(2)
        val grants =
            Executors.newFixedThreadPool(2).use { pool ->
                (1..2)
                    .map {
                        pool.submit(
                            Callable {
                                barrier.await(5, TimeUnit.SECONDS)
                                sessions.browserLogin("onboarding-concurrent", "가입", "user@example.invalid", null)
                            },
                        )
                    }.map { it.get(15, TimeUnit.SECONDS) }
            }
        assertEquals(1, grants.count { it.newMemberId != null })
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM member WHERE sso_subject = 'onboarding-concurrent'", Int::class.java))
        grants.forEach { assertNotNull(sessions.browserAccess(it.browserToken)) }
    }

    @Test
    fun appFirstRegistrationIsDeliveredOnlyToThePortalOnce() {
        val first = sessions.browserLogin("onboarding-app-first", "가입", "user@example.invalid", null)
        val memberId = assertNotNull(first.newMemberId)
        val portalOrigin = URI(browser.successUrl).let { "${it.scheme}://${it.rawAuthority}" }
        // 앱 인증·운영 관리의 인증 복원이 포털에 보낼 가입 신호를 소모하지 않습니다.
        assertNull(sessions.browserAccess(first.browserToken).newMemberId)
        val otherOrigin = browser.allowedOrigins.first { it != portalOrigin }
        mvc
            .post("/api/v1/auth/browser-token") {
                header("Origin", otherOrigin)
                header("X-CSRF-Protection", "1")
                cookie(Cookie(BrowserCookies.NAME, first.browserToken))
            }.andExpect {
                status { isOk() }
                jsonPath("$.data.newMemberId") { doesNotExist() }
            }
        repeat(2) { attempt ->
            mvc
                .post("/api/v1/auth/browser-token") {
                    header("Origin", portalOrigin)
                    header("X-CSRF-Protection", "1")
                    cookie(Cookie(BrowserCookies.NAME, first.browserToken))
                }.andExpect {
                    status { isOk() }
                    if (attempt == 0) {
                        jsonPath("$.data.newMemberId") { value(memberId) }
                    } else {
                        jsonPath("$.data.newMemberId") { doesNotExist() }
                    }
                    header { string("Cache-Control", "no-store") }
                }
        }
        val next = sessions.browserLogin("onboarding-app-first", "가입", "user@example.invalid", null)
        assertNull(sessions.browserAccess(next.browserToken, includeOnboarding = true).newMemberId)
    }

    @Test
    fun concurrentPortalRequestsConsumeTheSignupSignalExactlyOnce() {
        val first = sessions.browserLogin("onboarding-delivery-race", "가입", "user@example.invalid", null)
        val ids =
            Executors.newFixedThreadPool(4).use { pool ->
                (1..8)
                    .map {
                        pool.submit(Callable { sessions.browserAccess(first.browserToken, includeOnboarding = true).newMemberId })
                    }.map { it.get(15, TimeUnit.SECONDS) }
            }
        assertEquals(listOf(first.newMemberId), ids.filterNotNull())
    }

    @Test
    fun reloginUpdatesProfileAndPreservesMemberIdRoleStatusAndCreatedAt() {
        val subject = "${TestOidc.CORP_TENANT}:${TestOidc.OID}"
        val original = sessions.login(subject, "이전 이름", "old@example.invalid", "OLD-001", "이전 부서")
        jdbc.update("UPDATE member SET role = 'REVIEWER' WHERE sso_subject = ?", subject)
        val before = profile(subject)
        sessions.logout(original.token)

        val grant = sessions.login(subject, "변경 이름", "new@example.invalid", "NEW-001", "변경 부서")
        val after = profile(subject)

        assertEquals(before["member_id"], after["member_id"])
        assertEquals(before["sso_subject"], after["sso_subject"])
        assertEquals(before["role"], after["role"])
        assertEquals(before["status"], after["status"])
        assertEquals(before["created_at"], after["created_at"])
        assertEquals("변경 이름", after["name"])
        assertEquals("new@example.invalid", after["email"])
        assertEquals("NEW-001", after["employee_no"])
        assertEquals("변경 부서", after["department"])
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM member", Int::class.java))
        mvc
            .get("/api/v1/users/me") {
                header("Authorization", "Bearer " + sessions.refresh(grant.token).accessToken)
            }.andExpect {
                status { isOk() }
                jsonPath("$.data.memberId") { value(before["member_id"]) }
                jsonPath("$.data.name") { value("변경 이름") }
                jsonPath("$.data.email") { value("new@example.invalid") }
                jsonPath("$.data.employeeNo") { value("NEW-001") }
                jsonPath("$.data.department") { value("변경 부서") }
                jsonPath("$.data.role") { value("REVIEWER") }
            }
    }

    @Test
    fun reusedBrowserSessionStillUpdatesProfile() {
        val subject = "${TestOidc.CORP_TENANT}:${TestOidc.OID}"
        val original =
            sessions.browserLogin(subject, "이전 이름", "old@example.invalid", employeeNo = "OLD-001", existingBrowserToken = null)
        sessions.browserAccess(original.browserToken)

        val grant =
            sessions.browserLogin(
                subject,
                "변경 이름",
                "new@example.invalid",
                employeeNo = "NEW-001",
                existingBrowserToken = original.browserToken,
            )

        assertEquals(original.browserToken, grant.browserToken)
        assertEquals(original.expiresAt, grant.expiresAt)
        assertNull(grant.refresh)
        mvc
            .get("/api/v1/users/me") {
                header("Authorization", "Bearer " + sessions.browserAccess(grant.browserToken).accessToken)
            }.andExpect {
                status { isOk() }
                jsonPath("$.data.name") { value("변경 이름") }
                jsonPath("$.data.email") { value("new@example.invalid") }
                jsonPath("$.data.employeeNo") { value("NEW-001") }
            }
    }

    @Test
    fun profileUpdateDoesNotMergeMembersWithTheSameObjectIdNameOrEmailInAnotherTenant() {
        val corp = "${TestOidc.CORP_TENANT}:${TestOidc.OID}"
        val dev = "${TestOidc.TENANT}:${TestOidc.OID}"
        sessions.login(corp, "같은 이름", "same@example.invalid", "CORP-001")
        sessions.login(dev, "같은 이름", "same@example.invalid", "DEV-001")
        val corpBefore = profile(corp)
        val devBefore = profile(dev)

        sessions.login(corp, "회사 변경 이름", "changed@example.invalid", "CORP-002")

        val corpAfter = profile(corp)
        assertEquals(corpBefore["member_id"], corpAfter["member_id"])
        assertEquals("회사 변경 이름", corpAfter["name"])
        assertEquals("changed@example.invalid", corpAfter["email"])
        assertEquals("CORP-002", corpAfter["employee_no"])
        assertEquals(devBefore, profile(dev))
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM member", Int::class.java))
    }

    @Test
    fun inactiveMemberCannotLogInAndProfileChangesAreRolledBack() {
        val subject = "${TestOidc.CORP_TENANT}:${TestOidc.OID}"
        sessions.login(subject, "이전 이름", "old@example.invalid", "OLD-001")
        jdbc.update("UPDATE member SET role = 'REVIEWER', status = 'INACTIVE' WHERE sso_subject = ?", subject)
        val before = profile(subject)

        assertFailsWith<BadCredentialsException> {
            sessions.browserLogin(subject, "변경 이름", "new@example.invalid", employeeNo = "NEW-001", existingBrowserToken = null)
        }

        assertEquals(before, profile(subject))
    }

    @Test
    fun matchingEmployeeNumbersDoNotMergeMembersWithinTheSameTenant() {
        val first = "${TestOidc.CORP_TENANT}:${TestOidc.OID}"
        val second = "${TestOidc.CORP_TENANT}:00000000-0000-4000-8000-0000000000aa"
        sessions.login(first, "같은 이름", "same@example.invalid", "SAME-001")
        sessions.login(second, "같은 이름", "same@example.invalid", "SAME-001")
        val firstBefore = profile(first)
        val secondBefore = profile(second)
        assertNotEquals(firstBefore["member_id"], secondBefore["member_id"])

        sessions.login(first, "같은 이름", "new@example.invalid", "SAME-001")

        val firstAfter = profile(first)
        assertEquals(firstBefore["member_id"], firstAfter["member_id"])
        assertEquals("new@example.invalid", firstAfter["email"])
        assertEquals(secondBefore, profile(second))
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM member", Int::class.java))
    }
}
