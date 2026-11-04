package kr.co.gscode.deployment.inquiry

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockMultipartFile
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.multipart
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.json.JsonMapper

/** INQ-08~10 문의 첨부 통합 테스트입니다. 파일은 가짜 저장소([FakeInquiryAttachmentStore])에 두고, 테스트마다 트랜잭션을 되돌립니다. */
@IntegrationTest
@Transactional
class InquiryAttachmentApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val jsonMapper: JsonMapper,
    @Autowired private val store: FakeInquiryAttachmentStore,
) {
    private var meId = 0L
    private var otherId = 0L
    private var adminId = 0L

    @BeforeEach
    fun setUp() {
        store.reset()
        meId = insertMember("me")
        otherId = insertMember("other")
        adminId = insertMember("admin", "ADMIN")
    }

    @Test
    fun `글에 올린 파일은 서버가 형식을 정하고, 문의를 볼 수 있는 사람이 내려받는다`() {
        val id = createInquiry()

        upload(id, file("../../화면/shot.png", PNG, contentType = "application/octet-stream")).andExpect {
            status { isCreated() }
            jsonPath("$.data.fileName") { value("shot.png") }
            jsonPath("$.data.contentType") { value("image/png") }
            jsonPath("$.data.sizeBytes") { value(PNG.size) }
        }
        upload(id, file("오류.txt", "환경 변수 목록을 읽지 못했습니다".toByteArray())).andExpect {
            jsonPath("$.data.contentType") { value("text/plain") }
        }
        upload(id, file("보고서.PDF", "%PDF-1.7 내용".toByteArray())).andExpect {
            jsonPath("$.data.contentType") { value("application/pdf") }
        }
        assertEquals(3, store.objects.size)
        assertEquals(true, store.objects.keys.all { it.startsWith("inquiries/$id/") })

        detail(id, otherId).andExpect {
            jsonPath("$.data.attachments.length()") { value(3) }
            jsonPath("$.data.attachments[0].fileName") { value("shot.png") }
        }
        val attachmentId = attachmentId(id, 0)
        val response =
            mockMvc
                .get("/api/v1/inquiries/$id/attachments/$attachmentId") { auth(otherId) }
                .andExpect {
                    status { isOk() }
                    content { contentType("image/png") }
                    header { string(HttpHeaders.CONTENT_DISPOSITION, containsString("attachment")) }
                    header { string("X-Content-Type-Options", "nosniff") }
                }.andReturn()
                .response
        assertArrayEquals(PNG, response.contentAsByteArray)
    }

    @Test
    fun `허용하지 않는 형식 · 확장자와 내용이 다른 파일 · 빈 파일은 거절한다`() {
        val id = createInquiry()

        upload(id, file("shot.png", "%PDF-1.7".toByteArray())).andExpect {
            status { isUnsupportedMediaType() }
            jsonPath("$.error.code") { value("ERR-INQ-07") }
        }
        upload(id, file("setup.exe", PNG)).andExpect { jsonPath("$.error.code") { value("ERR-INQ-07") } }
        upload(id, file("noext", PNG)).andExpect { jsonPath("$.error.code") { value("ERR-INQ-07") } }
        upload(id, file("dump.txt", byteArrayOf(0x41, 0x00, 0x42))).andExpect { jsonPath("$.error.code") { value("ERR-INQ-07") } }
        upload(id, file("empty.png", ByteArray(0))).andExpect {
            status { isBadRequest() }
            jsonPath("$.error.code") { value("ERR-COMMON-01") }
        }
        assertEquals(0, store.objects.size)
    }

    @Test
    fun `글 · 답마다 빼지 않은 첨부 합계가 100MB를 넘으면 거절한다`() {
        val id = createInquiry()
        jdbcTemplate.update(
            "INSERT INTO inquiry_attachment (inquiry_id, uploader_id, file_name, content_type, size_bytes, storage_key) " +
                "VALUES (?, ?, 'big.pdf', 'application/pdf', ?, 'inquiries/seed/big')",
            id,
            meId,
            100L * 1024 * 1024 - PNG.size + 1,
        )

        upload(id, file("shot.png", PNG)).andExpect {
            status { isEqualTo(413) }
            jsonPath("$.error.code") { value("ERR-INQ-06") }
        }
        reply(id, "확인했습니다.")
        upload(id, file("shot.png", PNG), replyId = lastReplyId(id)).andExpect { status { isCreated() } }

        jdbcTemplate.update("UPDATE inquiry_attachment SET removed_at = now() WHERE storage_key = 'inquiries/seed/big'")
        upload(id, file("shot.png", PNG)).andExpect { status { isCreated() } }
    }

    @Test
    fun `글은 작성자, 답은 그 답을 쓴 사람만 첨부를 올리고 변경 기록에는 붙이지 않는다`() {
        val id = createInquiry()
        upload(id, file("shot.png", PNG), memberId = otherId).andExpect { status { isForbidden() } }
        upload(id, file("shot.png", PNG), memberId = adminId, roles = ADMIN).andExpect { status { isForbidden() } }

        process(id, """{"status":"NEED_INFO","reply":"화면을 보여 주세요."}""")
        val adminReply = replyIdAt(id, 0)
        val statusRecord = replyIdAt(id, 1)
        upload(id, file("answer.png", PNG), replyId = adminReply, memberId = adminId, roles = ADMIN).andExpect { status { isCreated() } }
        upload(id, file("answer.png", PNG), replyId = adminReply).andExpect { status { isForbidden() } }
        upload(id, file("answer.png", PNG), replyId = statusRecord, memberId = adminId, roles = ADMIN).andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-INQ-08") }
        }
        upload(id, file("answer.png", PNG), replyId = 999_999).andExpect { jsonPath("$.error.code") { value("ERR-INQ-08") } }

        detail(id, meId).andExpect {
            jsonPath("$.data.attachments") { isEmpty() }
            jsonPath("$.data.replies[0].attachments[0].fileName") { value("answer.png") }
            jsonPath("$.data.replies[1].attachments") { isEmpty() }
        }
    }

    @Test
    fun `올린 사람만 종료 전에 첨부를 빼고, 뺀 첨부는 응답 · 내려받기에서 빠진다`() {
        val id = createInquiry()
        upload(id, file("shot.png", PNG))
        val attachmentId = attachmentId(id, 0)

        remove(id, attachmentId, memberId = otherId).andExpect { status { isForbidden() } }
        remove(id, attachmentId).andExpect { status { isNoContent() } }
        detail(id, meId).andExpect { jsonPath("$.data.attachments") { isEmpty() } }
        mockMvc.get("/api/v1/inquiries/$id/attachments/$attachmentId") { auth(meId) }.andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-INQ-08") }
        }
        remove(id, attachmentId).andExpect { jsonPath("$.error.code") { value("ERR-INQ-08") } }
        assertEquals(1, store.objects.size)

        upload(id, file("shot.png", PNG))
        mockMvc.post("/api/v1/inquiries/$id/close") { auth(meId) }
        upload(id, file("shot.png", PNG)).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-INQ-02") }
        }
        remove(id, attachmentId(id, 0)).andExpect { jsonPath("$.error.code") { value("ERR-INQ-02") } }
    }

    @Test
    fun `남이 쓴 보안 사고 문의의 첨부는 받을 수 없고, 다른 문의 번호로도 받을 수 없다`() {
        val restricted = createInquiry(type = "SECURITY_INCIDENT", memberId = otherId)
        upload(restricted, file("leak.png", PNG), memberId = otherId)
        val attachmentId = attachmentId(restricted, 0, memberId = otherId)

        mockMvc.get("/api/v1/inquiries/$restricted/attachments/$attachmentId") { auth(meId) }.andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-INQ-01") }
        }
        mockMvc.get("/api/v1/inquiries/$restricted/attachments/$attachmentId") { auth(adminId, ADMIN) }.andExpect { status { isOk() } }

        val mine = createInquiry()
        mockMvc.get("/api/v1/inquiries/$mine/attachments/$attachmentId") { auth(meId) }.andExpect {
            jsonPath("$.error.code") { value("ERR-INQ-08") }
        }
    }

    @Test
    fun `글을 고쳐도 첨부는 그대로 남는다`() {
        val id = createInquiry()
        upload(id, file("shot.png", PNG))

        mockMvc
            .patch("/api/v1/inquiries/$id") {
                auth(meId)
                contentType = MediaType.APPLICATION_JSON
                content = body(title = "고친 제목")
            }.andExpect { jsonPath("$.data.attachments[0].fileName") { value("shot.png") } }
    }

    private fun createInquiry(
        type: String = "DEV_DEPLOY",
        memberId: Long = meId,
    ): Long {
        val result =
            mockMvc.post("/api/v1/inquiries") {
                auth(memberId)
                contentType = MediaType.APPLICATION_JSON
                content = body(type = type)
            }
        return jsonMapper
            .readTree(result.andReturn().response.contentAsString)
            .path("data")
            .path("inquiryId")
            .asLong()
    }

    private fun body(
        title: String = "확인용 배포가 반복 실패",
        type: String = "DEV_DEPLOY",
    ): String = jsonMapper.writeValueAsString(mapOf("inquiryType" to type, "title" to title, "content" to "하려던 작업: 다시 배포"))

    private fun file(
        name: String,
        bytes: ByteArray,
        contentType: String = "application/octet-stream",
    ) = MockMultipartFile("file", name, contentType, bytes)

    private fun upload(
        id: Long,
        file: MockMultipartFile,
        replyId: Long? = null,
        memberId: Long = meId,
        roles: Set<PlatformRole> = DEVELOPER,
    ): ResultActionsDsl =
        mockMvc.multipart("/api/v1/inquiries/$id/attachments") {
            file(file)
            replyId?.let { param("replyId", it.toString()) }
            auth(memberId, roles)
        }

    private fun remove(
        id: Long,
        attachmentId: Long,
        memberId: Long = meId,
    ): ResultActionsDsl = mockMvc.delete("/api/v1/inquiries/$id/attachments/$attachmentId") { auth(memberId) }

    private fun detail(
        id: Long,
        memberId: Long,
    ): ResultActionsDsl = mockMvc.get("/api/v1/inquiries/$id") { auth(memberId) }

    private fun reply(
        id: Long,
        text: String,
    ) {
        mockMvc.post("/api/v1/inquiries/$id/replies") {
            auth(meId)
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(mapOf("content" to text))
        }
    }

    private fun process(
        id: Long,
        json: String,
    ) {
        mockMvc.patch("/api/v1/admin/inquiries/$id") {
            auth(adminId, ADMIN)
            contentType = MediaType.APPLICATION_JSON
            content = json
        }
    }

    private fun detailTree(
        id: Long,
        memberId: Long = meId,
    ) = jsonMapper.readTree(detail(id, memberId).andReturn().response.contentAsString).path("data")

    private fun attachmentId(
        id: Long,
        index: Int,
        memberId: Long = meId,
    ): Long =
        detailTree(id, memberId)
            .path("attachments")
            .path(index)
            .path("attachmentId")
            .asLong()

    private fun replyIdAt(
        id: Long,
        index: Int,
    ): Long =
        detailTree(id)
            .path("replies")
            .path(index)
            .path("replyId")
            .asLong()

    private fun lastReplyId(id: Long): Long =
        checkNotNull(
            jdbcTemplate.queryForObject("SELECT max(inquiry_reply_id) FROM inquiry_reply WHERE inquiry_id = ?", Long::class.java, id),
        )

    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.auth(
        memberId: Long,
        roles: Set<PlatformRole> = DEVELOPER,
    ) {
        header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, roles))
    }

    private fun org.springframework.test.web.servlet.MockMultipartHttpServletRequestDsl.auth(
        memberId: Long,
        roles: Set<PlatformRole>,
    ) {
        header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, roles))
    }

    private fun insertMember(
        name: String,
        role: String = "DEVELOPER",
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                "INSERT INTO member (name, sso_subject, email, role) VALUES (?, ?, ?, ?::member_role) RETURNING member_id",
                Long::class.java,
                name,
                "sso-$name",
                "$name@example.com",
                role,
            ),
        )

    private companion object {
        val DEVELOPER = setOf(PlatformRole.DEVELOPER)
        val ADMIN = setOf(PlatformRole.ADMIN)
        val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1)
    }
}
