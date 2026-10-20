package kr.co.gscode.auth

import kr.co.gscode.auth.session.service.SessionService
import kr.co.gscode.auth.session.service.TokenPair
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.core.io.ClassPathResource
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.init.ScriptUtils
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.options
import org.springframework.test.web.servlet.patch
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.MountableFile
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@SpringBootTest(
    properties = [
        "server.ssl.enabled=false",
        "spring.sql.init.mode=always",
        "spring.sql.init.schema-locations=classpath:db/auth-schema.sql",
    ],
)
@ActiveProfiles("local")
@AutoConfigureMockMvc
@Import(AuthTestConfiguration::class)
class UserManagementTests {
    @Autowired lateinit var mvc: MockMvc

    @Autowired lateinit var jdbc: JdbcTemplate

    @Autowired lateinit var redis: StringRedisTemplate

    @Autowired lateinit var sessions: SessionService

    @Autowired lateinit var decoder: JwtDecoder

    @Autowired lateinit var postgresContainer: PostgreSQLContainer

    @BeforeEach
    fun clean() {
        requireNotNull(redis.connectionFactory).connection.use { it.serverCommands().flushDb() }
        jdbc.update("DELETE FROM member_role_history")
        jdbc.update("DELETE FROM member")
    }

    private fun login(subject: String): TokenPair =
        sessions.refresh(
            sessions.login(subject, "사용자-" + subject, subject + "@example.invalid", "employee-" + subject).token,
        )

    private fun memberId(subject: String): Long =
        requireNotNull(
            jdbc.queryForObject("SELECT member_id FROM member WHERE sso_subject = ?", Long::class.java, subject),
        )

    private fun privileged(
        subject: String,
        role: String = "ADMIN",
    ): TokenPair {
        login(subject)
        jdbc.update("UPDATE member SET role = CAST(? AS member_role), auth_version = auth_version + 1 WHERE sso_subject = ?", role, subject)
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
                param("keyword", "employee-developer")
                param("role", "DEVELOPER")
                param("size", "1")
            }.andExpect {
                status { isOk() }
                jsonPath("$.totalCount") { value(1) }
                jsonPath("$.page") { value(1) }
                jsonPath("$.data[0].userId") { value(memberId("developer")) }
                jsonPath("$.data[0].authVersion") { doesNotExist() }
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
        change(admin.accessToken, id, "REVIEWER").andExpect {
            status { isOk() }
            jsonPath("$.data.role") { value("REVIEWER") }
        }
        for (pair in devices) {
            assertFailsWith<JwtException> { decoder.decode(pair.accessToken) }
            assertFailsWith<BadCredentialsException> { sessions.refresh(pair.refresh.token) }
        }
        assertEquals(
            1,
            jdbc.queryForObject(
                "SELECT count(*) FROM member_role_history WHERE actor_id = ? AND member_id = ? AND previous_role = 'DEVELOPER' AND new_role = 'REVIEWER'",
                Int::class.java,
                memberId("admin"),
                id,
            ),
        )
        val next = login("target")
        assertEquals(listOf("REVIEWER"), decoder.decode(next.accessToken).getClaimAsStringList("roles"))
        change(admin.accessToken, id, "REVIEWER").andExpect { status { isOk() } }
        decoder.decode(next.accessToken)
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM member_role_history", Int::class.java))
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
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM member_role_history", Int::class.java))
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
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM member_role_history", Int::class.java))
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
    fun auditFailureRollsBackRoleAndVersionTogether() {
        val admin = privileged("admin")
        val pair = login("target")
        val id = memberId("target")
        jdbc.execute("ALTER TABLE member_role_history ADD CONSTRAINT test_reject_history CHECK (new_role <> 'REVIEWER')")
        try {
            change(admin.accessToken, id, "REVIEWER").andExpect { status { isServiceUnavailable() } }
            assertEquals("DEVELOPER", jdbc.queryForObject("SELECT role FROM member WHERE member_id = ?", String::class.java, id))
            assertEquals(1L, jdbc.queryForObject("SELECT auth_version FROM member WHERE member_id = ?", Long::class.java, id))
            decoder.decode(pair.accessToken)
        } finally {
            jdbc.execute("ALTER TABLE member_role_history DROP CONSTRAINT test_reject_history")
        }
    }

    @Test
    fun legacySessionWithoutAuthVersionRequiresLogin() {
        val pair = login("target")
        val jwt = decoder.decode(pair.accessToken)
        redis.opsForHash<String, String>().delete("auth:session:" + jwt.getClaimAsString("sid"), "authVersion")
        assertFailsWith<JwtException> { decoder.decode(pair.accessToken) }
        assertFailsWith<BadCredentialsException> { sessions.refresh(pair.refresh.token) }
    }

    @Test
    fun openApiDocumentsUserManagementWithBearerAuthentication() {
        val admin = privileged("admin")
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
        assertFailsWith<JwtException> { decoder.decode(before.accessToken) }
        assertEquals(listOf("ADMIN"), decoder.decode(login("bootstrap").accessToken).getClaimAsStringList("roles"))
        assertTrue(bootstrap().exitCode != 0)
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM member_role_history WHERE actor_id = member_id", Int::class.java))
    }

    @Test
    fun legacyVarcharSchemaRemainsCompatibleAfterIdempotentUpgrade() {
        jdbc.execute("ALTER TABLE member ALTER COLUMN role DROP DEFAULT")
        jdbc.execute("ALTER TABLE member ALTER COLUMN role TYPE VARCHAR(20) USING role::text")
        jdbc.execute("ALTER TABLE member ALTER COLUMN role SET DEFAULT 'DEVELOPER'")
        try {
            requireNotNull(jdbc.dataSource).connection.use { ScriptUtils.executeSqlScript(it, ClassPathResource("db/auth-schema.sql")) }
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
    fun auditInsertLockTimeoutRollsBackAlreadyUpdatedRoleAndVersion() {
        assertLockTimeoutRollsBack("LOCK TABLE member_role_history IN ACCESS EXCLUSIVE MODE")
    }

    private fun assertLockTimeoutRollsBack(lockSql: String) {
        val admin = privileged("admin")
        val pair = login("target")
        val id = memberId("target")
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
        assertEquals(1L, jdbc.queryForObject("SELECT auth_version FROM member WHERE member_id = ?", Long::class.java, id))
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM member_role_history", Int::class.java))
        decoder.decode(pair.accessToken)
        // 잠금 해제 후 정상 변경이 가능하고 풀 커넥션의 트랜잭션이 정리되었는지 확인합니다.
        change(admin.accessToken, id, "REVIEWER").andExpect { status { isOk() } }
        assertFailsWith<JwtException> { decoder.decode(pair.accessToken) }
    }

    @Test
    fun corsAllowsRolePatchFromConfiguredOrigin() {
        mvc
            .options("/api/v1/users/1/role") {
                header("Origin", "https://localhost:5173")
                header("Access-Control-Request-Method", "PATCH")
                header("Access-Control-Request-Headers", "Authorization,Content-Type")
            }.andExpect { status { isOk() } }
    }
}
