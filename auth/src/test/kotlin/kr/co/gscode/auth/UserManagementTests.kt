package kr.co.gscode.auth

import com.jayway.jsonpath.JsonPath
import com.nimbusds.jose.jwk.RSAKey
import kr.co.gscode.auth.session.service.SessionService
import kr.co.gscode.auth.session.service.TokenPair
import kr.co.gscode.auth.token.config.JwtProperties
import kr.co.gscode.common.auth.InstrumentationJwt
import kr.co.gscode.common.auth.InstrumentationPurpose
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.options
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.testcontainers.containers.GenericContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.MountableFile
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@SpringBootTest(
    properties = [
        "server.ssl.enabled=false",
        // 사용자 관리 API 문서를 확인하려고 로컬 개발(bootRun)처럼 API 문서를 켭니다. 기본값은 꺼짐입니다(S15P31A406-573).
        "springdoc.api-docs.enabled=true",
    ],
)
@ActiveProfiles("local")
@AutoConfigureMockMvc
@Import(AuthTestConfiguration::class)
class UserManagementTests {
    @Autowired lateinit var instrumentationSigningKey: RSAKey

    @Autowired lateinit var jwtProperties: JwtProperties

    @Test
    fun instrumentationTokensAreIssuedOnlyToAdminsAndCannotAuthenticateAsUsers() {
        val endpoint = "/api/v1/auth/service-tokens"

        fun issue(
            token: String?,
            purpose: String,
        ) = mvc.post(endpoint) {
            if (token != null) header("Authorization", "Bearer " + token)
            contentType = MediaType.APPLICATION_JSON
            content = "{\"purpose\":\"$purpose\"}"
        }

        issue(null, "HEALTH_CHECK").andExpect { status { isUnauthorized() } }
        for (role in listOf("DEVELOPER", "REVIEWER")) {
            val pair = if (role == "DEVELOPER") login("issuer-developer") else privileged("issuer-reviewer", role)
            issue(pair.accessToken, "HEALTH_CHECK").andExpect { status { isForbidden() } }
        }
        val admin = privileged("issuer-admin")
        for (purpose in InstrumentationPurpose.entries) {
            val response =
                issue(admin.accessToken, purpose.name)
                    .andExpect {
                        status { isCreated() }
                        header { string("Cache-Control", "no-store") }
                        jsonPath("$.data.tokenType") { value("Bearer") }
                    }.andReturn()
                    .response
            val value = JsonPath.read<String>(response.contentAsString, "$.data.accessToken")
            val decoded =
                InstrumentationJwt
                    .decoder(
                        instrumentationSigningKey.toRSAPublicKey(),
                        jwtProperties.issuer,
                        purpose,
                    ).decode(value)
            assertEquals(purpose.scope, decoded.getClaimAsString("scope"))
            assertFailsWith<JwtException> { decoder.decode(value) }
            issue(value, "HEALTH_CHECK").andExpect { status { isUnauthorized() } }
        }
        issue(admin.accessToken, "UNKNOWN").andExpect { status { isBadRequest() } }
    }

    @Autowired lateinit var mvc: MockMvc

    @Autowired lateinit var jdbc: JdbcTemplate

    @Autowired lateinit var redis: StringRedisTemplate

    @Autowired lateinit var sessions: SessionService

    @Autowired lateinit var decoder: JwtDecoder

    @Autowired lateinit var postgresContainer: PostgreSQLContainer

    @Autowired lateinit var redisContainer: GenericContainer<*>

    @BeforeEach
    fun clean() {
        requireNotNull(redis.connectionFactory).connection.use { it.serverCommands().flushDb() }
        jdbc.update("DELETE FROM member")
    }

    private fun login(subject: String): TokenPair =
        sessions.refresh(
            sessions.login(subject, "사용자-" + subject, subject + "@example.invalid").token,
        )

    private fun memberId(subject: String): Long =
        requireNotNull(
            jdbc.queryForObject("SELECT member_id FROM member WHERE sso_subject = ?", Long::class.java, subject),
        )

    private fun epoch(id: Long): String = requireNotNull(redis.opsForValue().get("auth:member:$id:epoch"))

    private fun privileged(
        subject: String,
        role: String = "ADMIN",
    ): TokenPair {
        login(subject)
        jdbc.update("UPDATE member SET role = CAST(? AS member_role) WHERE sso_subject = ?", role, subject)
        sessions.revokeMember(memberId(subject))
        return login(subject)
    }

    private fun change(
        token: String,
        id: Long,
        role: String,
    ) = mvc.patch("/api/v1/users/" + id + "/role") {
        header("Authorization", "Bearer " + token)
        contentType = MediaType.APPLICATION_JSON
        content = "{\"role\":\"" + role + "\"}"
    }

    @Test
    fun adminCanSearchAndReadButOtherRolesCannotManageUsers() {
        val developer = login("developer")
        assertEquals(listOf("DEVELOPER"), decoder.decode(developer.accessToken).getClaimAsStringList("roles"))
        val reviewer = privileged("reviewer", "REVIEWER")
        val admin = privileged("admin")
        mvc.get("/api/v1/users").andExpect { status { isUnauthorized() } }
        for (token in listOf(developer.accessToken, reviewer.accessToken)) {
            mvc
                .get("/api/v1/users") { header("Authorization", "Bearer " + token) }
                .andExpect { status { isForbidden() } }
            mvc
                .get("/api/v1/users/" + memberId("developer")) { header("Authorization", "Bearer " + token) }
                .andExpect { status { isForbidden() } }
            change(token, memberId("developer"), "ADMIN").andExpect { status { isForbidden() } }
        }
        mvc
            .get("/api/v1/users") {
                header("Authorization", "Bearer " + admin.accessToken)
                param("keyword", "DEVELOPER@example.invalid")
                param("role", "DEVELOPER")
                param("size", "1")
            }.andExpect {
                status { isOk() }
                jsonPath("$.totalCount") { value(1) }
                jsonPath("$.page") { value(1) }
                jsonPath("$.data[0].userId") { value(memberId("developer")) }
                jsonPath("$.data[0].epoch") { doesNotExist() }
            }
        mvc
            .get("/api/v1/users/" + memberId("reviewer")) { header("Authorization", "Bearer " + admin.accessToken) }
            .andExpect {
                status { isOk() }
                jsonPath("$.data.role") { value("REVIEWER") }
            }
        assertEquals(listOf("REVIEWER"), decoder.decode(login("reviewer").accessToken).getClaimAsStringList("roles"))
    }

    @Test
    fun roleChangeInvalidatesAllOldSessionsAndSameRoleIsNoOp() {
        val admin = privileged("admin")
        val devices = listOf(login("target"), login("target"))
        val id = memberId("target")
        val previousEpoch = epoch(id)
        change(admin.accessToken, id, "REVIEWER").andExpect {
            status { isOk() }
            jsonPath("$.data.role") { value("REVIEWER") }
        }
        for (pair in devices) {
            assertFailsWith<JwtException> { decoder.decode(pair.accessToken) }
            assertFailsWith<BadCredentialsException> { sessions.refresh(pair.refresh.token) }
        }
        assertNotEquals(previousEpoch, epoch(id))
        val next = login("target")
        val nextEpoch = epoch(id)
        assertEquals(listOf("REVIEWER"), decoder.decode(next.accessToken).getClaimAsStringList("roles"))
        change(admin.accessToken, id, "REVIEWER").andExpect { status { isOk() } }
        decoder.decode(next.accessToken)
        assertEquals(nextEpoch, epoch(id))
        change(admin.accessToken, id, "DEVELOPER").andExpect { status { isOk() } }
        devices.forEach { assertFailsWith<JwtException> { decoder.decode(it.accessToken) } }
    }

    @Test
    fun rejectsSelfChangeInvalidInputAndMissingUser() {
        val admin = privileged("admin")
        val id = memberId("admin")
        change(admin.accessToken, id, "DEVELOPER").andExpect { status { isForbidden() } }
        change(admin.accessToken, Long.MAX_VALUE, "DEVELOPER").andExpect { status { isNotFound() } }
        change(admin.accessToken, id, "OWNER").andExpect { status { isBadRequest() } }
        for (query in listOf("page=0", "size=101", "page=abc")) {
            mvc
                .get("/api/v1/users?" + query) { header("Authorization", "Bearer " + admin.accessToken) }
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("$.error.code") { value("ERR-COMMON-01") }
                }
        }
    }

    @Test
    fun adminChangesProjectLimitWithoutEndingSessions() {
        val developer = login("developer")
        val admin = privileged("admin")
        val id = memberId("developer")
        val previousEpoch = epoch(id)

        fun changeLimit(
            token: String,
            target: Long,
            body: String,
        ) = mvc.patch("/api/v1/users/" + target + "/project-limit") {
            header("Authorization", "Bearer " + token)
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

        mvc
            .get("/api/v1/users/" + id) { header("Authorization", "Bearer " + admin.accessToken) }
            .andExpect { jsonPath("$.data.projectLimit") { value(5) } }
        changeLimit(developer.accessToken, id, "{\"projectLimit\":10}").andExpect { status { isForbidden() } }
        changeLimit(admin.accessToken, id, "{\"projectLimit\":10}").andExpect {
            status { isOk() }
            jsonPath("$.data.userId") { value(id) }
            jsonPath("$.data.projectLimit") { value(10) }
        }
        assertEquals(10, jdbc.queryForObject("SELECT project_limit FROM member WHERE member_id = ?", Int::class.java, id))
        assertEquals(previousEpoch, epoch(id))
        decoder.decode(developer.accessToken)
        // 자기 상한도 바꿀 수 있고, 0은 새 프로젝트를 막는 값입니다.
        changeLimit(admin.accessToken, memberId("admin"), "{\"projectLimit\":0}").andExpect { status { isOk() } }
        for (body in listOf("{\"projectLimit\":-1}", "{\"projectLimit\":101}", "{}")) {
            changeLimit(admin.accessToken, id, body).andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("ERR-COMMON-01") }
                jsonPath("$.error.fields[0].field") { value("projectLimit") }
            }
        }
        changeLimit(admin.accessToken, Long.MAX_VALUE, "{\"projectLimit\":3}").andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-USER-01") }
        }
    }

    @Test
    fun concurrentDemotionsLeaveOneAdminAndRejectRevokedActor() {
        val first = privileged("first")
        val second = privileged("second")
        val firstId = memberId("first")
        val secondId = memberId("second")
        val barrier = CyclicBarrier(2)
        Executors.newFixedThreadPool(2).use { pool ->
            val results =
                pool
                    .invokeAll(
                        listOf(
                            Callable {
                                barrier.await()
                                change(first.accessToken, secondId, "DEVELOPER").andReturn().response.status
                            },
                            Callable {
                                barrier.await()
                                change(second.accessToken, firstId, "DEVELOPER").andReturn().response.status
                            },
                        ),
                    ).map { it.get() }
            assertEquals(1, results.count { it == 200 })
            assertTrue(results.single { it != 200 } in listOf(401, 403))
        }
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM member WHERE role = 'ADMIN'", Int::class.java))
    }

    @Test
    fun concurrentRefreshCannotReviveOldSessionAfterRoleChange() {
        val admin = privileged("admin")
        val pair = login("target")
        val id = memberId("target")
        val barrier = CyclicBarrier(2)
        Executors.newFixedThreadPool(2).use { pool ->
            val refresh =
                pool.submit(
                    Callable {
                        barrier.await()
                        runCatching { sessions.refresh(pair.refresh.token) }
                    },
                )
            val update =
                pool.submit(
                    Callable {
                        barrier.await()
                        change(admin.accessToken, id, "REVIEWER").andReturn().response.status
                    },
                )
            assertEquals(200, update.get())
            refresh
                .get()
                .onSuccess {
                    assertFailsWith<JwtException> { decoder.decode(it.accessToken) }
                    assertFailsWith<BadCredentialsException> { sessions.refresh(it.refresh.token) }
                }.onFailure { assertTrue(it is BadCredentialsException) }
        }
    }

    @Test
    fun roleUpdateFailurePreservesRoleAndSessions() {
        val admin = privileged("admin")
        val pair = login("target")
        val id = memberId("target")
        val previousEpoch = epoch(id)
        jdbc.execute(
            """CREATE FUNCTION test_reject_role_update() RETURNS trigger LANGUAGE plpgsql AS '
                BEGIN RAISE EXCEPTION ''역할 갱신 실패''; END;
            '""",
        )
        jdbc.execute(
            """CREATE TRIGGER test_reject_role_update AFTER UPDATE OF role ON member
                FOR EACH ROW EXECUTE FUNCTION test_reject_role_update()""",
        )
        try {
            change(admin.accessToken, id, "REVIEWER").andExpect { status { isServiceUnavailable() } }
            assertEquals("DEVELOPER", jdbc.queryForObject("SELECT role FROM member WHERE member_id = ?", String::class.java, id))
            assertEquals(previousEpoch, epoch(id))
            decoder.decode(pair.accessToken)
        } finally {
            jdbc.execute("DROP TRIGGER test_reject_role_update ON member")
            jdbc.execute("DROP FUNCTION test_reject_role_update()")
        }
    }

    @Test
    fun legacySessionWithoutEpochRequiresLogin() {
        val pair = login("target")
        val jwt = decoder.decode(pair.accessToken)
        redis.opsForHash<String, String>().delete("auth:session:" + jwt.getClaimAsString("sid"), "epoch")
        assertFailsWith<JwtException> { decoder.decode(pair.accessToken) }
        assertFailsWith<BadCredentialsException> { sessions.refresh(pair.refresh.token) }
    }

    @Test
    fun missingEpochCannotReviveOldSessionsWhenInitializedAgain() {
        val pair = login("target")
        val id = memberId("target")
        val before = epoch(id)
        redis.delete("auth:member:$id:epoch")
        assertFailsWith<JwtException> { decoder.decode(pair.accessToken) }
        val next = login("target")
        assertNotEquals(before, epoch(id))
        assertFailsWith<JwtException> { decoder.decode(pair.accessToken) }
        assertFailsWith<BadCredentialsException> { sessions.refresh(pair.refresh.token) }
        decoder.decode(next.accessToken)
    }

    @Test
    fun redisInvalidationFailureRollsBackRoleChange() {
        val admin = privileged("admin")
        val pair = login("target")
        val id = memberId("target")
        val before = epoch(id)
        // 권한 검사 캐시를 채워 두고 역할 변경의 epoch SET 실패만 검증합니다.
        decoder.decode(admin.accessToken)
        decoder.decode(pair.accessToken)
        assertEquals(0, redisContainer.execInContainer("redis-cli", "ACL", "SETUSER", "default", "-set").exitCode)
        try {
            change(admin.accessToken, id, "REVIEWER").andExpect { status { isServiceUnavailable() } }
            assertEquals("DEVELOPER", jdbc.queryForObject("SELECT role FROM member WHERE member_id = ?", String::class.java, id))
            assertEquals(before, epoch(id))
            decoder.decode(pair.accessToken)
        } finally {
            redisContainer.execInContainer("redis-cli", "ACL", "SETUSER", "default", "+set")
        }
    }

    @Test
    fun commitFailureKeepsSessionsRevokedWithoutChangingRole() {
        val admin = privileged("admin")
        val pair = login("target")
        val id = memberId("target")
        val before = epoch(id)
        jdbc.execute(
            """CREATE FUNCTION test_reject_role_commit() RETURNS trigger LANGUAGE plpgsql AS '
                BEGIN RAISE EXCEPTION ''역할 커밋 실패''; END;
            '""",
        )
        jdbc.execute(
            """CREATE CONSTRAINT TRIGGER test_reject_role_commit AFTER UPDATE ON member
                DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION test_reject_role_commit()""",
        )
        try {
            change(admin.accessToken, id, "REVIEWER").andExpect { status { isServiceUnavailable() } }
            assertEquals("DEVELOPER", jdbc.queryForObject("SELECT role FROM member WHERE member_id = ?", String::class.java, id))
            assertNotEquals(before, epoch(id))
            assertFailsWith<JwtException> { decoder.decode(pair.accessToken) }
            assertFailsWith<BadCredentialsException> { sessions.refresh(pair.refresh.token) }
        } finally {
            jdbc.execute("DROP TRIGGER test_reject_role_commit ON member")
            jdbc.execute("DROP FUNCTION test_reject_role_commit()")
        }
    }

    @Test
    fun loginWaitsUntilRoleChangeCommitsBeforeCapturingEpoch() {
        val pair = login("target")
        val id = memberId("target")
        requireNotNull(jdbc.dataSource).connection.use { writer ->
            writer.autoCommit = false
            writer.createStatement().use { it.execute("SELECT pg_advisory_xact_lock(290029)") }
            writer.prepareStatement("UPDATE member SET role = 'REVIEWER' WHERE member_id = ?").use {
                it.setLong(1, id)
                it.executeUpdate()
            }
            sessions.revokeMember(id)
            val started = CountDownLatch(1)
            Executors.newSingleThreadExecutor().use { pool ->
                val pending =
                    pool.submit(
                        Callable {
                            started.countDown()
                            login("target")
                        },
                    )
                try {
                    assertTrue(started.await(2, TimeUnit.SECONDS))
                    assertFailsWith<TimeoutException> { pending.get(200, TimeUnit.MILLISECONDS) }
                    writer.commit()
                    val next = pending.get(5, TimeUnit.SECONDS)
                    assertEquals(listOf("REVIEWER"), decoder.decode(next.accessToken).getClaimAsStringList("roles"))
                    assertFailsWith<JwtException> { decoder.decode(pair.accessToken) }
                } finally {
                    writer.rollback()
                }
            }
        }
    }

    @Test
    fun openApiDocumentsUserManagementWithBearerAuthentication() {
        val admin = privileged("admin")
        // 문서를 켜도 토큰 없이는 열리지 않습니다.
        mvc.get("/v3/api-docs").andExpect { status { isUnauthorized() } }
        mvc
            .get("/v3/api-docs") { header("Authorization", "Bearer " + admin.accessToken) }
            .andExpect {
                status { isOk() }
                jsonPath("$.paths['/api/v1/users'].get") { exists() }
                jsonPath("$.paths['/api/v1/users/{userId}/role'].patch.security[0].platformBearer") { exists() }
            }
    }

    @Test
    fun bootstrapAdminScriptOnlyAllowsInitialAssignment() {
        val before = login("bootstrap")
        val id = memberId("bootstrap")
        postgresContainer.copyFileToContainer(
            MountableFile.forHostPath(Path.of("scripts/bootstrap-admin.sql").toAbsolutePath()),
            "/tmp/bootstrap-admin.sql",
        )

        fun bootstrap() =
            postgresContainer.execInContainer(
                "psql",
                "-U",
                postgresContainer.username,
                "-d",
                postgresContainer.databaseName,
                "-v",
                "member_id=" + id,
                "-f",
                "/tmp/bootstrap-admin.sql",
            )
        assertEquals(0, bootstrap().exitCode)
        // 운영 절차처럼 로그인·갱신 차단 상태에서 대상 Redis epoch를 삭제합니다.
        redis.delete("auth:member:$id:epoch")
        assertFailsWith<JwtException> { decoder.decode(before.accessToken) }
        assertEquals(listOf("ADMIN"), decoder.decode(login("bootstrap").accessToken).getClaimAsStringList("roles"))
        assertTrue(bootstrap().exitCode != 0)
    }

    @Test
    fun obsoleteHistoryCleanupPreservesMembersAndSessions() {
        val pair = privileged("cleanup")
        val id = memberId("cleanup")
        try {
            // 이전 설치에 남아 있는 이력과 회원 FK를 재현합니다.
            jdbc.execute("CREATE TABLE member_role_history (member_id BIGINT REFERENCES member(member_id))")
            jdbc.update("INSERT INTO member_role_history(member_id) VALUES (?)", id)
            postgresContainer.copyFileToContainer(
                MountableFile.forHostPath(Path.of("scripts/remove-role-history.sql").toAbsolutePath()),
                "/tmp/remove-role-history.sql",
            )
            repeat(2) {
                val result =
                    postgresContainer.execInContainer(
                        "psql",
                        "-U",
                        postgresContainer.username,
                        "-d",
                        postgresContainer.databaseName,
                        "-f",
                        "/tmp/remove-role-history.sql",
                    )
                assertEquals(0, result.exitCode)
            }
            assertEquals(
                0L,
                jdbc.queryForObject(
                    """SELECT count(*) FROM information_schema.tables
                        WHERE table_schema = current_schema() AND table_name = 'member_role_history'""",
                    Long::class.java,
                ),
            )
            assertEquals("ADMIN", jdbc.queryForObject("SELECT role FROM member WHERE member_id = ?", String::class.java, id))
            decoder.decode(pair.accessToken)
        } finally {
            jdbc.execute("DROP TABLE IF EXISTS member_role_history")
        }
    }

    @Test
    fun obsoleteDbVersionCleanupPreservesMembersAndRedisSessions() {
        val pair = privileged("version-cleanup")
        val id = memberId("version-cleanup")
        val before = epoch(id)
        try {
            jdbc.execute("ALTER TABLE member ADD COLUMN auth_version BIGINT NOT NULL DEFAULT 1")
            postgresContainer.copyFileToContainer(
                MountableFile.forHostPath(Path.of("scripts/remove-db-auth-version.sql").toAbsolutePath()),
                "/tmp/remove-db-auth-version.sql",
            )
            repeat(2) {
                val result =
                    postgresContainer.execInContainer(
                        "psql",
                        "-U",
                        postgresContainer.username,
                        "-d",
                        postgresContainer.databaseName,
                        "-f",
                        "/tmp/remove-db-auth-version.sql",
                    )
                assertEquals(0, result.exitCode)
            }
            assertEquals(
                0L,
                jdbc.queryForObject(
                    """SELECT count(*) FROM information_schema.columns WHERE table_schema = current_schema()
                        AND table_name = 'member' AND column_name = 'auth_version'""",
                    Long::class.java,
                ),
            )
            assertEquals("ADMIN", jdbc.queryForObject("SELECT role FROM member WHERE member_id = ?", String::class.java, id))
            assertEquals(before, epoch(id))
            decoder.decode(pair.accessToken)
            val next = sessions.refresh(pair.refresh.token)
            decoder.decode(next.accessToken)
        } finally {
            jdbc.execute("ALTER TABLE member DROP COLUMN IF EXISTS auth_version")
        }
    }

    @Test
    fun legacyVarcharRoleColumnRemainsCompatible() {
        jdbc.execute("ALTER TABLE member ALTER COLUMN role DROP DEFAULT")
        jdbc.execute("ALTER TABLE member ALTER COLUMN role TYPE VARCHAR(20) USING role::text")
        jdbc.execute("ALTER TABLE member ALTER COLUMN role SET DEFAULT 'DEVELOPER'")
        try {
            val admin = privileged("admin")
            val old = login("legacy")
            change(admin.accessToken, memberId("legacy"), "REVIEWER").andExpect { status { isOk() } }
            mvc
                .get("/api/v1/users?role=REVIEWER") { header("Authorization", "Bearer " + admin.accessToken) }
                .andExpect {
                    status { isOk() }
                    jsonPath("$.totalCount") { value(1) }
                }
            assertFailsWith<JwtException> { decoder.decode(old.accessToken) }
        } finally {
            jdbc.execute("ALTER TABLE member ALTER COLUMN role DROP DEFAULT")
            jdbc.execute("ALTER TABLE member ALTER COLUMN role TYPE member_role USING role::member_role")
            jdbc.execute("ALTER TABLE member ALTER COLUMN role SET DEFAULT 'DEVELOPER'")
        }
    }

    @Test
    fun advisoryLockTimeoutReturnsFailureWithoutChangingRole() {
        assertLockTimeoutRollsBack("SELECT pg_advisory_xact_lock(290029)")
    }

    @Test
    fun memberUpdateLockTimeoutLeavesRoleAndSessionsUnchanged() {
        assertLockTimeoutRollsBack("LOCK TABLE member IN SHARE MODE")
    }

    private fun assertLockTimeoutRollsBack(lockSql: String) {
        val admin = privileged("admin")
        val pair = login("target")
        val id = memberId("target")
        val previousEpoch = epoch(id)
        requireNotNull(jdbc.dataSource).connection.use { blocker ->
            blocker.autoCommit = false
            blocker.createStatement().use { it.execute(lockSql) }
            Executors.newSingleThreadExecutor().use { pool ->
                val pending = pool.submit(Callable { change(admin.accessToken, id, "REVIEWER") })
                try {
                    // 잠금을 유지한 상태에서도 제한 시간 안에 실패 응답이 반환되어야 합니다.
                    pending.get(12, TimeUnit.SECONDS).andExpect {
                        status { isServiceUnavailable() }
                        jsonPath("$.error.code") { value("ERR-COMMON-08") }
                    }
                } finally {
                    blocker.rollback()
                }
            }
        }
        assertEquals("DEVELOPER", jdbc.queryForObject("SELECT role FROM member WHERE member_id = ?", String::class.java, id))
        assertEquals(previousEpoch, epoch(id))
        decoder.decode(pair.accessToken)
        // 잠금 해제 후 정상 변경이 가능하고 풀 커넥션의 트랜잭션이 정리되었는지 확인합니다.
        change(admin.accessToken, id, "REVIEWER").andExpect { status { isOk() } }
        assertFailsWith<JwtException> { decoder.decode(pair.accessToken) }
    }

    @Test
    fun corsAllowsRolePatchFromConfiguredOrigin() {
        mvc
            .options("/api/v1/users/1/role") {
                header("Origin", "https://gscode.localhost:5173")
                header("Access-Control-Request-Method", "PATCH")
                header("Access-Control-Request-Headers", "Authorization,Content-Type")
            }.andExpect { status { isOk() } }
    }
}
