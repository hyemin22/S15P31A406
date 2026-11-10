package kr.co.gscode.deployment.project

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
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
 * 같은 요청이 동시에 들어와도 중복 등록과 1인당 개수 초과가 생기지 않는지 확인합니다.
 * 요청마다 트랜잭션을 커밋해야 하므로 테스트 트랜잭션을 쓰지 않고, 끝나면 데이터를 지웁니다.
 */
@IntegrationTest
class ProjectConcurrencyTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val gitLab: FakeGitLabClient,
) {
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'test/frontend') RETURNING template_id")
        gitLab.reset()
        gitLab.addProject("test/frontend")
    }

    @AfterEach
    fun cleanUp() {
        listOf("app_data_source", "app", "template", "member").forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `서로 다른 회원이 같은 도메인을 동시에 등록하면 하나만 성공한다`() {
        val first = insertMember("first")
        val second = insertMember("second")

        val results =
            sendConcurrently(
                first to body("첫 번째 앱", "same-domain"),
                second to body("두 번째 앱", "same-domain"),
            )

        assertEquals(listOf(201, 409), results.map { it.first }.sorted())
        assertEquals("ERR-PROJ-04", results.single { it.first == 409 }.second)
    }

    @Test
    fun `서로 다른 회원이 같은 이름을 동시에 등록하면 번호를 나눠 모두 성공한다`() {
        val first = insertMember("first")
        val second = insertMember("second")
        val results =
            sendConcurrently(
                first to body("프로젝트", "first-project"),
                second to body("프로젝트", "second-project"),
            )

        assertEquals(listOf(201, 201), results.map { it.first }.sorted())
        assertEquals(setOf("프로젝트", "프로젝트-2"), jdbcTemplate.queryForList("SELECT name FROM app", String::class.java).toSet())
        assertEquals(2, gitLab.forkRequests.size)
    }

    @Test
    fun `같은 회원이 마지막 한 자리에 동시에 등록하면 하나만 성공한다`() {
        val owner = insertMember("owner")
        repeat(4) { queryForId(insertAppSql(owner, "기존 앱 $it", "existing-$it")) }

        val results =
            sendConcurrently(
                owner to body("새 앱 1", "new-app-1"),
                owner to body("새 앱 2", "new-app-2"),
            )

        assertEquals(listOf(201, 409), results.map { it.first }.sorted())
        assertEquals("ERR-PROJ-06", results.single { it.first == 409 }.second)
    }

    /** 요청을 동시에 보내고 (상태 코드, 오류 코드) 목록을 돌려줍니다. */
    private fun sendConcurrently(vararg requests: Pair<Long, String>): List<Pair<Int, String?>> {
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(requests.size)
        try {
            val futures =
                requests.map { (memberId, body) ->
                    executor.submit<Pair<Int, String?>> {
                        start.await()
                        val response =
                            mockMvc
                                .post("/api/v1/projects") {
                                    header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
                                    contentType = MediaType.APPLICATION_JSON
                                    content = body
                                }.andReturn()
                                .response
                        val code = jsonMapper.readTree(response.contentAsString).path("error").path("code")
                        val errorCode = code.takeUnless { it.isMissingNode }?.asString()
                        response.status to errorCode
                    }
                }
            start.countDown()
            return futures.map { it.get() }
        } finally {
            executor.shutdown()
        }
    }

    private fun body(
        name: String,
        domain: String,
    ) = """{"name": "$name", "domain": "$domain", "type": "STATIC_WEBSITE", "category": "ETC", "templateId": $templateId}"""

    private fun insertMember(name: String): Long =
        queryForId(
            """
            INSERT INTO member (name, sso_subject, email)
            VALUES ('$name', 'sso-$name', '$name@example.com') RETURNING member_id
            """.trimIndent(),
        )

    private fun insertAppSql(
        ownerId: Long,
        name: String,
        domain: String,
    ) = """
        INSERT INTO app (name, type, category, owner_id, template_id, domain)
        VALUES ('$name', 'FE_ONLY', 'ETC', $ownerId, $templateId, '$domain') RETURNING app_id
        """.trimIndent()

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
