package kr.co.gscode.deployment.deploy

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import tools.jackson.databind.json.JsonMapper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.assertEquals

/**
 * 같은 앱에 공개 배포 요청이 동시에 들어와도 승인 대기 요청이 하나만 생기는지 확인합니다.
 * 요청마다 트랜잭션을 커밋해야 하므로 테스트 트랜잭션을 쓰지 않고, 끝나면 데이터를 지웁니다.
 */
@IntegrationTest
class ReleaseRequestConcurrencyTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val jsonMapper: JsonMapper,
) {
    private var ownerId = 0L
    private var projectId = 0L

    @BeforeEach
    fun setUp() {
        ownerId =
            queryForId(
                """
                INSERT INTO member (name, sso_subject, email)
                VALUES ('owner', 'sso-owner', 'owner@example.com') RETURNING member_id
                """.trimIndent(),
            )
        val templateId =
            queryForId("INSERT INTO template (name, repo_url) VALUES ('concurrency', 'test/concurrency') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, develop_image_name)
                VALUES ('동시 요청 앱', 'FE_ONLY', 'ETC', $ownerId, $templateId, 'concurrent-release', 'gscode/concurrent-release:1')
                RETURNING app_id
                """.trimIndent(),
            )
    }

    @AfterEach
    fun cleanUp() {
        listOf("publish_request", "app", "template", "member").forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `같은 앱에 공개 배포를 동시에 요청하면 하나만 승인 대기로 남는다`() {
        val results = sendConcurrently(2)

        assertEquals(listOf(202, 409), results.map { it.first }.sorted())
        assertEquals("ERR-DEP-03", results.single { it.first == 409 }.second)
        assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM publish_request WHERE app_id = ?", Int::class.java, projectId))
    }

    /** 같은 요청을 동시에 보내고 (상태 코드, 오류 코드) 목록을 돌려줍니다. */
    private fun sendConcurrently(count: Int): List<Pair<Int, String?>> {
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(count)
        try {
            val futures =
                (1..count).map {
                    executor.submit<Pair<Int, String?>> {
                        start.await()
                        val response =
                            mockMvc
                                .post("/api/v1/projects/$projectId/deployments/release") {
                                    header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(ownerId))
                                    contentType = MediaType.APPLICATION_JSON
                                    content =
                                        """{"imageName": "gscode/concurrent-release:1", "changeLog": "첫 공개", "accessScope": {"companyWide": true}}"""
                                }.andReturn()
                                .response
                        val code = jsonMapper.readTree(response.contentAsString).path("error").path("code")
                        response.status to code.takeUnless { it.isMissingNode }?.asString()
                    }
                }
            start.countDown()
            return futures.map { it.get() }
        } finally {
            executor.shutdown()
        }
    }

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
