package kr.co.gscode.deployment.thumbnail

import kr.co.gscode.common.auth.ThumbnailCaptureClaims
import kr.co.gscode.common.auth.ThumbnailCaptureJwt
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.argocd.ArgoApplication
import kr.co.gscode.deployment.argocd.FakeArgoCdClient
import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.jenkins.FakeJenkinsClient
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.webhook.WebhookTokenInterceptor
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.post
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 썸네일 자동 촬영(S15P31A406-261 2단계) 통합 테스트입니다. 웹훅(HOOK-01) → Argo CD 반영 확인 → Jenkins 촬영 Job 실행 → 결과 수신(HOOK-03)을 봅니다.
 * 반영 확인은 백그라운드 대신 [ThumbnailCaptureService.process]를 직접 불러 확인합니다(test 프로필의 확인 간격은 1시간).
 */
@IntegrationTest
class ThumbnailCaptureFlowTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val manifests: FakeDeployManifestStore,
    @Autowired private val argoCd: FakeArgoCdClient,
    @Autowired private val jenkins: FakeJenkinsClient,
    @Autowired private val thumbnails: FakeThumbnailStore,
    @Autowired private val captures: ThumbnailCaptureService,
    @Autowired private val properties: ThumbnailCaptureProperties,
) {
    private var ownerId = 0L
    private var projectId = 0L
    private var id = DeploymentId.create(1)
    private val later: Instant
        get() = Instant.now().plusSeconds(600)

    @BeforeEach
    fun setUp() {
        manifests.reset()
        argoCd.reset()
        jenkins.reset()
        thumbnails.reset()
        manifests.enabled = true
        manifests.now = OffsetDateTime.now()
        argoCd.enabled = true
        ownerId =
            queryForId(
                "INSERT INTO member (name, sso_subject, employee_no, email) VALUES ('owner', 'sso-o', 'EMP-o', 'o@example.com') RETURNING member_id",
            )
        val templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain)
                VALUES ('유류 재고', 'STATIC_WEBSITE', 'DASHBOARD', $ownerId, $templateId, 'oil-stock') RETURNING app_id
                """.trimIndent(),
            )
        id = DeploymentId.create(projectId)
    }

    @AfterEach
    fun cleanUp() {
        manifests.reset()
        argoCd.reset()
        jenkins.reset()
        thumbnails.reset()
        listOf("publish_request", "app", "template", "member").forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `Argo CD가 반영할 때까지 기다렸다가 확인용 주소와 그 호스트 전용 촬영 토큰으로 촬영 Job을 실행한다`() {
        webhook(image("a")).andExpect { status { isNoContent() } }

        assertEquals(CaptureOutcome.WAITING, captures.process(projectId, id, image("a"), later))
        assertTrue(jenkins.captures.isEmpty())

        reflect()
        assertEquals(CaptureOutcome.TRIGGERED, captures.process(projectId, id, image("a"), later))

        val (job, trigger) = jenkins.captures.single()
        assertEquals("gscode-thumbnail", job)
        assertEquals(projectId, trigger.projectId)
        assertEquals(id.value, trigger.requestId)
        assertEquals("https://oil-stock.dev.gscode.co.kr/", trigger.targetUrl)
        assertEquals(
            ThumbnailCaptureClaims(projectId, "oil-stock.dev.gscode.co.kr"),
            ThumbnailCaptureJwt.verify(properties.key, trigger.captureToken),
        )
        assertTrue(!trigger.toString().contains(trigger.captureToken))
    }

    @Test
    fun `직접 올린 썸네일이 있거나 더 새 배포가 있거나 시간이 지나면 찍지 않는다`() {
        webhook(image("a")).andExpect { status { isNoContent() } }
        reflect()

        jdbcTemplate.update("UPDATE app SET thumbnail_key = ? WHERE app_id = ?", manualKey(), projectId)
        assertEquals(CaptureOutcome.SKIPPED, captures.process(projectId, id, image("a"), later))

        jdbcTemplate.update("UPDATE app SET thumbnail_key = NULL WHERE app_id = ?", projectId)
        assertEquals(CaptureOutcome.SKIPPED, captures.process(projectId, id, image("b"), later))

        argoCd.reset()
        argoCd.enabled = true
        assertEquals(CaptureOutcome.SKIPPED, captures.process(projectId, id, image("a"), Instant.now().minusSeconds(1)))
        assertTrue(jenkins.captures.isEmpty())
    }

    @Test
    fun `Jenkins를 부르지 못하면 시간 안에서 다시 시도한다`() {
        webhook(image("a")).andExpect { status { isNoContent() } }
        reflect()
        jenkins.failOnCapture = true

        assertEquals(CaptureOutcome.WAITING, captures.process(projectId, id, image("a"), later))

        jenkins.failOnCapture = false
        assertEquals(CaptureOutcome.TRIGGERED, captures.process(projectId, id, image("a"), later))
    }

    @Test
    fun `HOOK-03으로 받은 촬영 결과를 자동 썸네일로 등록하고 이전 자동 썸네일을 바꾼다`() {
        captured(JPEG).andExpect { status { isNoContent() } }
        val first = thumbnailKey()!!
        assertTrue(first.matches(Regex("thumbnails/$projectId/auto-[0-9a-f-]{36}\\.jpg")))

        captured(JPEG).andExpect { status { isNoContent() } }
        assertEquals(setOf(thumbnailKey()), thumbnails.objects.keys)
        assertTrue(first != thumbnailKey())
    }

    @Test
    fun `직접 올린 썸네일은 촬영 결과로 덮어쓰지 않는다`() {
        jdbcTemplate.update("UPDATE app SET thumbnail_key = ? WHERE app_id = ?", manualKey(), projectId)

        captured(JPEG).andExpect { status { isNoContent() } }

        assertEquals(manualKey(), thumbnailKey())
        assertTrue(thumbnails.objects.isEmpty())
    }

    @Test
    fun `웹훅 토큰이 없거나 다른 앱의 배포 ID거나 이미지가 아니면 반영하지 않는다`() {
        captured(JPEG, token = "wrong").andExpect {
            status { isUnauthorized() }
            jsonPath("$.error.code") { value("ERR-HOOK-01") }
        }
        captured(JPEG, requestId = DeploymentId.create(projectId + 1).value).andExpect { status { isNoContent() } }
        assertNull(thumbnailKey())

        captured("<svg/>".toByteArray()).andExpect {
            status { isBadRequest() }
            jsonPath("$.error.code") { value("ERR-PROJ-09") }
        }
        assertNull(thumbnailKey())
    }

    private fun reflect() {
        val head = checkNotNull(manifests.head)
        argoCd.applications["oil-stock-$projectId-routing"] = ArgoApplication("Synced", head, "Healthy")
        argoCd.applications[releaseApplication()] = ArgoApplication("Synced", head, "Healthy")
    }

    /** release Application 이름입니다. ApplicationSet과 같은 규칙(AppDirectory.releaseApplication)입니다. */
    private fun releaseApplication(): String {
        val digest =
            java.security.MessageDigest
                .getInstance("SHA-256")
                .digest(id.value.toByteArray())
        return "oil-stock-$projectId-r${digest.joinToString("") { "%02x".format(it) }.take(10)}"
    }

    private fun webhook(imageName: String): ResultActionsDsl =
        mockMvc.post("/api/v1/webhooks/jenkins") {
            header(WebhookTokenInterceptor.TOKEN_HEADER, "test-webhook-token")
            contentType = MediaType.APPLICATION_JSON
            content =
                """{"requestId": "${id.value}", "projectId": $projectId, "result": "SUCCESS", "buildNumber": 1, "imageName": "$imageName"}"""
        }

    private fun captured(
        bytes: ByteArray,
        token: String = "test-webhook-token",
        requestId: String = id.value,
    ): ResultActionsDsl =
        mockMvc.multipart(HttpMethod.PUT, "/api/v1/webhooks/thumbnails") {
            file(MockMultipartFile("file", "thumbnail.jpg", "image/jpeg", bytes))
            param("projectId", projectId.toString())
            param("requestId", requestId)
            header(WebhookTokenInterceptor.TOKEN_HEADER, token)
        }

    private fun manualKey() = "thumbnails/$projectId/manual-00000000-0000-0000-0000-000000000000.png"

    private fun image(digestFill: String) = "registry.example.com/apps/oil-stock-$projectId@sha256:${digestFill.repeat(64)}"

    private fun thumbnailKey(): String? =
        jdbcTemplate.queryForObject("SELECT thumbnail_key FROM app WHERE app_id = ?", String::class.java, projectId)

    private fun queryForId(sql: String): Long = jdbcTemplate.queryForObject(sql, Long::class.java)!!

    private companion object {
        val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)
    }
}
