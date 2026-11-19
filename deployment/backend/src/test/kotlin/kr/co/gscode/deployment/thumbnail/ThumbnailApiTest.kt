package kr.co.gscode.deployment.thumbnail

import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.staticfile.FakeStaticFileStore
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PROJ-12~14 앱 썸네일 통합 테스트입니다. 이미지는 가짜 저장소([FakeThumbnailStore])에 둡니다.
 * 이전 이미지는 커밋한 뒤 지우므로 테스트 트랜잭션을 쓰지 않고, 끝나면 데이터를 지웁니다.
 */
@IntegrationTest
class ThumbnailApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val store: FakeThumbnailStore,
    @Autowired private val manifests: FakeDeployManifestStore,
    @Autowired private val staticFiles: FakeStaticFileStore,
    @Autowired private val gitLab: FakeGitLabClient,
) {
    private var ownerId = 0L
    private var otherId = 0L
    private var reviewerId = 0L
    private var adminId = 0L
    private var projectId = 0L

    @BeforeEach
    fun setUp() {
        store.reset()
        manifests.reset()
        staticFiles.reset()
        gitLab.reset()
        ownerId = insertMember("owner", "DEVELOPER")
        otherId = insertMember("other", "DEVELOPER")
        reviewerId = insertMember("reviewer", "REVIEWER")
        adminId = insertMember("admin", "ADMIN")
        val templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'templates/frontend') RETURNING template_id")
        projectId =
            queryForId(
                """
                INSERT INTO app (name, type, category, owner_id, template_id, domain, status)
                VALUES ('유류 재고', 'STATIC_WEBSITE', 'DASHBOARD', $ownerId, $templateId, 'oil-stock', 'OPERATING')
                RETURNING app_id
                """.trimIndent(),
            )
    }

    @AfterEach
    fun cleanUp() {
        jdbcTemplate.execute("TRUNCATE lifecycle_event")
        store.reset()
        manifests.reset()
        staticFiles.reset()
        gitLab.reset()
        listOf(
            "publish_request_access_member",
            "publish_request",
            "app",
            "template",
            "member",
        ).forEach { jdbcTemplate.update("DELETE FROM $it") }
    }

    @Test
    fun `담당 현업자가 올린 썸네일을 목록·상세 주소로 누구나 받는다`() {
        val url = uploadedUrl(ownerId, PNG)
        val key = thumbnailKey()!!
        assertTrue(key.matches(Regex("thumbnails/$projectId/manual-[0-9a-f-]{36}\\.png")))
        assertEquals("/api/v1/projects/$projectId/thumbnail?v=${key.substringAfterLast('/').substringBefore('.')}", url)
        assertContentEquals(PNG, store.objects[key])

        mockMvc
            .get("/api/v1/projects?status=OPERATING") { auth(otherId) }
            .andExpect { jsonPath("$.data[0].thumbnailUrl") { value(url) } }
        mockMvc
            .get("/api/v1/projects/$projectId") { auth(otherId) }
            .andExpect { jsonPath("$.data.thumbnailUrl") { value(url) } }
        val version = key.substringAfterLast('/').substringBefore('.')
        mockMvc.get(url) { auth(otherId) }.andExpect {
            status { isOk() }
            content { contentType("image/png") }
            content { bytes(PNG) }
            // 이미지는 저장소에서 읽는 대로 흘려 보내고 크기를 알려 줍니다(S15P31A406-602).
            header { longValue(HttpHeaders.CONTENT_LENGTH, PNG.size.toLong()) }
            // 공개 범위가 바뀌면 바로 숨기도록 쓸 때마다 다시 확인합니다(S15P31A406-424). 버전이 같으면 304입니다.
            header { string(HttpHeaders.CACHE_CONTROL, "no-cache, private") }
            header { string(HttpHeaders.ETAG, "\"$version\"") }
            header { string("X-Content-Type-Options", "nosniff") }
            header { string("Content-Security-Policy", "default-src 'none'; sandbox") }
        }
        mockMvc
            .get(url) {
                auth(otherId)
                header(HttpHeaders.IF_NONE_MATCH, "\"$version\"")
            }.andExpect {
                status { isNotModified() }
                content { bytes(ByteArray(0)) }
            }
        mockMvc.get("/api/v1/projects/$projectId/thumbnail") { auth(otherId) }.andExpect {
            status { isOk() }
            header { string(HttpHeaders.CACHE_CONTROL, "no-cache, private") }
        }
    }

    @Test
    fun `공개 범위 밖 사용자는 썸네일을 받지 못하고, 이미 받은 버전으로 다시 확인해도 404다`() {
        val url = uploadedUrl(ownerId, PNG)
        val version = thumbnailKey()!!.substringAfterLast('/').substringBefore('.')
        val requestId =
            queryForId(
                """
                INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, closed_at, access_company_wide)
                VALUES ($projectId, $ownerId, 'image', '변경', 'APPROVED', now(), false) RETURNING publish_request_id
                """.trimIndent(),
            )

        mockMvc
            .get(url) {
                auth(otherId)
                header(HttpHeaders.IF_NONE_MATCH, "\"$version\"")
            }.andExpect { error(404, "ERR-PROJ-01") }
        listOf(ownerId, reviewerId, adminId).forEach { member ->
            mockMvc.get(url) { auth(member) }.andExpect { status { isOk() } }
        }
        jdbcTemplate.update("INSERT INTO publish_request_access_member VALUES (?, ?)", requestId, otherId)
        mockMvc.get(url) { auth(otherId) }.andExpect { status { isOk() } }
    }

    @Test
    fun `다시 올리면 키가 바뀌고 이전 이미지를 지운다, 관리자도 올릴 수 있다`() {
        uploadedUrl(ownerId, PNG)
        val first = thumbnailKey()!!

        uploadedUrl(adminId, JPEG)
        val second = thumbnailKey()!!

        assertTrue(second.endsWith(".jpg"))
        assertEquals(setOf(second), store.objects.keys)
        assertTrue(first != second)
        mockMvc.get("/api/v1/projects/$projectId/thumbnail") { auth(otherId) }.andExpect {
            content { contentType("image/jpeg") }
        }
        uploadedUrl(ownerId, WEBP)
        assertTrue(thumbnailKey()!!.endsWith(".webp"))
    }

    @Test
    fun `담당 현업자·관리자가 아니면 올리거나 지울 수 없다`() {
        upload(otherId, PNG).andExpect { error(403, "ERR-COMMON-03") }
        upload(reviewerId, PNG).andExpect { error(403, "ERR-COMMON-03") }
        mockMvc.delete("/api/v1/projects/$projectId/thumbnail") { auth(otherId) }.andExpect { error(403, "ERR-COMMON-03") }
        assertTrue(store.objects.isEmpty())
    }

    @Test
    fun `이미지가 아니거나 2MB를 넘거나 파일이 없으면 거절한다`() {
        upload(ownerId, "<svg xmlns='http://www.w3.org/2000/svg'/>".toByteArray(), "image/png").andExpect { error(400, "ERR-PROJ-09") }
        upload(ownerId, PNG + ByteArray(ThumbnailService.MAX_BYTES)).andExpect { error(413, "ERR-PROJ-10") }
        mockMvc
            .multipart(HttpMethod.PUT, "/api/v1/projects/$projectId/thumbnail") {
                file(MockMultipartFile("other", "a.png", "image/png", PNG))
                auth(ownerId)
            }.andExpect {
                error(400, "ERR-COMMON-01")
                jsonPath("$.error.fields[0].field") { value("file") }
            }
        assertTrue(store.objects.isEmpty())
        assertNull(thumbnailKey())
    }

    @Test
    fun `저장소에 올리지 못하면 ERR-COMMON-07이고 이전 썸네일은 그대로다`() {
        uploadedUrl(ownerId, PNG)
        val before = thumbnailKey()

        store.failOnPut = true
        upload(ownerId, JPEG).andExpect { error(502, "ERR-COMMON-07") }

        assertEquals(before, thumbnailKey())
        assertEquals(setOf(before), store.objects.keys)
    }

    @Test
    fun `공개 전인 앱의 썸네일은 담당 현업자와 승인자·관리자만 본다`() {
        uploadedUrl(ownerId, PNG)
        jdbcTemplate.update("UPDATE app SET status = 'DEVELOPING' WHERE app_id = ?", projectId)

        mockMvc.get("/api/v1/projects/$projectId/thumbnail") { auth(otherId) }.andExpect { error(403, "ERR-COMMON-03") }
        listOf(ownerId, reviewerId, adminId).forEach { member ->
            mockMvc.get("/api/v1/projects/$projectId/thumbnail") { auth(member) }.andExpect { status { isOk() } }
        }
    }

    @Test
    fun `지우면 목록·상세 주소가 없어지고 이미지도 지운다, 없을 때 지워도 204다`() {
        uploadedUrl(ownerId, PNG)

        repeat(2) {
            mockMvc.delete("/api/v1/projects/$projectId/thumbnail") { auth(ownerId) }.andExpect { status { isNoContent() } }
        }

        assertNull(thumbnailKey())
        assertTrue(store.objects.isEmpty())
        mockMvc
            .get("/api/v1/projects/$projectId") { auth(ownerId) }
            .andExpect { jsonPath("$.data.thumbnailUrl") { doesNotExist() } }
        mockMvc.get("/api/v1/projects/$projectId/thumbnail") { auth(ownerId) }.andExpect { error(404, "ERR-PROJ-08") }
    }

    @Test
    fun `커밋 뒤 이전 이미지를 지우지 못해도 바꾼 결과는 그대로다`() {
        uploadedUrl(ownerId, PNG)
        val first = thumbnailKey()!!

        store.failOnDelete = true
        uploadedUrl(ownerId, JPEG)

        assertTrue(thumbnailKey()!!.endsWith(".jpg"))
        assertTrue(store.objects.containsKey(first))
    }

    @Test
    fun `프로젝트를 삭제하면 썸네일도 지운다`() {
        uploadedUrl(ownerId, PNG)

        mockMvc.delete("/api/v1/projects/$projectId") { auth(ownerId) }.andExpect { status { isNoContent() } }

        assertNull(thumbnailKey())
        assertTrue(store.objects.isEmpty())
        mockMvc.get("/api/v1/projects/$projectId/thumbnail") { auth(ownerId) }.andExpect { error(404, "ERR-PROJ-01") }
    }

    private fun upload(
        memberId: Long,
        bytes: ByteArray,
        contentType: String = "application/octet-stream",
    ): ResultActionsDsl =
        mockMvc.multipart(HttpMethod.PUT, "/api/v1/projects/$projectId/thumbnail") {
            file(MockMultipartFile("file", "thumbnail", contentType, bytes))
            auth(memberId)
        }

    private fun uploadedUrl(
        memberId: Long,
        bytes: ByteArray,
    ): String {
        var url = ""
        upload(memberId, bytes)
            .andExpect { status { isOk() } }
            .andDo { handle { url = Regex("\"thumbnailUrl\":\"([^\"]+)\"").find(it.response.contentAsString)!!.groupValues[1] } }
        return url
    }

    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.auth(memberId: Long) {
        header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
    }

    private fun org.springframework.test.web.servlet.MockMultipartHttpServletRequestDsl.auth(memberId: Long) {
        header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId))
    }

    private fun thumbnailKey(): String? =
        jdbcTemplate.queryForObject("SELECT thumbnail_key FROM app WHERE app_id = ?", String::class.java, projectId)

    private fun insertMember(
        name: String,
        role: String,
    ) = queryForId(
        """
        INSERT INTO member (name, sso_subject, email, role)
        VALUES ('$name', 'sso-$name', '$name@example.com', '$role') RETURNING member_id
        """.trimIndent(),
    )

    private fun queryForId(sql: String): Long = jdbcTemplate.queryForObject(sql, Long::class.java)!!

    private fun MockMvcResultMatchersDsl.error(
        httpStatus: Int,
        code: String,
    ) {
        status { isEqualTo(httpStatus) }
        jsonPath("$.error.code") { value(code) }
    }

    private companion object {
        val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)
        val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 4, 5)
        val WEBP = "RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.US_ASCII)
    }
}
