package kr.co.gscode.deployment.inquiry

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.common.notification.NotificationSentEvent
import kr.co.gscode.common.notification.OutlookWorkflowChannel
import kr.co.gscode.common.notification.TeamsWorkflowChannel
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.mcp.McpToolExecutor
import org.hamcrest.Matchers.contains
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.endsWith
import org.hamcrest.Matchers.nullValue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.event.ApplicationEvents
import org.springframework.test.context.event.RecordApplicationEvents
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.json.JsonMapper

/** INQ-01~07 배포 포털 문의 게시판 통합 테스트입니다. 테스트마다 트랜잭션을 되돌려 DB를 비웁니다. */
@IntegrationTest
@Transactional
@RecordApplicationEvents
class InquiryApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val jsonMapper: JsonMapper,
) {
    private var meId = 0L
    private var otherId = 0L
    private var adminId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        meId = insertMember("me")
        otherId = insertMember("other")
        adminId = insertMember("admin", "ADMIN")
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('frontend', 'test/frontend') RETURNING template_id")
    }

    @Test
    fun `접수하면 201과 문의 번호 · 상세 주소를 주고, 포털과 MCP 접수 경로를 남긴다`() {
        val app = insertApp("유류 재고", "oil-stock", meId)

        create(body(title = "  확인용 배포가 반복 실패  ", projectId = app, errorMessage = "환경 변수 목록을 읽지 못했습니다"))
            .andExpect {
                status { isCreated() }
                header { string(HttpHeaders.LOCATION, containsString("/api/v1/inquiries/")) }
                jsonPath("$.data.title") { value("확인용 배포가 반복 실패") }
                jsonPath("$.data.category") { value("PLATFORM") }
                jsonPath("$.data.inquiryType") { value("DEV_DEPLOY") }
                jsonPath("$.data.status") { value("RECEIVED") }
                jsonPath("$.data.source") { value("PORTAL") }
                jsonPath("$.data.project.name") { value("유류 재고") }
                jsonPath("$.data.author.memberId") { value(meId) }
                jsonPath("$.data.portalUrl") { value(endsWith("/inquiries/${lastInquiryId()}")) }
                jsonPath("$.data.duplicated") { value(false) }
                jsonPath("$.data.replies") { isEmpty() }
            }
        create(body(title = "다른 문의"), client = McpToolExecutor.CLIENT_MCP).andExpect { jsonPath("$.data.source") { value("MCP") } }
    }

    @Test
    fun `종료 전 같은 문의는 새로 만들지 않고 기존 문의를 200으로 돌려주며, 종료 뒤에는 다시 접수할 수 있다`() {
        val first = idOf(create(body()))

        create(body(content = "내용은 달라도")).andExpect {
            status { isOk() }
            jsonPath("$.data.inquiryId") { value(first) }
            jsonPath("$.data.duplicated") { value(true) }
        }
        create(body(type = "OTHER")).andExpect { status { isCreated() } }
        create(body(), memberId = otherId).andExpect { status { isCreated() } }
        assertEquals(3L, count("SELECT count(*) FROM inquiry"))

        close(first).andExpect { status { isOk() } }
        create(body()).andExpect { status { isCreated() } }
    }

    @Test
    fun `관련 앱은 내가 만든 앱만 고르고, 관리자는 모든 앱을 고른다`() {
        val mine = insertApp("유류 재고", "oil-stock", meId)
        val theirs = insertApp("출장 신청", "trip-form", otherId)
        val disposed = insertApp("옛 앱", "old-app", meId, "DISPOSED")

        create(body(projectId = mine)).andExpect { status { isCreated() } }
        create(body(projectId = theirs)).andExpect {
            status { isForbidden() }
            jsonPath("$.error.code") { value("ERR-INQ-04") }
        }
        create(body(projectId = disposed)).andExpect { jsonPath("$.error.code") { value("ERR-PROJ-01") } }
        create(body(projectId = 999_999)).andExpect { jsonPath("$.error.code") { value("ERR-PROJ-01") } }
        create(body(projectId = theirs), memberId = adminId, roles = ADMIN).andExpect { status { isCreated() } }
    }

    @Test
    fun `필수 값 · 글자 수 · 한 줄 오류 메시지를 확인한다`() {
        create("""{"inquiryType":"OTHER","content":"내용"}""").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("title") }
        }
        create(body(title = "가".repeat(101))).andExpect { status { isBadRequest() } }
        create(body(errorMessage = "첫 줄\n둘째 줄")).andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("errorMessage") }
        }
        create(body(type = "UNKNOWN")).andExpect { status { isBadRequest() } }
        mockMvc
            .post("/api/v1/inquiries") {
                contentType = MediaType.APPLICATION_JSON
                content = body()
            }.andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `로그인한 사용자는 모두 문의를 보고, 보안 사고 문의는 작성자와 관리자만 본다`() {
        val open = idOf(create(body(title = "공개 문의")))
        val secret = idOf(create(body(title = "다른 팀 데이터가 보임", type = "SECURITY_INCIDENT")))

        list("", otherId).andExpect {
            jsonPath("$.totalCount") { value(1) }
            jsonPath("$.data[*].title") { value(contains("공개 문의")) }
        }
        detail(open, otherId).andExpect { status { isOk() } }
        detail(secret, otherId).andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-INQ-01") }
        }
        detail(secret, meId).andExpect { status { isOk() } }
        detail(secret, adminId, ADMIN).andExpect { status { isOk() } }
        list("", adminId, ADMIN).andExpect { jsonPath("$.totalCount") { value(2) } }
        detail(999_999, meId).andExpect { status { isNotFound() } }
    }

    @Test
    fun `목록은 최근 변경순이고 내 문의 · 상태 · 카테고리 · 유형 · 검색어로 거른다`() {
        val older = idOf(create(body(title = "데이터 연결 실패", type = "DATA_CONNECTION")))
        val newer = idOf(create(body(title = "공개 심사가 멈춤", type = "PUBLISH_REVIEW"), memberId = otherId))
        reply(older, "추가로 확인한 내용입니다.")

        list("").andExpect { jsonPath("$.data[*].inquiryId") { value(contains(older.toInt(), newer.toInt())) } }
        list("?mine=true").andExpect { jsonPath("$.data[*].inquiryId") { value(contains(older.toInt())) } }
        list("?category=DATA").andExpect { jsonPath("$.data[*].inquiryId") { value(contains(older.toInt())) } }
        list("?inquiryType=PUBLISH_REVIEW").andExpect { jsonPath("$.data[*].inquiryId") { value(contains(newer.toInt())) } }
        list("?category=DATA&inquiryType=PUBLISH_REVIEW").andExpect { jsonPath("$.totalCount") { value(0) } }
        list("?status=RECEIVED").andExpect { jsonPath("$.totalCount") { value(2) } }
        search("심사").andExpect { jsonPath("$.data[*].inquiryId") { value(contains(newer.toInt())) } }
        search("OTHER").andExpect { jsonPath("$.data[*].inquiryId") { value(contains(newer.toInt())) } }
        list("?size=1&page=2").andExpect {
            jsonPath("$.page") { value(2) }
            jsonPath("$.totalCount") { value(2) }
            jsonPath("$.data[0].replyCount") { value(0) }
        }
        list("?size=101").andExpect { status { isBadRequest() } }
    }

    @Test
    fun `답은 작성자와 관리자만 달고, 관리자가 답하면 접수 문의가 처리 중이 된다`() {
        val id = idOf(create(body()))

        reply(id, "남의 문의에 답", otherId).andExpect { status { isForbidden() } }
        reply(id, "관리자 답입니다", adminId, ADMIN).andExpect {
            status { isCreated() }
            jsonPath("$.data.status") { value("IN_PROGRESS") }
            jsonPath("$.data.replyCount") { value(1) }
            jsonPath("$.data.replies[0].author.admin") { value(true) }
            jsonPath("$.data.replies[0].system") { value(false) }
        }
        reply(id, "작성자 답입니다").andExpect {
            status { isCreated() }
            jsonPath("$.data.status") { value("IN_PROGRESS") }
            jsonPath("$.data.replies[1].author.admin") { value(false) }
        }
        reply(id, " ").andExpect { status { isBadRequest() } }
    }

    @Test
    fun `작성자만 닫고 종료된 문의는 답 · 닫기 · 처리를 막는다`() {
        val id = idOf(create(body()))

        close(id, otherId).andExpect { status { isForbidden() } }
        close(id, adminId, ADMIN).andExpect { status { isForbidden() } }
        close(id).andExpect {
            status { isOk() }
            jsonPath("$.data.status") { value("CLOSED") }
            jsonPath("$.data.closedAt") { exists() }
        }
        close(id).andExpect { jsonPath("$.error.code") { value("ERR-INQ-02") } }
        reply(id, "닫은 뒤 답").andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-INQ-02") }
        }
        process(id, """{"status":"IN_PROGRESS"}""").andExpect { jsonPath("$.error.code") { value("ERR-INQ-02") } }
    }

    @Test
    fun `관리자는 답 · 문의 유형 · 상태를 한 번에 바꾸고, 바꾼 기록을 남긴다`() {
        val id = idOf(create(body()))

        process(id, """{"status":"NEED_INFO"}""").andExpect {
            status { isBadRequest() }
            jsonPath("$.error.code") { value("ERR-INQ-03") }
        }
        process(id, """{"status":"RECEIVED"}""").andExpect { status { isBadRequest() } }
        process(id, "{}").andExpect { status { isBadRequest() } }
        process(id, """{"status":"NEED_INFO","inquiryType":"APP_RUNTIME","reply":"배포 시각을 알려 주세요."}""").andExpect {
            status { isOk() }
            jsonPath("$.data.status") { value("NEED_INFO") }
            jsonPath("$.data.inquiryType") { value("APP_RUNTIME") }
            jsonPath("$.data.replyCount") { value(1) }
            jsonPath("$.data.replies[*].system") { value(contains(false, true, true)) }
            jsonPath("$.data.replies[1].content") { value("문의 유형을 확인용 배포에서 앱 실행 · 운영(으)로 바꿨습니다.") }
            jsonPath("$.data.replies[2].content") { value("상태를 추가 정보 요청(으)로 바꿨습니다.") }
        }
        reply(id, "오후 3시에 배포했습니다.").andExpect { jsonPath("$.data.status") { value("IN_PROGRESS") } }
        process(id, """{"status":"ANSWERED","reply":"권한을 고쳤습니다."}""").andExpect { jsonPath("$.data.status") { value("ANSWERED") } }
        process(id, """{"status":"CLOSED"}""").andExpect {
            jsonPath("$.data.status") { value("CLOSED") }
            jsonPath("$.data.closedAt") { exists() }
        }
        process(999_999, """{"status":"IN_PROGRESS"}""").andExpect { status { isNotFound() } }
        process(id, """{"status":"IN_PROGRESS"}""", memberId = meId, roles = DEVELOPER).andExpect { status { isForbidden() } }
    }

    @Test
    fun `새 문의는 관리자에게, 관리자 답은 작성자에게, 작성자 답은 관리자에게 알린다`(
        @Autowired events: ApplicationEvents,
    ) {
        val id = idOf(create(body(title = "권한 확인 요청")))
        assertEquals(listOf(adminId), recipients())
        assertEquals("[문의 #$id] 권한 확인 요청", lastNotificationTitle())
        assertEquals(
            listOf(setOf(TeamsWorkflowChannel.NAME)),
            events.stream(NotificationSentEvent::class.java).map { it.channels }.toList(),
        )

        clearNotifications()
        process(id, """{"status":"ANSWERED","reply":"고쳤습니다."}""")
        assertEquals(listOf(meId), recipients())
        val last = events.stream(NotificationSentEvent::class.java).toList().last()
        assertEquals(setOf(OutlookWorkflowChannel.NAME), last.channels)
        assertEquals(listOf("me@example.com"), last.message.recipientEmails)

        clearNotifications()
        reply(id, "확인했습니다.")
        assertEquals(listOf(adminId), recipients())
        assertEquals(2L, events.stream(NotificationSentEvent::class.java).count())

        clearNotifications()
        process(id, """{"inquiryType":"OTHER"}""")
        close(id)
        assertEquals(emptyList<Long>(), recipients())
    }

    @Test
    fun `작성자는 보낸 값으로 글을 모두 바꾸고, 상태는 그대로 두며 고친 기록을 남긴다`(
        @Autowired events: ApplicationEvents,
    ) {
        val app = insertApp("유류 재고", "oil-stock", meId)
        val id = idOf(create(body(projectId = app, errorMessage = "환경 변수 목록을 읽지 못했습니다")))
        process(id, """{"status":"NEED_INFO","reply":"배포 시각을 알려 주세요."}""")
        detail(id, meId).andExpect { jsonPath("$.data.editedAt") { value(nullValue()) } }
        clearNotifications()
        val sentBefore = events.stream(NotificationSentEvent::class.java).count()

        edit(id, body(title = "  확인용 배포가 처리 단계에서 실패  ", type = "APP_RUNTIME", content = "고친 내용")).andExpect {
            status { isOk() }
            jsonPath("$.data.title") { value("확인용 배포가 처리 단계에서 실패") }
            jsonPath("$.data.inquiryType") { value("APP_RUNTIME") }
            jsonPath("$.data.content") { value("고친 내용") }
            jsonPath("$.data.project") { value(nullValue()) }
            jsonPath("$.data.errorMessage") { value(nullValue()) }
            jsonPath("$.data.status") { value("NEED_INFO") }
            jsonPath("$.data.source") { value("PORTAL") }
            jsonPath("$.data.replyCount") { value(1) }
            jsonPath("$.data.editedAt") { exists() }
            jsonPath("$.data.replies[-1:].system") { value(contains(true)) }
            jsonPath("$.data.replies[-1:].author.memberId") { value(contains(meId.toInt())) }
            jsonPath("$.data.replies[-1:].content") { value(contains("작성자가 글을 고쳤습니다.")) }
        }
        assertEquals(listOf(adminId), recipients())
        assertEquals("[문의 #$id] 확인용 배포가 처리 단계에서 실패", lastNotificationTitle())
        assertEquals(sentBefore, events.stream(NotificationSentEvent::class.java).count())
    }

    @Test
    fun `작성자만 종료 전에 고치고, 관련 앱 · 입력 규칙은 접수와 같다`() {
        val id = idOf(create(body()))
        val theirs = insertApp("출장 신청", "trip-form", otherId)

        edit(id, body(), memberId = otherId).andExpect { status { isForbidden() } }
        edit(id, body(), memberId = adminId, roles = ADMIN).andExpect { status { isForbidden() } }
        edit(id, body(projectId = theirs)).andExpect { jsonPath("$.error.code") { value("ERR-INQ-04") } }
        edit(id, body(title = " ")).andExpect {
            status { isBadRequest() }
            jsonPath("$.error.fields[0].field") { value("title") }
        }
        edit(999_999, body()).andExpect { jsonPath("$.error.code") { value("ERR-INQ-01") } }

        val restricted = idOf(create(body(type = "SECURITY_INCIDENT"), memberId = otherId))
        edit(restricted, body()).andExpect { jsonPath("$.error.code") { value("ERR-INQ-01") } }

        close(id)
        edit(id, body(title = "닫은 뒤 고치기")).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-INQ-02") }
        }
    }

    @Test
    fun `고친 글이 내 다른 열린 문의와 같으면 그 번호를 알리고 막는다`() {
        val first = idOf(create(body(title = "첫 문의")))
        val second = idOf(create(body(title = "둘째 문의")))

        edit(second, body(title = "첫 문의")).andExpect {
            status { isConflict() }
            jsonPath("$.error.code") { value("ERR-INQ-05") }
            jsonPath("$.error.fields[0].field") { value("title") }
            jsonPath("$.error.fields[0].reason") { value(containsString("#$first")) }
        }
        edit(second, body(title = "둘째 문의", content = "제목은 그대로, 내용만 고침")).andExpect { status { isOk() } }
        close(first)
        edit(second, body(title = "첫 문의")).andExpect { status { isOk() } }
    }

    @Test
    fun `작성자와 답한 사람의 사번 · 부서를 함께 주고, 없으면 null이다`() {
        jdbcTemplate.update("UPDATE member SET employee_no = '1546285', department = '회계팀' WHERE member_id = ?", meId)
        val id = idOf(create(body()))
        reply(id, "관리자 답", memberId = adminId, roles = ADMIN)

        list("").andExpect {
            jsonPath("$.data[0].author.employeeNo") { value("1546285") }
            jsonPath("$.data[0].author.department") { value("회계팀") }
        }
        detail(id, otherId).andExpect {
            jsonPath("$.data.author.employeeNo") { value("1546285") }
            jsonPath("$.data.author.department") { value("회계팀") }
            jsonPath("$.data.replies[0].author.memberId") { value(adminId) }
            jsonPath("$.data.replies[0].author.employeeNo") { value(nullValue()) }
            jsonPath("$.data.replies[0].author.department") { value(nullValue()) }
        }
    }

    private fun body(
        title: String = "확인용 배포가 반복 실패",
        type: String = "DEV_DEPLOY",
        content: String = "하려던 작업: 다시 배포\n발생한 문제: 플랫폼 처리 실패",
        projectId: Long? = null,
        errorMessage: String? = null,
    ): String =
        jsonMapper.writeValueAsString(
            mapOf(
                "inquiryType" to type,
                "title" to title,
                "content" to content,
                "projectId" to projectId,
                "errorCode" to "ERR-COMMON-07",
                "errorMessage" to errorMessage,
            ),
        )

    private fun create(
        json: String,
        memberId: Long = meId,
        roles: Set<PlatformRole> = DEVELOPER,
        client: String? = null,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/inquiries") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, roles))
            client?.let { header(McpToolExecutor.CLIENT_HEADER, it) }
            contentType = MediaType.APPLICATION_JSON
            content = json
        }

    private fun list(
        query: String,
        memberId: Long = meId,
        roles: Set<PlatformRole> = DEVELOPER,
    ): ResultActionsDsl =
        mockMvc.get("/api/v1/inquiries$query") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, roles)) }

    private fun search(keyword: String): ResultActionsDsl =
        mockMvc.get("/api/v1/inquiries") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(meId))
            param("keyword", keyword)
        }

    private fun detail(
        id: Long,
        memberId: Long,
        roles: Set<PlatformRole> = DEVELOPER,
    ): ResultActionsDsl =
        mockMvc.get("/api/v1/inquiries/$id") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, roles)) }

    private fun reply(
        id: Long,
        text: String,
        memberId: Long = meId,
        roles: Set<PlatformRole> = DEVELOPER,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/inquiries/$id/replies") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, roles))
            contentType = MediaType.APPLICATION_JSON
            content = jsonMapper.writeValueAsString(mapOf("content" to text))
        }

    private fun close(
        id: Long,
        memberId: Long = meId,
        roles: Set<PlatformRole> = DEVELOPER,
    ): ResultActionsDsl =
        mockMvc.post("/api/v1/inquiries/$id/close") { header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, roles)) }

    private fun edit(
        id: Long,
        json: String,
        memberId: Long = meId,
        roles: Set<PlatformRole> = DEVELOPER,
    ): ResultActionsDsl =
        mockMvc.patch("/api/v1/inquiries/$id") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, roles))
            contentType = MediaType.APPLICATION_JSON
            content = json
        }

    private fun process(
        id: Long,
        json: String,
        memberId: Long = adminId,
        roles: Set<PlatformRole> = ADMIN,
    ): ResultActionsDsl =
        mockMvc.patch("/api/v1/admin/inquiries/$id") {
            header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(memberId, roles))
            contentType = MediaType.APPLICATION_JSON
            content = json
        }

    private fun idOf(result: ResultActionsDsl): Long =
        jsonMapper
            .readTree(result.andReturn().response.contentAsString)
            .path("data")
            .path("inquiryId")
            .asLong()

    private fun lastInquiryId(): Long = queryForId("SELECT max(inquiry_id) FROM inquiry")

    private fun count(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    private fun recipients(): List<Long> =
        jdbcTemplate.queryForList("SELECT recipient_id FROM notification ORDER BY notification_id", Long::class.java).filterNotNull()

    private fun lastNotificationTitle(): String? =
        jdbcTemplate.queryForList("SELECT title FROM notification ORDER BY notification_id DESC", String::class.java).firstOrNull()

    private fun clearNotifications() {
        jdbcTemplate.update("DELETE FROM notification")
    }

    private fun insertApp(
        name: String,
        domain: String,
        ownerId: Long,
        status: String = "OPERATING",
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                """
                INSERT INTO app (name, domain, type, category, status, owner_id, template_id)
                VALUES (?, ?, 'STATIC_WEBSITE', 'DASHBOARD', ?::app_status, ?, ?) RETURNING app_id
                """.trimIndent(),
                Long::class.java,
                name,
                domain,
                status,
                ownerId,
                templateId,
            ),
        )

    private fun insertMember(
        name: String,
        role: String = "DEVELOPER",
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                """
                INSERT INTO member (name, sso_subject, email, role)
                VALUES (?, ?, ?, ?::member_role) RETURNING member_id
                """.trimIndent(),
                Long::class.java,
                name,
                "sso-$name",
                "$name@example.com",
                role,
            ),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))

    private companion object {
        val DEVELOPER = setOf(PlatformRole.DEVELOPER)
        val ADMIN = setOf(PlatformRole.ADMIN)
    }
}
