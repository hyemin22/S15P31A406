package kr.co.gscode.deployment.datasource

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.assertEquals

/**
 * 두 관리자가 같은 테이블명을 동시에 등록해도 하나만 남는지 확인합니다. 중복을 막는 DB 제약이 없어서 잠금으로 막습니다.
 * 요청마다 트랜잭션을 커밋해야 하므로 테스트 트랜잭션을 쓰지 않고, 끝나면 데이터를 지웁니다.
 */
@IntegrationTest
class DataSourceConcurrencyTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
) {
    @AfterEach
    fun cleanUp() {
        listOf("data_source_history", "data_source", "member").forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `두 관리자가 같은 테이블명을 동시에 등록하면 하나만 성공한다`() {
        val admins = listOf(insertAdmin("first-admin"), insertAdmin("second-admin"))
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(admins.size)
        val statuses =
            try {
                val futures =
                    admins.map { adminId ->
                        executor.submit<Int> {
                            start.await()
                            mockMvc
                                .post("/api/v1/admin/data-sources") {
                                    header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(adminId, setOf(PlatformRole.ADMIN)))
                                    contentType = MediaType.APPLICATION_JSON
                                    content =
                                        """{"target": "ATHENA_TABLE", "key": "sales.daily", "permissions": ["READ"], "displayName": "판매"}"""
                                }.andReturn()
                                .response
                                .status
                        }
                    }
                start.countDown()
                futures.map { it.get() }
            } finally {
                executor.shutdown()
            }

        assertEquals(listOf(201, 409), statuses.sorted())
        assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM data_source", Int::class.java))
    }

    private fun insertAdmin(name: String): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                """
                INSERT INTO member (name, sso_subject, employee_no, email, role)
                VALUES ('$name', 'sso-$name', 'EMP-$name', '$name@example.com', 'ADMIN') RETURNING member_id
                """.trimIndent(),
                Long::class.java,
            ),
        )
}
