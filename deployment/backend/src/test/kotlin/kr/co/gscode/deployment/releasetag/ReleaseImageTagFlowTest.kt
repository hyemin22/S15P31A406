package kr.co.gscode.deployment.releasetag

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.securityscan.SecurityScanTestData
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 공개 승인 이미지 태그(S15P31A406-445) 통합 테스트입니다. 태그는 승인이 커밋된 뒤 붙이므로 테스트 트랜잭션 없이 실제로 커밋합니다.
 * ECR 대신 [ReleaseImageTagService.tagger]를 기록하는 가짜로 바꾸고, 작업 스레드 대신 바로 실행합니다.
 */
@IntegrationTest
class ReleaseImageTagFlowTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val dataSource: DataSource,
    @Autowired private val service: ReleaseImageTagService,
    @Autowired private val store: FakeDeployManifestStore,
) {
    private val calls = CopyOnWriteArrayList<Call>()
    private var failing = false
    private val originalTagger = service.tagger
    private val originalDispatch = service.dispatch
    private val memberIds = mutableListOf<Long>()
    private var templateId = 0L
    private var projectId = 0L
    private var requesterId = 0L
    private var reviewerId = 0L

    @BeforeEach
    fun setUp() {
        // 배포 정의 저장소는 꺼 두어 승인이 승격 커밋 없이 끝나게 합니다(다른 테스트가 켠 채로 남겼을 수 있음).
        store.reset()
        calls.clear()
        failing = false
        service.tagger =
            ReleaseImageTagger { id, image, apply ->
                calls += Call(id, image, apply)
                if (failing) error("ECR에 접속하지 못했습니다")
                ReleaseTagOutcome.TAGGED
            }
        service.dispatch = { it.run() }
        requesterId = insertMember("tag-requester", "DEVELOPER")
        reviewerId = insertMember("tag-reviewer", "REVIEWER")
        templateId =
            queryForId("INSERT INTO template (name, repo_url) VALUES ('tag-frontend', 'templates/tag-frontend') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain)
                VALUES ('태그 확인 대시보드', 'FE_ONLY', 'DASHBOARD', $requesterId, $templateId, 'tag-check') RETURNING app_id
                """.trimIndent(),
            )
        jdbcTemplate.update("UPDATE app SET develop_image_name = ? WHERE app_id = ?", image("a"), projectId)
    }

    @AfterEach
    fun cleanUp() {
        service.tagger = originalTagger
        service.dispatch = originalDispatch
        memberIds.forEach { jdbcTemplate.update("DELETE FROM notification WHERE recipient_id = ?", it) }
        jdbcTemplate.update("DELETE FROM app_data_source WHERE app_id = ?", projectId)
        jdbcTemplate.update("DELETE FROM publish_request WHERE app_id = ?", projectId)
        jdbcTemplate.update("DELETE FROM app WHERE app_id = ?", projectId)
        jdbcTemplate.update("DELETE FROM template WHERE template_id = ?", templateId)
        memberIds.forEach { jdbcTemplate.update("DELETE FROM member WHERE member_id = ?", it) }
        memberIds.clear()
    }

    @Test
    fun `승인이 커밋되면 승인한 산출물에 release-공개요청ID 태그를 붙인다`() {
        val publishRequestId = insertPending(image("a"))

        approve(publishRequestId).andExpect { status { isAccepted() } }

        assertEquals(listOf(Call(publishRequestId, image("a"), apply = true)), calls)
    }

    @Test
    fun `태그를 붙이지 못해도 승인은 그대로이고 다음 재시도에서 붙인다`() {
        val publishRequestId = insertPending(image("a"))
        failing = true

        approve(publishRequestId).andExpect {
            status { isAccepted() }
            jsonPath("$.data.status") { value("PROMOTING") }
        }
        assertEquals("APPROVED", status(publishRequestId))
        assertEquals(
            "OPERATING",
            jdbcTemplate.queryForObject("SELECT status::text FROM app WHERE app_id = ?", String::class.java, projectId),
        )
        assertEquals(1, calls.size)

        failing = false
        val result = service.retry()
        assertTrue(result.tagged >= 1)
        assertTrue(Call(publishRequestId, image("a"), apply = true) in calls.drop(1))
    }

    @Test
    fun `재시도는 최근 승인 요청만 보고 오래된 요청은 소급 적용에 맡긴다`() {
        val recent = insertApproved(image("a"), Duration.ofDays(1))
        val old = insertApproved(image("b"), Duration.ofDays(30))

        service.retry()

        val retried = calls.filter { it.publishRequestId in setOf(recent, old) }.map { it.publishRequestId }
        assertEquals(listOf(recent), retried)
    }

    @Test
    fun `같은 산출물을 다시 승인한 요청도 새 요청 ID로 태그를 붙인다`() {
        // 지금 공개된 버전과 같은 산출물로 공개 범위만 바꾸는 요청입니다.
        insertApproved(image("a"), Duration.ofDays(1))
        jdbcTemplate.update("UPDATE app SET status = 'OPERATING', deploy_image_name = ? WHERE app_id = ?", image("a"), projectId)
        val second = insertPending(image("a"))

        approve(second).andExpect { status { isAccepted() } }

        assertEquals(listOf(Call(second, image("a"), apply = true)), calls)
    }

    @Test
    fun `기능을 끄면 승인 때 붙이지 않고 재시도도 하지 않는다`() {
        val disabled = ReleaseImageTagService(ReleaseImageTagProperties(enabled = false), jdbcTemplate)
        disabled.tagger = service.tagger
        disabled.dispatch = { it.run() }
        insertApproved(image("a"), Duration.ofDays(1))

        disabled.onApproved(ReleaseApproved(1, image("a")))
        assertEquals(ReleaseImageTagService.RetryResult(0, 0), disabled.retry())
        assertTrue(calls.isEmpty())
        disabled.shutdown()
    }

    @Test
    fun `소급 적용은 기본이 미리보기이고 --yes일 때만 붙이며 실패가 있으면 종료 코드 1이다`() {
        val approved = insertApproved(image("a"), Duration.ofDays(400))
        val output = mutableListOf<String>()
        val connector: (Map<String, String>) -> java.sql.Connection = { dataSource.connection }

        assertEquals(0, runBackfill(emptyList(), emptyMap(), service.tagger, connector) { output += it })
        assertTrue(Call(approved, image("a"), apply = false) in calls)
        assertTrue(output.any { "publishRequestId=$approved" in it && "tag=release-$approved" in it })
        assertTrue(output.first().startsWith("미리보기"))

        calls.clear()
        assertEquals(0, runBackfill(listOf("--yes"), emptyMap(), service.tagger, connector) { output += it })
        assertTrue(Call(approved, image("a"), apply = true) in calls)

        failing = true
        assertEquals(1, runBackfill(listOf("--yes"), emptyMap(), service.tagger, connector) { output += it })
        assertEquals(2, runBackfill(listOf("--apply"), emptyMap(), service.tagger, connector) { output += it })
    }

    private fun approve(publishRequestId: Long) =
        mockMvc.post("/api/v1/approvals/$publishRequestId/approve") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(reviewerId))
        }

    private fun insertPending(image: String): Long =
        queryForId(
            """
            INSERT INTO publish_request (app_id, requester_id, image_name, change_log, trivy_result)
            VALUES ($projectId, $requesterId, '$image', '공개 요청', '${SecurityScanTestData.PASS_JSON}') RETURNING publish_request_id
            """.trimIndent(),
        )

    private fun insertApproved(
        image: String,
        age: Duration,
    ): Long =
        queryForId(
            """
            INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, reviewer_id, closed_at)
            VALUES ($projectId, $requesterId, '$image', '지난 공개', 'APPROVED', $reviewerId, now() - interval '${age.toHours()} hours')
            RETURNING publish_request_id
            """.trimIndent(),
        )

    private fun status(publishRequestId: Long): String? =
        jdbcTemplate.queryForObject(
            "SELECT status::text FROM publish_request WHERE publish_request_id = ?",
            String::class.java,
            publishRequestId,
        )

    private fun insertMember(
        name: String,
        role: String,
    ): Long =
        queryForId(
            "INSERT INTO member (name, sso_subject, email, role) VALUES ('$name', 'sso-$name', '$name@example.com', '$role') RETURNING member_id",
        ).also { memberIds += it }

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    private fun image(digestFill: String) =
        "123456789012.dkr.ecr.us-east-2.amazonaws.com/apps/tag-check-$projectId@sha256:${digestFill.repeat(64)}"

    private data class Call(
        val publishRequestId: Long,
        val imageName: String,
        val apply: Boolean,
    )
}
