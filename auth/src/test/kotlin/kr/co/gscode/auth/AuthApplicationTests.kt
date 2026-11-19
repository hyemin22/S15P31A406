package kr.co.gscode.auth

import jakarta.servlet.http.Cookie
import kr.co.gscode.auth.session.controller.RefreshCookies
import kr.co.gscode.auth.session.service.SessionService
import kr.co.gscode.auth.token.service.AccessTokenBlocklist
import kr.co.gscode.auth.token.service.RefreshTokenService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups
import org.springframework.boot.health.registry.HealthContributorRegistry
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtEncoder
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.options
import org.springframework.test.web.servlet.post
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import org.testcontainers.containers.GenericContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import org.testcontainers.utility.MountableFile
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@SpringBootTest(
    properties = [
        "server.ssl.enabled=false",
    ],
)
@ActiveProfiles("local")
@AutoConfigureMockMvc
@Import(AuthTestConfiguration::class, ProtectedProbe::class)
class AuthApplicationTests {
    @Autowired lateinit var sessions: SessionService

    @Autowired lateinit var jdbc: JdbcTemplate

    @Autowired lateinit var redis: StringRedisTemplate

    @Autowired lateinit var refreshTokens: RefreshTokenService

    @Autowired lateinit var blocklist: AccessTokenBlocklist

    @Autowired lateinit var redisContainer: GenericContainer<*>

    @Autowired lateinit var decoder: JwtDecoder

    @Autowired lateinit var encoder: JwtEncoder

    @Autowired lateinit var mvc: MockMvc

    @Autowired lateinit var mapper: ObjectMapper

    @Autowired lateinit var healthGroups: HealthEndpointGroups

    @Autowired lateinit var healthContributors: HealthContributorRegistry

    @BeforeEach
    fun clean() {
        requireNotNull(redis.connectionFactory).connection.use { it.serverCommands().flushDb() }
        jdbc.update("DELETE FROM member")
    }

    private fun login() = sessions.login("synthetic-subject", "테스트 사용자", "test@example.invalid", "TEST-001", "Synthetic Department")

    @Test
    fun `내 정보는 검증된 토큰의 회원만 조회하고 개인정보를 캐시하지 않는다`() {
        val grant = login()
        val access = sessions.refresh(grant.token)
        sessions.login("other-subject", "다른 사용자", "other@example.invalid")
        mvc
            .get("/api/v1/users/me?memberId=999999") {
                header("Authorization", "Bearer ${access.accessToken}")
            }.andExpect {
                status { isOk() }
                header { string("Cache-Control", "no-store") }
                jsonPath("$.data.name") { value("테스트 사용자") }
                jsonPath("$.data.email") { value("test@example.invalid") }
                jsonPath("$.data.employeeNo") { value("TEST-001") }
                jsonPath("$.data.department") { value("Synthetic Department") }
                jsonPath("$.data.role") { value("DEVELOPER") }
                jsonPath("$.data.ssoSubject") { doesNotExist() }
            }
    }

    @Test
    fun `기본 설정에서 API 문서 주소는 토큰 없이 열리지 않고 토큰이 있어도 없다`() {
        // API 문서는 기본으로 꺼져 있고 로컬 bootRun만 켭니다(S15P31A406-573).
        val access = sessions.refresh(login().token)
        listOf("/v3/api-docs", "/v3/api-docs.yaml", "/swagger-ui.html", "/swagger-ui/index.html").forEach { path ->
            mvc.get(path).andExpect { status { isUnauthorized() } }
            mvc
                .get(path) { header("Authorization", "Bearer ${access.accessToken}") }
                .andExpect { status { isNotFound() } }
        }
    }

    @Test
    fun `미인증 및 로그아웃한 토큰으로 본인 정보를 조회할 수 없다`() {
        mvc.get("/api/v1/users/me").andExpect { status { isUnauthorized() } }
        val access = sessions.refresh(login().token)
        sessions.logout(access.refresh.token)
        mvc
            .get("/api/v1/users/me") {
                header("Authorization", "Bearer ${access.accessToken}")
            }.andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `로그아웃과 갱신이 경합해도 세션이 되살아나지 않는다`() {
        val initial = login()
        val pair = sessions.refresh(initial.token)
        val barrier = CyclicBarrier(2)
        Executors.newFixedThreadPool(2).use { pool ->
            val refresh =
                pool.submit(
                    Callable {
                        barrier.await()
                        runCatching { sessions.refresh(pair.refresh.token) }
                    },
                )
            val logout =
                pool.submit(
                    Callable {
                        barrier.await()
                        sessions.logout(pair.refresh.token)
                    },
                )
            logout.get()
            refresh
                .get()
                .onSuccess { next ->
                    assertFailsWith<JwtException> { decoder.decode(next.accessToken) }
                    assertFailsWith<BadCredentialsException> { sessions.refresh(next.refresh.token) }
                }.onFailure { assertTrue(it is BadCredentialsException) }
        }
        assertTrue(redis.keys("auth:session:*").isEmpty())
        assertFailsWith<JwtException> { decoder.decode(pair.accessToken) }
    }

    @Test
    fun `위조 토큰 로그아웃은 정상 세션을 폐기하지 않고 과거 유효 토큰 로그아웃은 폐기한다`() {
        val initial = login()
        val pair = sessions.refresh(initial.token)
        val parts = pair.refresh.token.split(".")
        val altered = parts.take(2).joinToString(".") + "." + (if (parts[2][0] == 'A') "B" else "A") + parts[2].drop(1)
        assertFailsWith<BadCredentialsException> { sessions.logout(altered) }
        decoder.decode(pair.accessToken)
        sessions.logout(initial.token)
        assertFailsWith<JwtException> { decoder.decode(pair.accessToken) }
        assertFailsWith<BadCredentialsException> { sessions.refresh(pair.refresh.token) }
        sessions.logout(initial.token)
    }

    @Test
    fun `블랙리스트 중복 등록과 만료 토큰 처리 및 저장 실패를 검사한다`() {
        val pair = sessions.refresh(login().token)
        val jwt = decoder.decode(pair.accessToken)
        blocklist.block(jwt)
        blocklist.block(jwt)
        assertEquals(1, redis.keys("auth:blacklist:*").size)
        val expired =
            Jwt
                .withTokenValue("expired")
                .header("alg", "RS256")
                .claim("token_use", "access")
                .jti(UUID.randomUUID().toString())
                .issuedAt(Instant.now().minusSeconds(60))
                .expiresAt(Instant.now().minusSeconds(1))
                .build()
        blocklist.block(expired)
        assertEquals(1, redis.keys("auth:blacklist:*").size)
        val next = decoder.decode(sessions.refresh(pair.refresh.token).accessToken)
        redisContainer.execInContainer("redis-cli", "CONFIG", "SET", "maxmemory-policy", "noeviction")
        redisContainer.execInContainer("redis-cli", "CONFIG", "SET", "maxmemory", "1")
        try {
            assertFailsWith<DataAccessException> { blocklist.block(next) }
            assertTrue(blocklist.contains(UUID.fromString(jwt.id)))
        } finally {
            redisContainer.execInContainer("redis-cli", "CONFIG", "SET", "maxmemory", "0")
        }
        blocklist.block(next)
        assertFailsWith<JwtException> { decoder.decode(next.tokenValue) }
    }

    @Test
    fun `리프레시 필수 클레임과 발급자 대상 만료 및 미래 세대를 검사한다`() {
        val initial = login()
        val identity = refreshTokens.verify(initial.token)

        fun signed(change: JwtClaimsSet.Builder.() -> Unit): String {
            val claims =
                JwtClaimsSet
                    .builder()
                    .issuer("https://localhost:8082")
                    .subject(identity.memberId.toString())
                    .audience(listOf("gscode-platform-local:refresh"))
                    .issuedAt(Instant.now().minusSeconds(1))
                    .expiresAt(identity.expiresAt)
                    .claim("sid", identity.sessionId.toString())
                    .claim("version", 1L)
                    .claim("token_use", "refresh")
                    .apply(change)
                    .build()
            return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).build(), claims)).tokenValue
        }
        listOf(
            signed { issuer("https://wrong.example.invalid") },
            signed { audience(listOf("gscode-platform-local")) },
            signed { claim("token_use", "access") },
            signed { claim("version", "1") },
            signed { claim("version", 1.5) },
            signed { claim("version", 0L) },
            signed { claim("version", 10L) },
            signed { claims { it.remove("version") } },
            signed { claims { it.remove("exp") } },
            signed { claims { it.remove("sub") } },
            signed { claims { it.remove("sid") } },
            signed { claims { it.remove("iat") } },
            signed { claim("sid", UUID.randomUUID().toString()) },
            signed { subject((identity.memberId + 1).toString()) },
            signed { issuedAt(Instant.now().plusSeconds(30)) },
            signed {
                issuedAt(Instant.now().minusSeconds(120))
                expiresAt(Instant.now().minusSeconds(60))
            },
        ).forEach { assertFailsWith<BadCredentialsException> { sessions.refresh(it) } }
        assertEquals(2L, refreshTokens.verify(sessions.refresh(initial.token).refresh.token).version)
    }

    @Test
    fun `Redis 메모리 한도에서는 세션을 퇴출하지 않고 갱신 쓰기 실패를 반환한다`() {
        val initial = login()
        val key = redis.keys("auth:session:*").single()
        assertEquals(0, redisContainer.execInContainer("redis-cli", "CONFIG", "SET", "maxmemory-policy", "noeviction").exitCode)
        redisContainer.execInContainer("redis-cli", "CONFIG", "SET", "maxmemory", "1")
        try {
            mvc
                .post("/api/v1/auth/refresh") {
                    header("Origin", "https://gscode.localhost:5173")
                    header("X-CSRF-Protection", "1")
                    cookie(Cookie(RefreshCookies.SECURE_NAME, initial.token))
                }.andExpect { status { isServiceUnavailable() } }
            assertEquals("1", redis.opsForHash<String, String>().get(key, "version"))
        } finally {
            redisContainer.execInContainer("redis-cli", "CONFIG", "SET", "maxmemory", "0")
        }
        sessions.refresh(initial.token)
    }

    @Test
    fun `Redis 장애에서는 인증을 우회하지 않고 갱신과 로그아웃 성공을 반환하지 않는다`() {
        val pair = sessions.refresh(login().token)
        redisContainer.dockerClient.pauseContainerCmd(redisContainer.containerId).exec()
        try {
            mvc
                .get("/test/protected") {
                    header("Authorization", "Bearer " + pair.accessToken)
                }.andExpect { status { isUnauthorized() } }
            for (path in listOf("refresh", "logout")) {
                mvc
                    .post("/api/v1/auth/$path") {
                        header("Origin", "https://gscode.localhost:5173")
                        header("X-CSRF-Protection", "1")
                        cookie(Cookie(RefreshCookies.SECURE_NAME, pair.refresh.token))
                    }.andExpect {
                        status { isServiceUnavailable() }
                        header { doesNotExist("Set-Cookie") }
                    }
            }
        } finally {
            redisContainer.dockerClient.unpauseContainerCmd(redisContainer.containerId).exec()
        }
        decoder.decode(pair.accessToken)
    }

    @Test
    fun `리프레시와 액세스는 교환할 수 없고 위조된 세대는 세션을 변경하지 않는다`() {
        val initial = login()
        val pair = sessions.refresh(initial.token)
        assertFailsWith<JwtException> { decoder.decode(pair.refresh.token) }
        assertFailsWith<BadCredentialsException> { sessions.refresh(pair.accessToken) }
        val parts = pair.refresh.token.split(".")
        val altered = parts.take(2).joinToString(".") + "." + (if (parts[2][0] == 'A') "B" else "A") + parts[2].drop(1)
        assertFailsWith<BadCredentialsException> { sessions.refresh(altered) }
        assertEquals(3L, refreshTokens.verify(sessions.refresh(pair.refresh.token).refresh.token).version)
    }

    @Test
    fun `한 세션의 회전과 폐기는 다른 기기에 영향을 주지 않고 액세스는 회전 후에도 유효하다`() {
        val first = sessions.refresh(login().token)
        val second = sessions.refresh(login().token)
        val next = sessions.refresh(first.refresh.token)
        decoder.decode(first.accessToken)
        sessions.logout(next.refresh.token)
        assertFailsWith<JwtException> { decoder.decode(first.accessToken) }
        decoder.decode(second.accessToken)
        sessions.refresh(second.refresh.token)
    }

    @Test
    fun `블랙리스트는 해당 액세스만 남은 수명 동안 차단한다`() {
        val first = sessions.refresh(login().token)
        val second = sessions.refresh(first.refresh.token)
        val jwt = decoder.decode(first.accessToken)
        blocklist.block(jwt)
        assertTrue(redis.getExpire("auth:blacklist:" + jwt.id) in 1..300)
        assertFailsWith<JwtException> { decoder.decode(first.accessToken) }
        decoder.decode(second.accessToken)
        sessions.refresh(second.refresh.token)
    }

    @Test
    fun `Redis 세션 TTL은 회전으로 늘어나지 않고 사라진 세션은 복원하지 않는다`() {
        val initial = login()
        val key = redis.keys("auth:session:*").single()
        redis.expire(key, Duration.ofSeconds(60))
        val pair = sessions.refresh(initial.token)
        assertTrue(redis.getExpire(key) in 1..60)
        redis.delete(key)
        assertFailsWith<BadCredentialsException> { sessions.refresh(pair.refresh.token) }
        assertFailsWith<JwtException> { decoder.decode(pair.accessToken) }
        assertTrue(redis.keys("auth:session:*").isEmpty())
    }

    @Test
    fun `로그인 우회 경로는 인증 여부와 무관하게 회원이나 세션을 만들지 않는다`() {
        val pair = sessions.refresh(login().token)
        for (role in listOf("developer", "reviewer", "admin")) {
            mvc
                .post("/api/v1/auth/mock/login/$role") {
                    header("Origin", "https://gscode.localhost:5173")
                    header("X-CSRF-Protection", "1")
                }.andExpect { status { isUnauthorized() } }
            mvc
                .post("/api/v1/auth/mock/login/$role") {
                    header("Origin", "https://gscode.localhost:5173")
                    header("X-CSRF-Protection", "1")
                    header("Authorization", "Bearer " + pair.accessToken)
                }.andExpect { status { isNotFound() } }
        }
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM member", Int::class.java))
        assertEquals(1, redis.keys("auth:session:*").size)
    }

    @Test
    fun `인코딩된 쿠키 API도 컨텍스트 경로와 무관하게 CSRF 검사를 적용한다`() {
        val initial = login()
        val paths =
            listOf(
                "/api/v1/auth/%72efresh",
                "/api/v1/auth/%6cogout",
            )
        for (prefix in listOf("", "/platform")) {
            for (path in paths) {
                mvc
                    .post(java.net.URI.create(prefix + path)) {
                        contextPath = prefix
                        cookie(Cookie(RefreshCookies.SECURE_NAME, initial.token))
                    }.andExpect { status { isForbidden() } }
                mvc
                    .post(java.net.URI.create(prefix + path)) {
                        contextPath = prefix
                        header("Origin", "https://gscode.localhost:5173")
                        cookie(Cookie(RefreshCookies.SECURE_NAME, initial.token))
                    }.andExpect { status { isForbidden() } }
            }
        }
        assertEquals("1", redis.opsForHash<String, String>().get(redis.keys("auth:session:*").single(), "version"))
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM member", Int::class.java))
        mvc
            .post(java.net.URI.create("/api/v1/auth/%6cogout")) {
                header("Origin", "https://gscode.localhost:5173")
                header("X-CSRF-Protection", "1")
                cookie(Cookie(RefreshCookies.SECURE_NAME, initial.token))
            }.andExpect { status { isNoContent() } }
        assertTrue(redis.keys("auth:session:*").isEmpty())
    }

    @Test
    fun `발급한 JWT는 Bearer로 인증되고 Redis에는 토큰 대신 세대만 저장된다`() {
        val initial = login()
        val pair = sessions.refresh(initial.token)
        val jwt = decoder.decode(pair.accessToken)
        assertEquals(listOf("DEVELOPER"), jwt.getClaimAsStringList("roles"))
        // 액세스 토큰 수명은 5분이다(S15P31A406-551). 세션이 8시간이라 세션 만료로 줄지 않는다.
        assertTrue(pair.expiresIn in 1..300)
        assertEquals(Duration.ofMinutes(5), Duration.between(jwt.issuedAt, jwt.expiresAt))
        assertNotNull(jwt.getClaimAsString("sid"))
        assertNotEquals(initial.token, pair.refresh.token)
        assertEquals(initial.expiresAt, pair.refresh.expiresAt)
        val state = redis.opsForHash<String, String>().entries("auth:session:" + jwt.getClaimAsString("sid"))
        assertEquals(setOf("memberId", "expiresAt", "version", "epoch"), state.keys)
        assertEquals("2", state["version"])
        assertEquals(2L, refreshTokens.verify(pair.refresh.token).version)
        assertTrue(redis.getExpire("auth:session:" + jwt.getClaimAsString("sid")) in 1..28800)
        mvc
            .get("/test/protected") { header("Authorization", "Bearer " + pair.accessToken) }
            .andExpect { status { isOk() } }
        mvc
            .get("/test/protected") { cookie(Cookie("accessToken", pair.accessToken)) }
            .andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `기존 리프레시 재사용은 세션을 삭제하고 최신 JWT도 거부한다`() {
        val initial = login()
        val pair = sessions.refresh(initial.token)
        assertFailsWith<BadCredentialsException> { sessions.refresh(initial.token) }
        assertFailsWith<BadCredentialsException> { sessions.refresh(pair.refresh.token) }
        assertFailsWith<JwtException> { decoder.decode(pair.accessToken) }
        assertTrue(redis.keys("auth:session:*").isEmpty())
    }

    @Test
    fun `동일 토큰의 동시 갱신은 하나만 성공하고 재사용으로 세션을 폐기한다`() {
        val token = login().token
        val barrier = CyclicBarrier(2)
        Executors.newFixedThreadPool(2).use { pool ->
            val results =
                pool
                    .invokeAll(
                        List(2) {
                            Callable {
                                barrier.await()
                                runCatching { sessions.refresh(token) }
                            }
                        },
                    ).map { it.get() }
            assertEquals(1, results.count { it.isSuccess })
            assertTrue(results.single { it.isFailure }.exceptionOrNull() is BadCredentialsException)
        }
        assertTrue(redis.keys("auth:session:*").isEmpty())
    }

    @Test
    fun `세션 만료와 비활성 사용자는 갱신할 수 없다`() {
        val first = login()
        redis.delete(redis.keys("auth:session:*"))
        assertFailsWith<BadCredentialsException> { sessions.refresh(first.token) }
        clean()
        val second = login()
        jdbc.update("UPDATE member SET status = 'INACTIVE'")
        assertFailsWith<BadCredentialsException> { sessions.refresh(second.token) }
    }

    @Test
    fun `갱신은 세션 절대 만료를 넘기지 않는다`() {
        val initial = login()
        val end = Instant.now().plusSeconds(120)
        redis.opsForHash<String, String>().put(redis.keys("auth:session:*").single(), "expiresAt", end.epochSecond.toString())
        val pair = sessions.refresh(initial.token)
        assertTrue(pair.expiresIn in 1..120)
        assertTrue(!requireNotNull(decoder.decode(pair.accessToken).expiresAt).isAfter(end))
    }

    @Test
    fun `위조 만료 발급자 대상 필수 클레임 오류를 거부한다`() {
        val pair = sessions.refresh(login().token)
        val original = decoder.decode(pair.accessToken)

        fun signed(change: JwtClaimsSet.Builder.() -> Unit): String {
            val claims =
                JwtClaimsSet
                    .builder()
                    .claims { it.putAll(original.claims) }
                    .apply(change)
                    .build()
            return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).build(), claims)).tokenValue
        }
        listOf(
            signed { issuer("https://wrong.example.invalid") },
            signed { audience(listOf("other-service")) },
            signed {
                issuedAt(Instant.now().minusSeconds(120))
                expiresAt(Instant.now().minusSeconds(60))
            },
            signed { claims { it.remove("exp") } },
            signed { claim("sid", UUID.randomUUID().toString()) },
            signed { claim("roles", listOf("OWNER")) },
        ).forEach { assertFailsWith<JwtException> { decoder.decode(it) } }
        val parts = pair.accessToken.split(".")
        val altered = parts.take(2).joinToString(".") + "." + (if (parts[2][0] == 'A') "B" else "A") + parts[2].drop(1)
        assertFailsWith<JwtException> { decoder.decode(altered) }
    }

    @Test
    fun `갱신 API는 CSRF 방어와 HttpOnly 쿠키 교체를 적용한다`() {
        val initial = login()
        mvc
            .post("/api/v1/auth/refresh") { cookie(Cookie(RefreshCookies.SECURE_NAME, initial.token)) }
            .andExpect { status { isForbidden() } }
        mvc
            .post("/api/v1/auth/refresh") {
                header("Origin", "https://gscode.localhost:5173")
                cookie(Cookie(RefreshCookies.SECURE_NAME, initial.token))
            }.andExpect { status { isForbidden() } }
        mvc
            .post("/api/v1/auth/refresh") {
                header("Origin", "https://untrusted.example.invalid")
                header("X-CSRF-Protection", "1")
                cookie(Cookie(RefreshCookies.SECURE_NAME, initial.token))
            }.andExpect { status { isForbidden() } }
        val response =
            mvc
                .post("/api/v1/auth/refresh") {
                    header("Origin", "https://gscode.localhost:5173")
                    header("X-CSRF-Protection", "1")
                    cookie(Cookie(RefreshCookies.SECURE_NAME, initial.token))
                }.andExpect {
                    status { isOk() }
                    header { string("Cache-Control", "no-store") }
                    jsonPath("$.data.tokenType") { value("Bearer") }
                }.andReturn()
                .response
        val setCookie = requireNotNull(response.getHeader("Set-Cookie"))
        assertTrue(setCookie.contains("HttpOnly"))
        assertTrue(setCookie.contains("SameSite=Strict"))
        assertTrue(setCookie.contains("Path=/;"))
        assertTrue(!setCookie.contains("Domain="))
        assertTrue(!response.contentAsString.contains("refreshToken"))
        assertNotNull(
            mapper
                .readTree(response.contentAsString)
                .path("data")
                .path("accessToken")
                .asText(),
        )
    }

    @Test
    fun `로그아웃 후 Bearer 요청은 즉시 거부한다`() {
        val pair = sessions.refresh(login().token)
        mvc
            .post("/api/v1/auth/logout") {
                header("Origin", "https://gscode.localhost:5173")
                header("X-CSRF-Protection", "1")
                cookie(Cookie(RefreshCookies.SECURE_NAME, pair.refresh.token))
            }.andExpect { status { isNoContent() } }
        mvc
            .get("/test/protected") { header("Authorization", "Bearer " + pair.accessToken) }
            .andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `CORS는 등록한 정확한 출처만 허용하고 OIDC 미설정은 503이다`() {
        mvc
            .options("/api/v1/auth/refresh") {
                header("Origin", "https://gscode.localhost:5173")
                header("Access-Control-Request-Method", "POST")
                header("Access-Control-Request-Headers", "X-CSRF-Protection")
            }.andExpect {
                status { isOk() }
                header { string("Access-Control-Allow-Origin", "https://gscode.localhost:5173") }
            }
        mvc
            .options("/api/v1/auth/refresh") {
                header("Origin", "https://gscode.localhost:5173.attacker.invalid")
                header("Access-Control-Request-Method", "POST")
            }.andExpect { status { isForbidden() } }
        mvc.get("/api/v1/auth/sso/login").andExpect { status { isServiceUnavailable() } }
        mvc.get("/actuator/health").andExpect { status { isOk() } }
    }

    @Test
    fun `관리 엔드포인트는 상태 값만 답하고 목록과 앱 정보는 노출하지 않는다`() {
        // 모의해킹 L-01(S15P31A406-574): 상태 확인과 k8s 프로브 그룹만 토큰 없이 열고 구성요소·상세는 숨깁니다.
        mvc.get("/actuator/health").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("UP") }
            jsonPath("$.components") { doesNotExist() }
            jsonPath("$.details") { doesNotExist() }
        }
        mvc.get("/actuator/health/liveness").andExpect { status { isOk() } }
        mvc.get("/actuator/health/readiness").andExpect { status { isOk() } }
        val access = sessions.refresh(login().token)
        for (path in listOf("/actuator", "/actuator/info")) {
            mvc.get(path).andExpect { status { isUnauthorized() } }
            mvc
                .get(path) { header("Authorization", "Bearer ${access.accessToken}") }
                .andExpect { status { isNotFound() } }
        }
    }

    @Test
    fun `생존·준비 확인 그룹은 DB·Redis를 보지 않고 전체 상태만 본다`() {
        // S15P31A406-596: 바쁘거나 DB·Redis가 느리다는 이유로 재시작하거나 빠지지 않게 k8s 프로브 그룹은 앱 상태만 봅니다.
        assertNotNull(healthContributors.getContributor("db"))
        assertTrue(healthGroups.primary.isMember("db"))
        assertTrue(healthGroups.primary.isMember("redis"))
        val liveness = assertNotNull(healthGroups.get("liveness"))
        val readiness = assertNotNull(healthGroups.get("readiness"))
        assertTrue(liveness.isMember("livenessState"))
        assertTrue(readiness.isMember("readinessState"))
        for (dependency in listOf("db", "redis")) {
            assertFalse(liveness.isMember(dependency), "liveness: $dependency")
            assertFalse(readiness.isMember(dependency), "readiness: $dependency")
        }
    }
}

@TestConfiguration(proxyBeanMethods = false)
class AuthTestConfiguration {
    @Bean
    @ServiceConnection(name = "redis")
    fun redisContainer() = GenericContainer("redis:7.4-alpine").withExposedPorts(6379)

    // 공통 스키마 원본을 컨테이너를 처음 만들 때 psql로 실행합니다(PostgreSQL 함수 본문을 Spring의 세미콜론 분리 없이 그대로 실행).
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

// 운영 애플리케이션에는 테스트용 인증·토큰 발급 엔드포인트를 제공하지 않습니다.
@RestController
class ProtectedProbe {
    @GetMapping("/test/protected")
    fun protectedResource() = mapOf("data" to "ok")
}
