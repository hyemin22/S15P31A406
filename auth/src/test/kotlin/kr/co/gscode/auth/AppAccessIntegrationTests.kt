package kr.co.gscode.auth

import jakarta.servlet.http.Cookie
import kr.co.gscode.auth.appaccess.controller.BrowserCookies
import kr.co.gscode.auth.session.repository.RedisSessionRepository
import kr.co.gscode.auth.session.service.RefreshGrant
import kr.co.gscode.auth.session.service.SessionService
import kr.co.gscode.common.auth.PlatformPrincipal
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.testcontainers.containers.GenericContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.MountableFile
import java.net.URI
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@SpringBootTest(
    properties = [
        "server.ssl.enabled=false",
        "spring.sql.init.mode=always",
        "spring.sql.init.schema-locations=classpath:db/auth-schema.sql",
        "auth.app-access.enabled=true",
        "auth.access-cache.maintenance-enabled=false",
    ],
)
@ActiveProfiles("local")
@AutoConfigureMockMvc
@Import(AppAccessTestConfiguration::class)
class AppAccessIntegrationTests {
    companion object {
        @JvmStatic
        @org.springframework.test.context.DynamicPropertySource
        fun instrumentationProperties(registry: org.springframework.test.context.DynamicPropertyRegistry) {
            registry.add("auth.app-access.service-tokens.health-check") { InstrumentationTestTokens.health }
            registry.add("auth.app-access.service-tokens.prometheus") { InstrumentationTestTokens.prometheus }
        }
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
        requireNotNull(redis.connectionFactory).connection.use { it.serverCommands().flushDb() }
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

    private fun login(subject: String) = sessions.login(subject, "테스트 사용자", subject + "@example.invalid", "synthetic-" + subject)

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
        jdbc.update("UPDATE app SET status = 'STOPPED' WHERE domain = 'sales'")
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
                header("Origin", "https://localhost:5173")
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
                jsonPath("$.homeUrl") { value("https://localhost:5173/") }
                jsonPath("$.memberId") { doesNotExist() }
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
                header("Origin", "https://localhost:5173")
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
        jdbc.update("UPDATE app SET status = 'STOPPED' WHERE domain = 'sales'")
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
        jdbc.update("UPDATE app SET status = 'STOPPED' WHERE domain = 'sales'")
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

    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    lateinit var appQueries: kr.co.gscode.auth.appaccess.repository.AppAccessRepository

    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    lateinit var memberQueries: kr.co.gscode.auth.session.repository.AuthRepository

    @Autowired lateinit var cacheStore: kr.co.gscode.auth.accesscache.repository.RedisAccessCacheStore

    @Autowired lateinit var dataSource: javax.sql.DataSource

    @Autowired lateinit var transactionManager: org.springframework.transaction.PlatformTransactionManager

    @Test
    fun repeatedAuthorizedRequestsUseRedisWithoutAnyAppOrMemberSelect() {
        val cookie = appCookie(owner)
        org.mockito.Mockito.clearInvocations(appQueries, memberQueries)
        repeat(5) {
            mvc
                .get("/internal/v1/app-access/check/assets/main.js") {
                    header("Host", host)
                    cookie(cookie)
                }.andExpect { status { isOk() } }
        }
        org.mockito.Mockito.verifyNoInteractions(appQueries, memberQueries)
        cache.invalidateApps()
        mvc
            .get("/internal/v1/app-access/check/") {
                header("Host", host)
                cookie(cookie)
            }.andExpect { status { isOk() } }
        org.mockito.Mockito
            .verify(appQueries, org.mockito.Mockito.times(1))
            .find("sales")
        org.mockito.Mockito.verifyNoInteractions(memberQueries)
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
        val dataKey = "auth:{access-cache}:apps:data:positive"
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
        PostgreSQLContainer("postgres:16-alpine")
            .withCopyFileToContainer(
                MountableFile.forClasspathResource("db/deployment-schema.sql"),
                "/docker-entrypoint-initdb.d/01-schema.sql",
            )
}
