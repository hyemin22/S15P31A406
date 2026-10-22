package kr.co.gscode.auth

import kr.co.gscode.auth.appaccess.controller.BrowserCookies
import kr.co.gscode.auth.session.controller.RefreshCookies
import kr.co.gscode.auth.session.repository.LoginSession
import kr.co.gscode.auth.session.repository.RedisSessionRepository
import kr.co.gscode.auth.session.service.BrowserLoginGrant
import kr.co.gscode.auth.session.service.SessionService
import kr.co.gscode.auth.token.service.RefreshTokenService
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doAnswer
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@SpringBootTest(
    properties = [
        "server.ssl.enabled=false",
        "spring.sql.init.mode=always",
        "spring.sql.init.schema-locations=classpath:db/auth-schema.sql",
        "auth.access-cache.maintenance-enabled=false",
    ],
)
@ActiveProfiles("local")
@Import(AuthTestConfiguration::class)
class BrowserLoginConcurrencyTests {
    @Autowired lateinit var sessions: SessionService

    @Autowired lateinit var refreshTokens: RefreshTokenService

    @Autowired lateinit var cookies: RefreshCookies

    @MockitoSpyBean lateinit var store: RedisSessionRepository

    @Test
    fun concurrentRefreshAndSsoReuseNeverOverwriteTheRotatedCookieOrRevokeTheSession() {
        val original = sessions.login("concurrent", "Test", "concurrent@example.invalid", "concurrent")
        val identity = refreshTokens.verify(original.token)
        val snapshotTaken = CountDownLatch(1)
        val resumeLogin = CountDownLatch(1)
        val intercept = AtomicBoolean(true)
        doAnswer { invocation ->
            val snapshot = invocation.callRealMethod() as LoginSession?
            if (intercept.compareAndSet(true, false)) {
                snapshotTaken.countDown()
                check(resumeLogin.await(10, TimeUnit.SECONDS))
            }
            snapshot
        }.`when`(store).session(identity.sessionId)
        Executors.newSingleThreadExecutor().use { pool ->
            val concurrentLogin =
                pool.submit<BrowserLoginGrant> {
                    sessions.browserLogin("concurrent", "Test", "concurrent@example.invalid", "concurrent", original.browserToken)
                }
            try {
                check(snapshotTaken.await(10, TimeUnit.SECONDS))
                val rotated = sessions.refresh(original.token)
                resumeLogin.countDown()
                val grant = concurrentLogin.get(10, TimeUnit.SECONDS)
                assertNull(grant.refresh)
                assertEquals(original.browserToken, grant.browserToken)
                val response = MockHttpServletResponse()
                cookies.set(response, grant)
                val headers = response.getHeaders("Set-Cookie")
                assertEquals(1, headers.size)
                assertTrue(headers.single().startsWith(BrowserCookies.NAME + "="))
                assertEquals(3L, refreshTokens.verify(sessions.refresh(rotated.refresh.token).refresh.token).version)
                assertNotNull(store.session(identity.sessionId))
                assertNotNull(sessions.browserAccess(grant.browserToken))
            } finally {
                resumeLogin.countDown()
            }
        }
    }

    @Test
    fun revokedBrowserSessionCreatesNewCredentialsInsteadOfReusingTheOldEpoch() {
        val original = sessions.login("revoked", "Test", "revoked@example.invalid", "revoked")
        val identity = refreshTokens.verify(original.token)
        sessions.revokeMember(identity.memberId)
        val grant = sessions.browserLogin("revoked", "Test", "revoked@example.invalid", "revoked", original.browserToken)
        val refresh = assertNotNull(grant.refresh)
        assertTrue(refreshTokens.verify(refresh.token).sessionId != identity.sessionId)
        assertNull(store.session(identity.sessionId))
        val response = MockHttpServletResponse()
        cookies.set(response, grant)
        assertEquals(2, response.getHeaders("Set-Cookie").size)
        assertNotNull(sessions.refresh(refresh.token))
    }
}
