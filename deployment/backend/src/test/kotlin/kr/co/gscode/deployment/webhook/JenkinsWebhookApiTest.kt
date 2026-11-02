package kr.co.gscode.deployment.webhook

import jakarta.persistence.EntityManager
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.deploy.domain.DeploymentId
import org.hamcrest.Matchers.containsInAnyOrder
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional
import kotlin.test.assertEquals

/** HOOK-01 통합 테스트입니다. 플랫폼 JWT 없이 시크릿 토큰 헤더로 인증합니다(test 프로필: webhook-token test-webhook-token). */
@IntegrationTest
@Transactional
class JenkinsWebhookApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val entityManager: EntityManager,
) {
    private var ownerId = 0L
    private var projectId = 0L

    @BeforeEach
    fun setUp() {
        ownerId =
            queryForId(
                """
                INSERT INTO member (name, sso_subject, email) VALUES ('owner', 'sso-owner', 'owner@example.com')
                RETURNING member_id
                """.trimIndent(),
            )
        val templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, develop_image_name)
                VALUES ('유류 재고 대시보드', 'FE_ONLY', 'DASHBOARD', $ownerId, $templateId, 'oil-stock', 'dummy/oil-stock:11')
                RETURNING app_id
                """.trimIndent(),
            )
    }

    @Test
    fun `토큰이 맞으면 파이프라인 결과를 받고 204로 응답한다`() {
        send(VALID_TOKEN, completed("FAILURE")).andExpect {
            status { isNoContent() }
            content { string("") }
        }
    }

    @Test
    fun `성공한 빌드의 이미지를 앱의 개발 배포 이미지로 기록하고, 같은 알림이 다시 와도 결과가 같다`() {
        repeat(2) { send(VALID_TOKEN, completed("SUCCESS")).andExpect { status { isNoContent() } } }

        assertEquals("dummy/oil-stock:12", developImageName())
    }

    @Test
    fun `공개 심사 중에는 성공한 빌드라도 개발 배포 이미지를 바꾸지 않는다`() {
        jdbcTemplate.update(
            "INSERT INTO publish_request (app_id, requester_id, image_name, change_log) VALUES (?, ?, 'dummy/oil-stock:11', '심사 중')",
            projectId,
            ownerId,
        )

        send(VALID_TOKEN, completed("SUCCESS")).andExpect { status { isNoContent() } }

        assertEquals("dummy/oil-stock:11", developImageName())
    }

    @Test
    fun `중지 작업 도중에 끝난 빌드는 반영하지 않고 중지를 마친 뒤에 끝난 빌드는 반영한다`() {
        // 중지 전에 시작한 빌드가 중지 작업 도중에 끝난 경우
        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type) VALUES (?, 'STOP_STARTED')", projectId)
        send(VALID_TOKEN, completed("SUCCESS")).andExpect { status { isNoContent() } }
        assertEquals("dummy/oil-stock:11", developImageName())

        // 중지를 마친 뒤에 끝난 경우: 중지된 앱도 확인용 배포를 받으므로 반영합니다(S15P31A406-399).
        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type) VALUES (?, 'STOPPED')", projectId)
        jdbcTemplate.update("UPDATE app SET status = 'STOPPED' WHERE app_id = ?", projectId)
        entityManager.clear()
        send(VALID_TOKEN, completed("SUCCESS")).andExpect { status { isNoContent() } }
        assertEquals("dummy/oil-stock:12", developImageName())
    }

    @Test
    fun `실패한 빌드나 이미지가 없는 알림은 개발 배포 이미지를 바꾸지 않는다`() {
        send(VALID_TOKEN, completed("FAILURE")).andExpect { status { isNoContent() } }
        send(VALID_TOKEN, completed("SUCCESS", imageName = null)).andExpect { status { isNoContent() } }

        assertEquals("dummy/oil-stock:11", developImageName())
    }

    @Test
    fun `배포 플랫폼이 실행하지 않은 빌드나 다른 앱의 배포 ID는 받기만 하고 반영하지 않는다`() {
        send(VALID_TOKEN, completed("SUCCESS", requestId = "local-1")).andExpect { status { isNoContent() } }
        send(VALID_TOKEN, completed("SUCCESS", requestId = DeploymentId.create(projectId + 1).value)).andExpect {
            status { isNoContent() }
        }
        assertEquals("dummy/oil-stock:11", developImageName())

        jdbcTemplate.update("DELETE FROM app WHERE app_id = ?", projectId)
        send(VALID_TOKEN, completed("SUCCESS")).andExpect { status { isNoContent() } }
    }

    @Test
    fun `토큰이 없거나 다르면 ERR-HOOK-01이다`() {
        send(null, completed("FAILURE")).andExpect { error(401, "ERR-HOOK-01") }
        send("wrong-token", completed("FAILURE")).andExpect { error(401, "ERR-HOOK-01") }
    }

    @Test
    fun `인증하지 않은 요청에는 본문 검증 결과를 알려 주지 않는다`() {
        send("wrong-token", "{}").andExpect { error(401, "ERR-HOOK-01") }
    }

    @Test
    fun `필수 값이 빠지면 빠진 필드를 알려 준다`() {
        send(VALID_TOKEN, """{"projectId": 3, "result": "SUCCESS"}""").andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[*].field") { value(containsInAnyOrder("requestId", "buildNumber")) }
        }
    }

    @Test
    fun `모르는 빌드 결과는 ERR-COMMON-01이다`() {
        send(VALID_TOKEN, completed("BROKEN")).andExpect { error(400, "ERR-COMMON-01") }
    }

    @Test
    fun `GET 요청은 웹훅 주소라도 ERR-COMMON-04다`() {
        mockMvc.get("/api/v1/webhooks/jenkins").andExpect { error(404, "ERR-COMMON-04") }
    }

    private fun send(
        token: String?,
        body: String,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/webhooks/jenkins") {
            token?.let { header(WebhookTokenInterceptor.TOKEN_HEADER, it) }
            contentType = MediaType.APPLICATION_JSON
            content = body
        }

    private fun MockMvcResultMatchersDsl.error(
        httpStatus: Int,
        code: String,
    ) {
        status { isEqualTo(httpStatus) }
        jsonPath("$.error.code") { value(code) }
    }

    /** 파이프라인(gscode-pipeline.Jenkinsfile)이 보내는 본문(pipeline-result.json)과 같은 모양입니다. 플랫폼이 읽지 않는 필드도 담습니다. */
    private fun completed(
        result: String,
        requestId: String = DeploymentId.create(projectId).value,
        imageName: String? = "dummy/oil-stock:12",
    ): String =
        """
        {
          "requestId": "$requestId", "projectId": $projectId, "requesterId": 1, "result": "$result",
          "buildNumber": 12, "buildUrl": "https://jenkins.example.com/job/apps/job/oil-stock-$projectId/12/", "durationMs": 8123,
          "gitRef": "main", "commitSha": null, "imageName": ${imageName?.let { "\"$it\"" }},
          "stages": [{"name": "Verify", "status": "SUCCESS", "durationMs": 1000}, {"name": "Build", "status": "NEW_STATUS", "durationMs": null}]
        }
        """.trimIndent()

    /** 요청이 테스트 트랜잭션 안에서 바꾼 값을 DB에 쓴 뒤 읽습니다. */
    private fun developImageName(): String? {
        entityManager.flush()
        return jdbcTemplate.queryForObject("SELECT develop_image_name FROM app WHERE app_id = ?", String::class.java, projectId)
    }

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    private companion object {
        const val VALID_TOKEN = "test-webhook-token"
    }
}
