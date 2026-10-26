package kr.co.gscode.auth

import com.nimbusds.jwt.SignedJWT
import jakarta.servlet.http.Cookie
import kr.co.gscode.auth.appaccess.controller.BrowserCookies
import kr.co.gscode.auth.mcp.McpConnectionCleanup
import kr.co.gscode.auth.mcp.McpConnectionService
import kr.co.gscode.auth.session.service.SessionService
import org.hamcrest.Matchers.endsWith
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.web.util.UriComponentsBuilder
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.net.URLDecoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MCP 연결용 OAuth 2.1 인가 서버 통합 테스트입니다([ADR 0020](docs/wiki/02-architecture/adr/0020-mcp-oauth-browser-consent.md)).
 * 도구 등록 → 포털 로그인 쿠키로 인가 요청 → 포털 동의 → PKCE 토큰 발급 → 갱신·해제·정리를 실제 엔드포인트로 확인합니다.
 * DB에는 연결(`agent_client_connection`)만 남고, 등록·진행 중인 인가·토큰 버전은 Redis에 있습니다.
 * 오류 응답은 서블릿 오류 처리(`/error`)를 거쳐야 하므로, MockMvc가 아닌 실제 서버로 확인합니다.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "server.ssl.enabled=false",
        "spring.sql.init.mode=always",
        "spring.sql.init.schema-locations=classpath:db/auth-schema.sql",
        "auth.mcp.enabled=true",
        "auth.mcp.cleanup-initial-delay=PT24H",
    ],
)
@ActiveProfiles("local")
@AutoConfigureMockMvc
@Import(AuthTestConfiguration::class)
class McpAuthorizationServerTests {
    @Autowired lateinit var mvc: MockMvc

    @Autowired lateinit var mapper: ObjectMapper

    @Autowired lateinit var jdbc: JdbcTemplate

    @Autowired lateinit var redis: StringRedisTemplate

    @Autowired lateinit var sessions: SessionService

    @Autowired lateinit var connections: McpConnectionService

    @Autowired lateinit var cleanup: McpConnectionCleanup

    @LocalServerPort var port = 0

    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()

    private val verifier = "test-verifier-" + "a".repeat(40)
    private val challenge =
        Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

    @BeforeEach
    fun clean() {
        requireNotNull(redis.connectionFactory).connection.use { it.serverCommands().flushDb() }
        listOf("agent_client_connection", "member").forEach { jdbc.update("DELETE FROM $it") }
    }

    @Test
    fun `메타데이터는 루프백 공개 클라이언트용 인가 코드 + PKCE만 알린다`() {
        val metadata =
            json(
                mvc
                    .get("/.well-known/oauth-authorization-server")
                    .andExpect { status { isOk() } }
                    .andReturn()
                    .response.contentAsString,
            )

        assertEquals("https://localhost:8082", metadata["issuer"].asString())
        assertEquals(listOf("S256"), metadata["code_challenge_methods_supported"].values().map { it.asString() })
        assertEquals(listOf("none"), metadata["token_endpoint_auth_methods_supported"].values().map { it.asString() })
        assertEquals(listOf("mcp"), metadata["scopes_supported"].values().map { it.asString() })
        assertTrue(metadata["registration_endpoint"].asString().endsWith("/oauth2/register"))
        assertFalse(metadata.has("dpop_signing_alg_values_supported"))
    }

    @Test
    fun `브라우저 동의만으로 배포 플랫폼 MCP 토큰을 받고, 갱신과 연결 해제가 된다`() {
        val clientId = register()
        val cookie = loginCookie()

        // 1~3. 동의 화면을 거쳐 PKCE로 토큰을 받습니다. 액세스 토큰은 플랫폼 JWT 모양이고 대상은 배포 플랫폼 MCP입니다.
        val tokens = connect(clientId, cookie)
        val claims = SignedJWT.parse(tokens["access_token"].asString()).jwtClaimsSet
        val memberId = jdbc.queryForObject("SELECT member_id FROM member", Long::class.java)
        assertEquals(listOf("http://localhost:8080/mcp"), claims.audience)
        assertEquals(memberId.toString(), claims.subject)
        assertEquals("https://localhost:8082", claims.issuer)
        assertEquals("access", claims.getStringClaim("token_use"))
        assertEquals(listOf("DEVELOPER"), claims.getStringListClaim("roles"))
        val connectionId = claims.getStringClaim("sid")
        assertNotNull(UUID.fromString(claims.jwtid))
        assertTrue(claims.expirationTime.time - claims.issueTime.time <= 15 * 60 * 1000)

        // 연결은 DB에 한 행, 토큰 버전은 Redis에 있습니다. 인가 요청·코드는 남지 않습니다.
        val row =
            jdbc.queryForMap(
                "SELECT member_id, tool::text AS tool, client_id FROM agent_client_connection WHERE agent_client_connection_id = ?",
                UUID.fromString(connectionId),
            )
        assertEquals(memberId, row["member_id"])
        assertEquals("CLAUDE_CODE", row["tool"])
        assertEquals(clientId, row["client_id"])
        assertEquals("1", redis.opsForValue().get("auth:mcp:version:$connectionId"))
        assertEquals(emptySet(), redis.keys("auth:mcp:pending:*") + redis.keys("auth:mcp:state:*") + redis.keys("auth:mcp:code:*"))

        // 4. MCP 토큰은 인증 서버 API에서 받지 않습니다(대상이 다름).
        mvc
            .get("/api/v1/users/me") {
                header(HttpHeaders.AUTHORIZATION, "Bearer ${tokens["access_token"].asString()}")
            }.andExpect { status { isUnauthorized() } }

        // 5. 갱신하면 같은 연결로 새 토큰을 받고 버전이 오릅니다. 리프레시 토큰은 발급받은 클라이언트만 쓸 수 있습니다.
        val refreshed = token("refresh_token", clientId, refreshToken = tokens["refresh_token"].asString())
        assertEquals(connectionId, SignedJWT.parse(refreshed["access_token"].asString()).jwtClaimsSet.getStringClaim("sid"))
        assertEquals("2", redis.opsForValue().get("auth:mcp:version:$connectionId"))
        tokenRequest("refresh_token", register(), refreshToken = refreshed["refresh_token"].asString())
            .andExpect { status { isBadRequest() } }
        tokenRequest("refresh_token", "mcp-unknown", refreshToken = refreshed["refresh_token"].asString())
            .andExpect { status { isUnauthorized() } }

        // 6. 포털의 「AI 도구 연결」에서 보이고, 끊으면 더는 갱신할 수 없습니다.
        val portalToken = sessions.browserAccess(cookie.value).accessToken
        mvc
            .get("/api/v1/users/me/ai-connections") { header(HttpHeaders.AUTHORIZATION, "Bearer $portalToken") }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.length()") { value(1) }
                jsonPath("$.data[0].connectionId") { value(connectionId) }
                jsonPath("$.data[0].tool") { value("CLAUDE_CODE") }
                jsonPath("$.data[0].clientId") { value(clientId) }
                jsonPath("$.data[0].expiresAt") { value(endsWith("+09:00")) }
            }
        mvc
            .get("/api/v1/oauth/clients/$clientId") { header(HttpHeaders.AUTHORIZATION, "Bearer $portalToken") }
            .andExpect {
                jsonPath("$.data.clientName") { value("Claude Code") }
                jsonPath("$.data.tool") { value("CLAUDE_CODE") }
            }
        mvc
            .delete("/api/v1/users/me/ai-connections/$connectionId") { header(HttpHeaders.AUTHORIZATION, "Bearer $portalToken") }
            .andExpect { status { isNoContent() } }
        assertNull(redis.opsForValue().get("auth:mcp:version:$connectionId"))
        tokenRequest("refresh_token", clientId, refreshToken = refreshed["refresh_token"].asString())
            .andExpect { status { isBadRequest() } }
        mvc
            .delete("/api/v1/users/me/ai-connections/$connectionId") { header(HttpHeaders.AUTHORIZATION, "Bearer $portalToken") }
            .andExpect { status { isNotFound() } }
    }

    @Test
    fun `쓰고 버린 리프레시 토큰을 다시 쓰면 토큰이 새 나간 것으로 보고 연결을 끊는다`() {
        val clientId = register()
        val tokens = connect(clientId, loginCookie())
        val connectionId = SignedJWT.parse(tokens["access_token"].asString()).jwtClaimsSet.getStringClaim("sid")
        val refreshed = token("refresh_token", clientId, refreshToken = tokens["refresh_token"].asString())

        tokenRequest("refresh_token", clientId, refreshToken = tokens["refresh_token"].asString()).andExpect { status { isBadRequest() } }

        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM agent_client_connection", Int::class.java))
        assertNull(redis.opsForValue().get("auth:mcp:version:$connectionId"))
        tokenRequest("refresh_token", clientId, refreshToken = refreshed["refresh_token"].asString())
            .andExpect { status { isBadRequest() } }
    }

    @Test
    fun `동의를 저장하지 않아 다시 연결할 때도 동의 화면을 거치고, 연결은 따로 생긴다`() {
        val clientId = register()
        val cookie = loginCookie()
        val first = connect(clientId, cookie)
        val second = connect(clientId, cookie)

        val sids = listOf(first, second).map { SignedJWT.parse(it["access_token"].asString()).jwtClaimsSet.getStringClaim("sid") }
        assertEquals(2, sids.toSet().size)
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM agent_client_connection", Int::class.java))
    }

    @Test
    fun `동의를 거절하면 도구에 access_denied가 가고 연결이 생기지 않는다`() {
        val clientId = register()
        val cookie = loginCookie()
        val state = consentState(clientId, cookie)

        val callback =
            mvc
                .post("/oauth2/authorize") {
                    cookie(cookie)
                    contentType = MediaType.APPLICATION_FORM_URLENCODED
                    param("client_id", clientId)
                    param("state", state)
                }.andReturn()
                .response.redirectedUrl!!

        assertTrue(callback.startsWith("$REDIRECT_URI?error=access_denied"), callback)
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM agent_client_connection", Int::class.java))
    }

    @Test
    fun `로그인하지 않았으면 인가 주소를 들고 포털 로그인으로 보낸다`() {
        val clientId = register()

        val login =
            authorize(clientId, cookie = null)
                .andExpect { status { is3xxRedirection() } }
                .andReturn()
                .response.redirectedUrl!!

        assertTrue(login.startsWith("https://localhost:5173/login?continue="), login)
        val continueUrl = URLDecoder.decode(login.substringAfter("continue="), Charsets.UTF_8)
        assertTrue(continueUrl.startsWith("https://localhost:8082/oauth2/authorize?"), continueUrl)
        assertTrue(continueUrl.contains("client_id=$clientId"))
    }

    @Test
    fun `루프백이 아닌 리디렉션이나 비밀값 클라이언트는 등록하지 않는다`() {
        registerRequest("""{"client_name": "x", "redirect_uris": ["https://attacker.example/cb"]}""").andExpect {
            status { isBadRequest() }
            jsonPath("$.error") { value("invalid_redirect_uri") }
        }
        registerRequest(
            """{"client_name": "x", "redirect_uris": ["$REDIRECT_URI"], "token_endpoint_auth_method": "client_secret_basic"}""",
        ).andExpect {
            status { isBadRequest() }
            jsonPath("$.error") { value("invalid_client_metadata") }
        }
        assertEquals(emptySet(), redis.keys("auth:mcp:client:*"))
    }

    @Test
    fun `등록하지 않은 리디렉션이나 PKCE 없는 인가 요청은 거절한다`() {
        val clientId = register()
        val cookie = loginCookie()

        authorizeRequest(
            cookie,
            "response_type" to "code",
            "client_id" to clientId,
            "redirect_uri" to "http://localhost:9999/other",
            "code_challenge" to challenge,
            "code_challenge_method" to "S256",
        ).andExpect { status { isBadRequest() } }

        val noPkce =
            authorizeRequest(cookie, "response_type" to "code", "client_id" to clientId, "redirect_uri" to REDIRECT_URI, "state" to "s")
                .andReturn()
                .response.redirectedUrl
        assertTrue(noPkce!!.startsWith("$REDIRECT_URI?error=invalid_request"), noPkce)

        val otherResource = authorize(clientId, cookie, resource = "https://other.example/mcp").andReturn().response.redirectedUrl
        assertTrue(otherResource!!.startsWith("$REDIRECT_URI?error=invalid_target"), otherResource)
    }

    @Test
    fun `등록이 사라진 도구로 인가를 요청하면 401로 가리지 않고 다시 연결하라고 400으로 안내한다`() {
        val unknown = "mcp-00000000-0000-0000-0000-000000000000"

        for (cookie in listOf(null, loginCookie())) {
            val page = browserAuthorize(cookie, clientId = unknown)
            assertEquals(400, page.statusCode())
            assertTrue(
                page
                    .headers()
                    .firstValue(HttpHeaders.CONTENT_TYPE)
                    .orElse("")
                    .startsWith("text/html"),
            )
            assertTrue(page.body().contains("AI 도구를 다시 연결해 주세요"))
            assertTrue(page.body().contains("Clear authentication"))
            assertFalse(page.body().contains("client_id"))
            assertFalse(page.body().contains("OAuth 2.0"))
        }

        // 브라우저가 아닌 요청에는 다른 API와 같은 오류 형식으로 답하고, 인가 서버의 내부 메시지는 보이지 않습니다.
        val api = browserAuthorize(cookie = null, clientId = unknown, accept = MediaType.APPLICATION_JSON_VALUE)
        assertEquals(400, api.statusCode())
        assertEquals("ERR-COMMON-01", json(api.body())["error"]["code"].asString())
        assertFalse(api.body().contains("client_id"))
    }

    @Test
    fun `등록한 주소와 다른 리디렉션으로 인가를 요청하면 되돌려 보내지 않고 400으로 안내한다`() {
        val clientId = register()

        val page = browserAuthorize(loginCookie(), clientId = clientId, redirectUri = "http://localhost:9999/other")

        assertEquals(400, page.statusCode())
        assertTrue(page.body().contains("AI 도구를 다시 연결해 주세요"))
        assertTrue(page.headers().firstValue(HttpHeaders.LOCATION).isEmpty)
    }

    @Test
    fun `실제 서버에서도 로그인하지 않은 인가 요청은 포털 로그인으로 보내고, 로그인이 필요한 API는 401, 다른 오류는 원래 상태 코드다`() {
        val login = browserAuthorize(cookie = null, clientId = register())
        assertEquals(302, login.statusCode())
        assertTrue(
            login
                .headers()
                .firstValue(HttpHeaders.LOCATION)
                .get()
                .startsWith("https://localhost:5173/login?continue="),
        )

        val me = send(HttpRequest.newBuilder(URI("http://127.0.0.1:$port/api/v1/users/me")))
        assertEquals(401, me.statusCode())
        assertEquals("ERR-COMMON-02", json(me.body())["error"]["code"].asString())

        // 로그인한 요청의 다른 오류도 오류 처리를 거쳐 원래 상태 코드로 답합니다.
        val portalToken = sessions.browserAccess(loginCookie().value).accessToken
        val wrongMethod =
            http.send(
                HttpRequest
                    .newBuilder(URI("http://127.0.0.1:$port/api/v1/users/me"))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $portalToken")
                    .PUT(HttpRequest.BodyPublishers.noBody())
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(405, wrongMethod.statusCode())
        assertEquals("ERR-COMMON-04", json(wrongMethod.body())["error"]["code"].asString())
        assertFalse(wrongMethod.body().contains("Exception"))
    }

    @Test
    fun `7일 넘게 갱신하지 않은 연결과 그 토큰 버전을 정리하고, 역할이 바뀌면 연결을 모두 끊는다`() {
        val clientId = register()
        val cookie = loginCookie()
        val stale = SignedJWT.parse(connect(clientId, cookie)["access_token"].asString()).jwtClaimsSet.getStringClaim("sid")
        val alive = SignedJWT.parse(connect(clientId, cookie)["access_token"].asString()).jwtClaimsSet.getStringClaim("sid")
        jdbc.update(
            "UPDATE agent_client_connection SET updated_at = now() - interval '8 days' WHERE agent_client_connection_id = ?",
            UUID.fromString(stale),
        )

        cleanup.run()

        assertEquals(
            listOf(UUID.fromString(alive)),
            jdbc.queryForList("SELECT agent_client_connection_id FROM agent_client_connection", UUID::class.java),
        )
        assertNull(redis.opsForValue().get("auth:mcp:version:$stale"))
        assertEquals("1", redis.opsForValue().get("auth:mcp:version:$alive"))

        connections.disconnectAll(jdbc.queryForObject("SELECT member_id FROM member", Long::class.java)!!)
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM agent_client_connection", Int::class.java))
        assertNull(redis.opsForValue().get("auth:mcp:version:$alive"))
    }

    /** 인가 요청 → 동의 → 코드 교환까지 해서 토큰 응답을 돌려줍니다. 동의는 매번 거칩니다. */
    private fun connect(
        clientId: String,
        cookie: Cookie,
    ): JsonNode {
        val callback =
            mvc
                .post("/oauth2/authorize") {
                    cookie(cookie)
                    contentType = MediaType.APPLICATION_FORM_URLENCODED
                    param("client_id", clientId)
                    param("state", consentState(clientId, cookie))
                    param("scope", "mcp")
                }.andExpect { status { is3xxRedirection() } }
                .andReturn()
                .response.redirectedUrl!!
        assertTrue(callback.startsWith("$REDIRECT_URI?code="), callback)
        val query = UriComponentsBuilder.fromUriString(callback).build().queryParams
        assertEquals("client-state", query.getFirst("state"))
        return token("authorization_code", clientId, code = URLDecoder.decode(query.getFirst("code")!!, Charsets.UTF_8))
    }

    /** 로그인 쿠키로 인가 요청을 열면 포털 동의 화면으로 갑니다. 그 주소의 state를 돌려줍니다. */
    private fun consentState(
        clientId: String,
        cookie: Cookie,
    ): String {
        val consent =
            authorize(clientId, cookie)
                .andExpect { status { is3xxRedirection() } }
                .andReturn()
                .response.redirectedUrl!!
        assertTrue(consent.startsWith("https://localhost:5173/oauth/consent?"), consent)
        val params = UriComponentsBuilder.fromUriString(consent).build().queryParams
        assertEquals(clientId, params.getFirst("client_id"))
        assertEquals("mcp", params.getFirst("scope"))
        return URLDecoder.decode(params.getFirst("state")!!, Charsets.UTF_8)
    }

    private fun register(): String =
        json(
            registerRequest(
                """
                {"client_name": "Claude Code", "redirect_uris": ["$REDIRECT_URI"], "grant_types": ["authorization_code", "refresh_token"],
                 "response_types": ["code"], "token_endpoint_auth_method": "none"}
                """.trimIndent(),
            ).andExpect { status { isCreated() } }
                .andReturn()
                .response.contentAsString,
        )["client_id"].asString()

    private fun registerRequest(body: String) =
        mvc.post("/oauth2/register") {
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun authorize(
        clientId: String,
        cookie: Cookie?,
        resource: String = "http://localhost:8080/mcp",
    ) = authorizeRequest(
        cookie,
        "response_type" to "code",
        "client_id" to clientId,
        "redirect_uri" to REDIRECT_URI,
        "state" to "client-state",
        "code_challenge" to challenge,
        "code_challenge_method" to "S256",
        "resource" to resource,
    )

    /** 인가 서버는 GET 인가 요청의 파라미터를 쿼리 문자열에서만 읽으므로, 브라우저처럼 주소에 붙여 보냅니다. */
    private fun authorizeRequest(
        cookie: Cookie?,
        vararg parameters: Pair<String, String>,
    ) = mvc.get(
        UriComponentsBuilder
            .fromPath("/oauth2/authorize")
            .apply { parameters.forEach { (name, value) -> queryParam(name, value) } }
            .encode()
            .build()
            .toUri(),
    ) { cookie?.let { cookie(it) } }

    /** 브라우저가 연 것처럼 실제 서버에 인가 요청을 보냅니다. 리디렉션은 따라가지 않습니다. */
    private fun browserAuthorize(
        cookie: Cookie?,
        clientId: String,
        redirectUri: String = REDIRECT_URI,
        accept: String = "text/html,application/xhtml+xml,*/*;q=0.8",
    ): HttpResponse<String> {
        val uri =
            UriComponentsBuilder
                .fromUriString("http://127.0.0.1:$port/oauth2/authorize")
                .queryParam("response_type", "code")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", redirectUri)
                .queryParam("state", "client-state")
                .queryParam("code_challenge", challenge)
                .queryParam("code_challenge_method", "S256")
                .encode()
                .build()
                .toUri()
        return send(
            HttpRequest.newBuilder(uri).header(HttpHeaders.ACCEPT, accept).apply {
                cookie?.let { header(HttpHeaders.COOKIE, "${it.name}=${it.value}") }
            },
        )
    }

    private fun send(request: HttpRequest.Builder): HttpResponse<String> =
        http.send(request.GET().build(), HttpResponse.BodyHandlers.ofString())

    private fun token(
        grantType: String,
        clientId: String,
        code: String? = null,
        refreshToken: String? = null,
    ): JsonNode =
        json(
            tokenRequest(grantType, clientId, code, refreshToken)
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsString,
        )

    private fun tokenRequest(
        grantType: String,
        clientId: String,
        code: String? = null,
        refreshToken: String? = null,
    ) = mvc.post("/oauth2/token") {
        contentType = MediaType.APPLICATION_FORM_URLENCODED
        param("grant_type", grantType)
        param("client_id", clientId)
        code?.let {
            param("code", it)
            param("redirect_uri", REDIRECT_URI)
            param("code_verifier", verifier)
        }
        refreshToken?.let { param("refresh_token", it) }
    }

    private fun loginCookie(): Cookie {
        val grant = sessions.browserLogin("mcp-subject", "MCP 사용자", "mcp@example.invalid", "mcp-001", existingBrowserToken = null)
        return Cookie(BrowserCookies.NAME, grant.browserToken)
    }

    private fun json(body: String): JsonNode = mapper.readTree(body)

    private companion object {
        const val REDIRECT_URI = "http://localhost:33418/callback"
    }
}
