package kr.co.gscode.management.lifecycle

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.management.OpsIntegrationTest
import org.hamcrest.Matchers.contains
import org.hamcrest.Matchers.nullValue
import org.hamcrest.Matchers.startsWith
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals

/**
 * 정리 API(LC-01 정리 현황, OPS-11 처리 이력, OPS-06 수동 중지, OPS-07 재시작, LC-03 수동 보관, LC-04 보관 복구, LC-02 사용 기간 연장, LC-05 연장 화면 조회)를 실제 PostgreSQL과 플랫폼 JWT로 검증합니다.
 * 판정은 실제 오늘(KST)로 하므로 데이터는 오늘을 기준으로 상대 날짜로 넣습니다.
 */
class LifecycleApiTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    private val today = LocalDate.now(ZoneId.of("Asia/Seoul"))
    private var adminId = 0L
    private var reviewerId = 0L
    private var ownerId = 0L
    private var templateId = 0L
    private var appSeq = 0

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute(
            "TRUNCATE lifecycle_event, publish_request_data_source, publish_request, app_data_source, data_source, app, template, " +
                "notification, member RESTART IDENTITY CASCADE",
        )
        adminId = insertMember("ADMIN", "관리자")
        reviewerId = insertMember("REVIEWER", "승인자")
        ownerId = insertMember("DEVELOPER", "담당자")
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
    }

    @Nested
    inner class CleanupList {
        @Test
        fun `비활성 앱을 남은 일수 적은 순으로 주고 알림 전인 앱은 뒤에 둔다`() {
            val notNotified = insertApp(lastAccessedDaysAgo = 35)
            val later = notifiedApp(notifiedDaysAgo = 1, respondInDays = 6)
            val sooner = notifiedApp(notifiedDaysAgo = 5, respondInDays = 2)
            insertApp(lastAccessedDaysAgo = 1)
            insertApp(status = "STOPPED")

            mockMvc
                .get("/api/v1/admin/services/lifecycle") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                .andExpect {
                    status { isOk() }
                    jsonPath("$.totalCount") { value(3) }
                    jsonPath("$.page") { value(1) }
                    jsonPath("$.data[*].projectId") { value(contains(sooner.toInt(), later.toInt(), notNotified.toInt())) }
                    jsonPath("$.data[0].notifiedOn") { value(today.minusDays(5).toString()) }
                    jsonPath("$.data[0].nextStageOn") { value(today.plusDays(2).toString()) }
                    jsonPath("$.data[0].daysLeft") { value(2) }
                    jsonPath("$.data[0].type") { value("FE_BE") }
                    jsonPath("$.data[0].environments") { value(contains("DEV", "PROD")) }
                    jsonPath("$.data[0].owner.memberId") { value(ownerId) }
                    jsonPath("$.data[0].owner.name") { value("담당자") }
                    jsonPath("$.data[0].owner.department") { value(nullValue()) }
                    jsonPath("$.data[0].owner.retired") { value(false) }
                    jsonPath("$.data[2].notifiedOn") { value(nullValue()) }
                    jsonPath("$.data[2].nextStageOn") { value(nullValue()) }
                    jsonPath("$.data[2].daysLeft") { value(nullValue()) }
                }
        }

        @Test
        fun `진행 중 작업은 시작한 관리자와 함께, 직전 작업 실패는 표시로 준다`() {
            val running = notifiedApp(notifiedDaysAgo = 5, respondInDays = 2)
            insertEvent(running, "STOP_STARTED", today.minusDays(1), actorId = adminId)
            val failed = notifiedApp(notifiedDaysAgo = 5, respondInDays = 3)
            insertEvent(failed, "STOP_STARTED", today.minusDays(1))
            insertEvent(failed, "STOP_FAILED", today.minusDays(1), failedStep = "BACKUP")

            mockMvc
                .get("/api/v1/admin/services/lifecycle") { header(HttpHeaders.AUTHORIZATION, bearer(reviewerId)) }
                .andExpect {
                    status { isOk() }
                    jsonPath("$.data[0].currentOperation.operation") { value("STOP") }
                    jsonPath("$.data[0].currentOperation.status") { value("IN_PROGRESS") }
                    jsonPath("$.data[0].currentOperation.actor.memberId") { value(adminId) }
                    jsonPath("$.data[0].currentOperation.actor.name") { value("관리자") }
                    jsonPath("$.data[0].lastOperationFailed") { value(false) }
                    jsonPath("$.data[1].currentOperation") { value(nullValue()) }
                    jsonPath("$.data[1].lastOperationFailed") { value(true) }
                }
        }

        @Test
        fun `중지 단계는 중지일과 보관 예정일(중지일 + 30일)을 준다`() {
            val stopped = insertApp(status = "STOPPED")
            insertEvent(stopped, "STOPPED", today.minusDays(3), backupKey = "backup/$stopped/1.dump")

            mockMvc
                .get("/api/v1/admin/services/lifecycle?stage=STOPPED") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                .andExpect {
                    jsonPath("$.data[0].projectId") { value(stopped) }
                    jsonPath("$.data[0].enteredOn") { value(today.minusDays(3).toString()) }
                    jsonPath("$.data[0].nextStageOn") { value(today.plusDays(27).toString()) }
                    jsonPath("$.data[0].daysLeft") { value(27) }
                }
        }

        @Test
        fun `폐기 단계는 폐기일 최신순이다`() {
            val older = insertApp(status = "DISPOSED")
            insertEvent(older, "DISPOSED", today.minusDays(20))
            val newer = insertApp(status = "DISPOSED")
            insertEvent(newer, "DISPOSED", today.minusDays(2))

            mockMvc
                .get("/api/v1/admin/services/lifecycle?stage=DISPOSED") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                .andExpect { jsonPath("$.data[*].projectId") { value(contains(newer.toInt(), older.toInt())) } }
        }

        @Test
        fun `페이지 크기만큼 나눠 주고 전체 수는 그대로다`() {
            insertApp(lastAccessedDaysAgo = 35)
            val second = notifiedApp(notifiedDaysAgo = 1, respondInDays = 6)
            notifiedApp(notifiedDaysAgo = 5, respondInDays = 2)

            mockMvc
                .get("/api/v1/admin/services/lifecycle?page=2&size=1") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                .andExpect {
                    jsonPath("$.page") { value(2) }
                    jsonPath("$.totalCount") { value(3) }
                    jsonPath("$.data[*].projectId") { value(contains(second.toInt())) }
                }
        }

        @Test
        fun `page가 아주 커도 OFFSET이 넘치지 않고 빈 페이지를 준다`() {
            insertApp(status = "STOPPED")

            mockMvc
                .get("/api/v1/admin/services/lifecycle?stage=STOPPED&page=${Int.MAX_VALUE}&size=100") {
                    header(HttpHeaders.AUTHORIZATION, bearer(adminId))
                }.andExpect {
                    status { isOk() }
                    jsonPath("$.data.length()") { value(0) }
                }
        }

        @Test
        fun `정리 단계가 아닌 값이면 400이다`() {
            for (stage in listOf("ACTIVE", "UNKNOWN")) {
                mockMvc
                    .get("/api/v1/admin/services/lifecycle?stage=$stage") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                    .andExpect {
                        status { isBadRequest() }
                        jsonPath("$.error.code") { value("ERR-COMMON-01") }
                    }
            }
        }

        @Test
        fun `현업자는 403, 토큰이 없으면 401이다`() {
            mockMvc
                .get("/api/v1/admin/services/lifecycle") { header(HttpHeaders.AUTHORIZATION, bearer(ownerId)) }
                .andExpect { jsonPath("$.error.code") { value("ERR-COMMON-03") } }
            mockMvc
                .get("/api/v1/admin/services/lifecycle")
                .andExpect {
                    status { isUnauthorized() }
                    jsonPath("$.error.code") { value("ERR-COMMON-02") }
                }
        }
    }

    @Nested
    inner class History {
        @Test
        fun `처리 이력을 최신순으로 주고 시스템 기록은 수행자가 없다`() {
            val appId = notifiedApp(notifiedDaysAgo = 5, respondInDays = 2)
            insertEvent(appId, "STOP_STARTED", today.minusDays(1), actorId = adminId, detail = "미사용")
            insertEvent(appId, "STOP_FAILED", today.minusDays(1), actorId = adminId, detail = "백업하지 못했습니다", failedStep = "BACKUP")

            mockMvc
                .get("/api/v1/admin/services/$appId/events") { header(HttpHeaders.AUTHORIZATION, bearer(reviewerId)) }
                .andExpect {
                    status { isOk() }
                    jsonPath("$.totalCount") { value(3) }
                    jsonPath("$.data[*].type") { value(contains("STOP_FAILED", "STOP_STARTED", "OWNER_NOTIFIED")) }
                    jsonPath("$.data[0].actor.memberId") { value(adminId) }
                    jsonPath("$.data[0].actor.name") { value("관리자") }
                    jsonPath("$.data[0].failedStep") { value("BACKUP") }
                    jsonPath("$.data[0].detail") { value("백업하지 못했습니다") }
                    jsonPath("$.data[0].backupKey") { value(nullValue()) }
                    jsonPath("$.data[2].actor") { value(nullValue()) }
                    jsonPath("$.data[2].respondUntil") { value(today.plusDays(2).toString()) }
                }
        }

        @Test
        fun `앱이 없으면 404 ERR-PROJ-01, 현업자는 403이다`() {
            mockMvc
                .get("/api/v1/admin/services/999/events") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                .andExpect {
                    status { isNotFound() }
                    jsonPath("$.error.code") { value("ERR-PROJ-01") }
                }
            val appId = insertApp()
            mockMvc
                .get("/api/v1/admin/services/$appId/events") { header(HttpHeaders.AUTHORIZATION, bearer(ownerId)) }
                .andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("ERR-COMMON-03") }
                }
        }
    }

    @Nested
    inner class ManualStop {
        @Test
        fun `관리자가 사유와 함께 중지하면 202로 시작을 알리고 시작 기록을 남긴다`() {
            val appId = insertApp(status = "OPERATING")

            mockMvc
                .post("/api/v1/services/$appId/stop") { stopBody(adminId, "사용 부서 요청") }
                .andExpect {
                    status { isAccepted() }
                    jsonPath("$.data.projectId") { value(appId) }
                    jsonPath("$.data.operation") { value("STOP") }
                    jsonPath("$.data.status") { value("IN_PROGRESS") }
                    jsonPath("$.data.eventId") { exists() }
                    jsonPath("$.data.startedAt") { exists() }
                }
            assertEquals(
                Triple("STOP_STARTED", adminId, "사용 부서 요청"),
                jdbcTemplate.queryForObject(
                    "SELECT event_type::text, actor_id, detail FROM lifecycle_event WHERE app_id = ?",
                    { rs, _ -> Triple(rs.getString(1), rs.getLong(2), rs.getString(3)) },
                    appId,
                ),
            )
        }

        @Test
        fun `사유가 없거나 500자를 넘으면 400이다`() {
            val appId = insertApp(status = "OPERATING")
            for (reason in listOf("", "가".repeat(501))) {
                mockMvc
                    .post("/api/v1/services/$appId/stop") { stopBody(adminId, reason) }
                    .andExpect {
                        status { isBadRequest() }
                        jsonPath("$.error.code") { value("ERR-COMMON-01") }
                        jsonPath("$.error.fields[0].field") { value("reason") }
                    }
            }
        }

        @Test
        fun `진행 중 작업이 있거나 이미 중지된 앱이면 409 ERR-SVC-01이다`() {
            val running = insertApp(status = "OPERATING")
            insertEvent(running, "STOP_STARTED", today, actorId = adminId)
            val stopped = insertApp(status = "STOPPED")

            for (appId in listOf(running, stopped)) {
                mockMvc
                    .post("/api/v1/services/$appId/stop") { stopBody(adminId, "중복 요청") }
                    .andExpect {
                        status { isConflict() }
                        jsonPath("$.error.code") { value("ERR-SVC-01") }
                    }
            }
        }

        @Test
        fun `앱이 없으면 404, 승인자는 403이다`() {
            mockMvc
                .post("/api/v1/services/999/stop") { stopBody(adminId, "사유") }
                .andExpect { jsonPath("$.error.code") { value("ERR-PROJ-01") } }
            val appId = insertApp(status = "OPERATING")
            mockMvc
                .post("/api/v1/services/$appId/stop") { stopBody(reviewerId, "사유") }
                .andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("ERR-COMMON-03") }
                }
            assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM lifecycle_event", Int::class.java))
        }
    }

    @Nested
    inner class Restart {
        @Test
        fun `관리자가 중지된 앱을 재시작하면 202로 시작을 알리고 시작 기록을 남긴다`() {
            val appId = insertApp(status = "STOPPED")

            mockMvc
                .post("/api/v1/services/$appId/restart") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                .andExpect {
                    status { isAccepted() }
                    jsonPath("$.data.projectId") { value(appId) }
                    jsonPath("$.data.operation") { value("RESTART") }
                    jsonPath("$.data.status") { value("IN_PROGRESS") }
                    jsonPath("$.data.eventId") { exists() }
                    jsonPath("$.data.startedAt") { exists() }
                }
            assertEquals(
                "RESTART_STARTED" to adminId,
                jdbcTemplate.queryForObject(
                    "SELECT event_type::text, actor_id FROM lifecycle_event WHERE app_id = ?",
                    { rs, _ -> rs.getString(1) to rs.getLong(2) },
                    appId,
                ),
            )
        }

        @Test
        fun `중지 상태가 아니거나 진행 중 작업이 있으면 409 ERR-SVC-01이다`() {
            val operating = insertApp(status = "OPERATING")
            val archived = insertApp(status = "ARCHIVED")
            val running = insertApp(status = "STOPPED")
            insertEvent(running, "RESTART_STARTED", today, actorId = adminId)

            for (appId in listOf(operating, archived, running)) {
                mockMvc
                    .post("/api/v1/services/$appId/restart") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                    .andExpect {
                        status { isConflict() }
                        jsonPath("$.error.code") { value("ERR-SVC-01") }
                    }
            }
        }

        @Test
        fun `앱이 없으면 404, 승인자는 403이다`() {
            mockMvc
                .post("/api/v1/services/999/restart") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                .andExpect {
                    status { isNotFound() }
                    jsonPath("$.error.code") { value("ERR-PROJ-01") }
                }
            val appId = insertApp(status = "STOPPED")
            mockMvc
                .post("/api/v1/services/$appId/restart") { header(HttpHeaders.AUTHORIZATION, bearer(reviewerId)) }
                .andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("ERR-COMMON-03") }
                }
            assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM lifecycle_event", Int::class.java))
        }
    }

    @Nested
    inner class ManualArchive {
        @Test
        fun `관리자가 사유와 함께 보관하면 202로 시작을 알리고 시작 기록을 남긴다`() {
            val appId = insertApp(status = "STOPPED")

            mockMvc
                .post("/api/v1/admin/services/$appId/lifecycle") { archiveBody(adminId, "ARCHIVE", "부서 해체") }
                .andExpect {
                    status { isAccepted() }
                    jsonPath("$.data.projectId") { value(appId) }
                    jsonPath("$.data.operation") { value("ARCHIVE") }
                    jsonPath("$.data.status") { value("IN_PROGRESS") }
                    jsonPath("$.data.eventId") { exists() }
                }
            assertEquals(
                Triple("ARCHIVE_STARTED", adminId, "부서 해체"),
                jdbcTemplate.queryForObject(
                    "SELECT event_type::text, actor_id, detail FROM lifecycle_event WHERE app_id = ?",
                    { rs, _ -> Triple(rs.getString(1), rs.getLong(2), rs.getString(3)) },
                    appId,
                ),
            )
        }

        @Test
        fun `ARCHIVE가 아닌 action은 400이다`() {
            val appId = insertApp(status = "STOPPED")
            for (action in listOf("STOP", "DISPOSE", "UNKNOWN", "")) {
                mockMvc
                    .post("/api/v1/admin/services/$appId/lifecycle") { archiveBody(adminId, action, "사유") }
                    .andExpect {
                        status { isBadRequest() }
                        jsonPath("$.error.code") { value("ERR-COMMON-01") }
                        jsonPath("$.error.fields[0].field") { value("action") }
                    }
            }
        }

        @Test
        fun `사유가 없거나 500자를 넘으면 400이다`() {
            val appId = insertApp(status = "STOPPED")
            for (reason in listOf("", "가".repeat(501))) {
                mockMvc
                    .post("/api/v1/admin/services/$appId/lifecycle") { archiveBody(adminId, "ARCHIVE", reason) }
                    .andExpect {
                        status { isBadRequest() }
                        jsonPath("$.error.fields[0].field") { value("reason") }
                    }
            }
            assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM lifecycle_event", Int::class.java))
        }

        @Test
        fun `중지 상태가 아니거나 진행 중 작업이 있으면 409 ERR-SVC-01이다`() {
            val operating = insertApp(status = "OPERATING")
            val archived = insertApp(status = "ARCHIVED")
            val running = insertApp(status = "STOPPED")
            insertEvent(running, "RESTART_STARTED", today, actorId = adminId)

            for (appId in listOf(operating, archived, running)) {
                mockMvc
                    .post("/api/v1/admin/services/$appId/lifecycle") { archiveBody(adminId, "ARCHIVE", "사유") }
                    .andExpect {
                        status { isConflict() }
                        jsonPath("$.error.code") { value("ERR-SVC-01") }
                    }
            }
        }

        @Test
        fun `앱이 없으면 404, 승인자는 403이다`() {
            mockMvc
                .post("/api/v1/admin/services/999/lifecycle") { archiveBody(adminId, "ARCHIVE", "사유") }
                .andExpect {
                    status { isNotFound() }
                    jsonPath("$.error.code") { value("ERR-PROJ-01") }
                }
            val appId = insertApp(status = "STOPPED")
            mockMvc
                .post("/api/v1/admin/services/$appId/lifecycle") { archiveBody(reviewerId, "ARCHIVE", "사유") }
                .andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("ERR-COMMON-03") }
                }
            assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM lifecycle_event", Int::class.java))
        }
    }

    @Nested
    inner class Restore {
        @Test
        fun `관리자가 보관된 앱을 복구하면 202로 시작을 알리고 시작 기록을 남긴다`() {
            val appId = insertApp(status = "ARCHIVED")

            mockMvc
                .post("/api/v1/admin/services/$appId/restore") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                .andExpect {
                    status { isAccepted() }
                    jsonPath("$.data.projectId") { value(appId) }
                    jsonPath("$.data.operation") { value("RESTORE") }
                    jsonPath("$.data.status") { value("IN_PROGRESS") }
                    jsonPath("$.data.eventId") { exists() }
                }
            assertEquals(
                "RESTORE_STARTED" to adminId,
                jdbcTemplate.queryForObject(
                    "SELECT event_type::text, actor_id FROM lifecycle_event WHERE app_id = ?",
                    { rs, _ -> rs.getString(1) to rs.getLong(2) },
                    appId,
                ),
            )
        }

        @Test
        fun `보관 상태가 아니거나 진행 중 작업이 있으면 409 ERR-SVC-01이다`() {
            val stopped = insertApp(status = "STOPPED")
            val operating = insertApp(status = "OPERATING")
            val running = insertApp(status = "ARCHIVED")
            insertEvent(running, "RESTORE_STARTED", today, actorId = adminId)

            for (appId in listOf(stopped, operating, running)) {
                mockMvc
                    .post("/api/v1/admin/services/$appId/restore") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                    .andExpect {
                        status { isConflict() }
                        jsonPath("$.error.code") { value("ERR-SVC-01") }
                    }
            }
        }

        @Test
        fun `앱이 없으면 404, 승인자는 403이다`() {
            mockMvc
                .post("/api/v1/admin/services/999/restore") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                .andExpect {
                    status { isNotFound() }
                    jsonPath("$.error.code") { value("ERR-PROJ-01") }
                }
            val appId = insertApp(status = "ARCHIVED")
            mockMvc
                .post("/api/v1/admin/services/$appId/restore") { header(HttpHeaders.AUTHORIZATION, bearer(reviewerId)) }
                .andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("ERR-COMMON-03") }
                }
            assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM lifecycle_event", Int::class.java))
        }
    }

    @Nested
    inner class Extend {
        @Test
        fun `담당자가 비활성 앱을 연장하면 사용 기한을 90일 뒤로 바꾸고 기록한 뒤 담당자에게 알린다`() {
            val appId = notifiedApp(notifiedDaysAgo = 2, respondInDays = 5)
            val expiresOn = today.plusDays(90)

            mockMvc
                .post("/api/v1/services/$appId/extend") { header(HttpHeaders.AUTHORIZATION, bearer(ownerId)) }
                .andExpect {
                    status { isOk() }
                    jsonPath("$.data.projectId") { value(appId) }
                    jsonPath("$.data.expiresAt") { value(startsWith(expiresOn.toString())) }
                }
            assertEquals(
                expiresOn,
                jdbcTemplate.queryForObject(
                    "SELECT (expires_at AT TIME ZONE 'Asia/Seoul')::date FROM app WHERE app_id = ?",
                    LocalDate::class.java,
                    appId,
                ),
            )
            assertEquals(
                Triple("EXTENDED", ownerId, "사용 기한 $expiresOn"),
                jdbcTemplate.queryForObject(
                    "SELECT event_type::text, actor_id, detail FROM lifecycle_event WHERE app_id = ? ORDER BY lifecycle_event_id DESC LIMIT 1",
                    { rs, _ -> Triple(rs.getString(1), rs.getLong(2), rs.getString(3)) },
                    appId,
                ),
            )
            assertEquals(listOf("[연장 완료] app-1" to ownerId), notifications())
        }

        @Test
        fun `연장하면 비활성이 풀려 정리 현황에서 빠진다`() {
            val appId = notifiedApp(notifiedDaysAgo = 2, respondInDays = 5)
            mockMvc.post("/api/v1/services/$appId/extend") { header(HttpHeaders.AUTHORIZATION, bearer(ownerId)) }

            mockMvc
                .get("/api/v1/admin/services/lifecycle") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                .andExpect { jsonPath("$.totalCount") { value(0) } }
        }

        @Test
        fun `자동 중지가 시작되기 전이면 응답 기한이 지나도 연장할 수 있다`() {
            val appId = notifiedApp(notifiedDaysAgo = 10, respondInDays = -3)

            mockMvc
                .post("/api/v1/services/$appId/extend") { header(HttpHeaders.AUTHORIZATION, bearer(ownerId)) }
                .andExpect { status { isOk() } }
        }

        @Test
        fun `담당자는 비활성이 아니면 409 ERR-SVC-02이고, 관리자는 가동 중이면 연장할 수 있다`() {
            val appId = insertApp(lastAccessedDaysAgo = 1)

            mockMvc
                .post("/api/v1/services/$appId/extend") { header(HttpHeaders.AUTHORIZATION, bearer(ownerId)) }
                .andExpect {
                    status { isConflict() }
                    jsonPath("$.error.code") { value("ERR-SVC-02") }
                }
            mockMvc
                .post("/api/v1/services/$appId/extend") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                .andExpect { status { isOk() } }
        }

        @Test
        fun `중지가 시작됐거나 중지된 앱은 409 ERR-SVC-01이다`() {
            val stopping = notifiedApp(notifiedDaysAgo = 10, respondInDays = -3)
            insertEvent(stopping, "STOP_STARTED", today)
            val stopped = insertApp(status = "STOPPED")

            for (appId in listOf(stopping, stopped)) {
                mockMvc
                    .post("/api/v1/services/$appId/extend") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                    .andExpect {
                        status { isConflict() }
                        jsonPath("$.error.code") { value("ERR-SVC-01") }
                    }
            }
            assertEquals(
                0,
                jdbcTemplate.queryForObject("SELECT count(*) FROM lifecycle_event WHERE event_type = 'EXTENDED'", Int::class.java),
            )
        }

        @Test
        fun `담당자·관리자가 아니면 403, 앱이 없으면 404이다`() {
            val appId = notifiedApp(notifiedDaysAgo = 2, respondInDays = 5)
            val otherDeveloper = insertOtherDeveloper()

            for (memberId in listOf(reviewerId, otherDeveloper)) {
                mockMvc
                    .post("/api/v1/services/$appId/extend") { header(HttpHeaders.AUTHORIZATION, bearer(memberId)) }
                    .andExpect {
                        status { isForbidden() }
                        jsonPath("$.error.code") { value("ERR-COMMON-03") }
                    }
            }
            mockMvc
                .post("/api/v1/services/999/extend") { header(HttpHeaders.AUTHORIZATION, bearer(ownerId)) }
                .andExpect {
                    status { isNotFound() }
                    jsonPath("$.error.code") { value("ERR-PROJ-01") }
                }
        }
    }

    @Nested
    inner class Extension {
        @Test
        fun `담당자의 비활성 앱은 응답 기한과 함께 연장할 수 있다고 준다`() {
            val appId = notifiedApp(notifiedDaysAgo = 2, respondInDays = 5)

            mockMvc
                .get("/api/v1/services/$appId/extension") { header(HttpHeaders.AUTHORIZATION, bearer(ownerId)) }
                .andExpect {
                    status { isOk() }
                    jsonPath("$.data.projectId") { value(appId) }
                    jsonPath("$.data.name") { value("app-1") }
                    jsonPath("$.data.status") { value("DEVELOPING") }
                    jsonPath("$.data.lastAccessedAt") { exists() }
                    jsonPath("$.data.respondUntil") { value(today.plusDays(5).toString()) }
                    jsonPath("$.data.expiresAt") { value(nullValue()) }
                    jsonPath("$.data.extendable") { value(true) }
                    jsonPath("$.data.blockedReason") { value(nullValue()) }
                    jsonPath("$.data.adminContact") { value("플랫폼 관리자") }
                }
        }

        @Test
        fun `담당자는 비활성이 아니면 NOT_INACTIVE이고, 관리자는 연장할 수 있다`() {
            val appId = insertApp(lastAccessedDaysAgo = 1)

            mockMvc
                .get("/api/v1/services/$appId/extension") { header(HttpHeaders.AUTHORIZATION, bearer(ownerId)) }
                .andExpect {
                    jsonPath("$.data.extendable") { value(false) }
                    jsonPath("$.data.blockedReason") { value("NOT_INACTIVE") }
                }
            mockMvc
                .get("/api/v1/services/$appId/extension") { header(HttpHeaders.AUTHORIZATION, bearer(adminId)) }
                .andExpect { jsonPath("$.data.extendable") { value(true) } }
        }

        @Test
        fun `중지 진행 중·중지된 앱·다른 작업 진행 중이면 이유를 나눠 준다`() {
            val stopping = notifiedApp(notifiedDaysAgo = 10, respondInDays = -3)
            insertEvent(stopping, "STOP_STARTED", today)
            val archived = insertApp(status = "ARCHIVED")
            val restarting = insertApp(status = "STOPPED")
            insertEvent(restarting, "RESTART_STARTED", today, actorId = adminId)

            for ((appId, reason) in listOf(stopping to "STOPPING", archived to "STOPPED", restarting to "OTHER_OPERATION")) {
                mockMvc
                    .get("/api/v1/services/$appId/extension") { header(HttpHeaders.AUTHORIZATION, bearer(ownerId)) }
                    .andExpect {
                        jsonPath("$.data.extendable") { value(false) }
                        jsonPath("$.data.blockedReason") { value(reason) }
                    }
            }
        }

        @Test
        fun `담당자·관리자가 아니면 403이다`() {
            val appId = notifiedApp(notifiedDaysAgo = 2, respondInDays = 5)

            mockMvc
                .get("/api/v1/services/$appId/extension") { header(HttpHeaders.AUTHORIZATION, bearer(reviewerId)) }
                .andExpect {
                    status { isForbidden() }
                    jsonPath("$.error.code") { value("ERR-COMMON-03") }
                }
        }
    }

    /** 제목과 받는 회원 ID. 저장 순서대로. */
    private fun notifications(): List<Pair<String, Long>> =
        jdbcTemplate.query("SELECT title, recipient_id FROM notification ORDER BY notification_id") { rs, _ ->
            rs.getString(1) to rs.getLong(2)
        }

    /** 담당자가 아닌 다른 현업자. */
    private fun insertOtherDeveloper(): Long =
        insertReturningId(
            "INSERT INTO member (name, sso_subject, employee_no, email, role) " +
                "VALUES ('다른 현업자', 'sso-other', 'E-OTHER', 'other@example.com', 'DEVELOPER') RETURNING member_id",
        )

    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.archiveBody(
        memberId: Long,
        action: String,
        reason: String,
    ) {
        header(HttpHeaders.AUTHORIZATION, bearer(memberId))
        contentType = MediaType.APPLICATION_JSON
        content = """{"action": "$action", "reason": "$reason"}"""
    }

    private fun org.springframework.test.web.servlet.MockHttpServletRequestDsl.stopBody(
        memberId: Long,
        reason: String,
    ) {
        header(HttpHeaders.AUTHORIZATION, bearer(memberId))
        contentType = MediaType.APPLICATION_JSON
        content = """{"reason": "$reason"}"""
    }

    private fun bearer(memberId: Long): String = TestPlatformJwts.bearer(memberId, setOf(PlatformRole.ADMIN))

    /** 오늘로부터 [notifiedDaysAgo]일 전에 알림을 받았고 응답 기한이 [respondInDays]일 뒤인 비활성 앱. */
    private fun notifiedApp(
        notifiedDaysAgo: Long,
        respondInDays: Long,
    ): Long {
        val appId = insertApp(lastAccessedDaysAgo = 40)
        jdbcTemplate.update(
            "INSERT INTO lifecycle_event (app_id, event_type, respond_until, created_at) VALUES (?, 'OWNER_NOTIFIED', ?, ?)",
            appId,
            today.plusDays(respondInDays),
            kst(today.minusDays(notifiedDaysAgo)),
        )
        return appId
    }

    private fun insertApp(
        status: String = "DEVELOPING",
        lastAccessedDaysAgo: Long = 1,
    ): Long {
        appSeq += 1
        return insertReturningId(
            "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, develop_image_name, deploy_image_name, " +
                "last_accessed_at, created_at) VALUES (?, 'FE_BE', 'DASHBOARD', ?, ?, ?::app_status, ?, 'img:dev', 'img:prod', ?, ?) RETURNING app_id",
            "app-$appSeq",
            ownerId,
            templateId,
            status,
            "app-$appSeq",
            kst(today.minusDays(lastAccessedDaysAgo)),
            kst(today.minusDays(100)),
        )
    }

    private fun insertEvent(
        appId: Long,
        type: String,
        on: LocalDate,
        actorId: Long? = null,
        detail: String? = null,
        failedStep: String? = null,
        backupKey: String? = null,
    ) {
        jdbcTemplate.update(
            "INSERT INTO lifecycle_event (app_id, event_type, actor_id, detail, failed_step, backup_key, created_at) " +
                "VALUES (?, ?::lifecycle_event_type, ?, ?, ?, ?, ?)",
            appId,
            type,
            actorId,
            detail,
            failedStep,
            backupKey,
            kst(on),
        )
    }

    private fun insertReturningId(
        sql: String,
        vararg args: Any?,
    ): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java, *args))

    private fun insertMember(
        role: String,
        name: String,
    ): Long =
        insertReturningId(
            "INSERT INTO member (name, sso_subject, employee_no, email, role) VALUES (?, ?, ?, ?, ?::member_role) RETURNING member_id",
            name,
            "sso-$role",
            "E-$role",
            "$role@example.com",
            role,
        )

    /** 그날 KST 오전 10시. */
    private fun kst(date: LocalDate): OffsetDateTime = date.atTime(10, 0).atOffset(ZoneOffset.ofHours(9))
}
