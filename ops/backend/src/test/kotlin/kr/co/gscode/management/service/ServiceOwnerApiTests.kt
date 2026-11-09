package kr.co.gscode.management.service

import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.FakeDeploymentPlatform
import kr.co.gscode.management.app.repository.AppRepository
import kr.co.gscode.management.global.exception.BusinessException
import kr.co.gscode.management.global.exception.ErrorCode
import kr.co.gscode.management.lifecycle.service.AppOperationLock
import kr.co.gscode.management.lifecycle.service.LifecycleEventRecorder
import kr.co.gscode.management.member.repository.MemberRepository
import kr.co.gscode.management.member.service.CurrentMemberService
import kr.co.gscode.management.notification.service.NotificationSender
import kr.co.gscode.management.service.client.DeploymentProjectClient
import kr.co.gscode.management.service.service.ServiceOwnerService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.patch
import org.springframework.transaction.support.TransactionTemplate
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** 담당 현업자 변경(OPS-12, 기능 명세서 9.1.8)을 실제 PostgreSQL로 검증합니다. 배포 플랫폼 PROJ-06은 가짜 클라이언트입니다. */
class ServiceOwnerApiTests : OpsIntegrationTest() {
    @Autowired
    lateinit var mockMvc: MockMvc

    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var appRepository: AppRepository

    @Autowired
    lateinit var memberRepository: MemberRepository

    @Autowired
    lateinit var appOperationLock: AppOperationLock

    @Autowired
    lateinit var lifecycleEventRecorder: LifecycleEventRecorder

    @Autowired
    lateinit var notificationSender: NotificationSender

    @Autowired
    lateinit var transactionTemplate: TransactionTemplate

    @Autowired
    lateinit var dataSource: javax.sql.DataSource

    private var adminId = 0L
    private var reviewerId = 0L
    private var ownerId = 0L
    private var newOwnerId = 0L
    private var retiredId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        FakeDeploymentPlatform.reset()
        jdbcTemplate.execute("TRUNCATE notification, app_health, lifecycle_event, app, template, member RESTART IDENTITY CASCADE")
        adminId = insertMember("ADMIN", "admin")
        reviewerId = insertMember("REVIEWER", "reviewer")
        ownerId = insertMember("DEVELOPER", "owner")
        newOwnerId = insertMember("DEVELOPER", "next")
        retiredId = insertMember("DEVELOPER", "retired", status = "INACTIVE")
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
    }

    @Test
    fun `관리자가 바꾸면 새 담당자를 주고 OWNER_CHANGED를 남기고 이전·새 담당자에게만 알린다`() {
        val appId = insertApp()

        changeOwner(appId, newOwnerId).andExpect {
            status { isOk() }
            jsonPath("$.data.projectId") { value(appId) }
            jsonPath("$.data.owner.memberId") { value(newOwnerId) }
            jsonPath("$.data.owner.name") { value("next") }
            jsonPath("$.data.owner.employeeNo") { doesNotExist() }
            jsonPath("$.data.owner.retired") { value(false) }
        }

        assertEquals(listOf("OWNER_CHANGED $adminId owner(회원 ID: $ownerId) → next(회원 ID: $newOwnerId)"), events(appId))
        assertEquals(listOf("[담당 변경] 앱-sales $ownerId", "[담당 변경] 앱-sales $newOwnerId"), notifications())
        // 배포 플랫폼 내부 API(PROJ-06 내부용)를 서비스 토큰으로 불렀다.
        assertEquals(
            listOf(
                FakeDeploymentPlatform.OwnerChange(
                    "PATCH",
                    appId,
                    """{"ownerId":$newOwnerId}""",
                    "Bearer ${FakeDeploymentPlatform.TOKEN}",
                ),
            ),
            FakeDeploymentPlatform.ownerChanges.toList(),
        )
    }

    @Test
    fun `동명이인 사이의 담당 변경도 이력과 알림에서 회원 ID로 구분한다`() {
        jdbcTemplate.update("UPDATE member SET name = '동명이인' WHERE member_id IN (?, ?)", ownerId, newOwnerId)
        val appId = insertApp()

        changeOwner(appId, newOwnerId).andExpect {
            status { isOk() }
            jsonPath("$.data.owner.memberId") { value(newOwnerId) }
        }

        assertEquals(
            listOf("OWNER_CHANGED $adminId 동명이인(회원 ID: $ownerId) → 동명이인(회원 ID: $newOwnerId)"),
            events(appId),
        )
        val contents = jdbcTemplate.queryForList("SELECT content FROM notification ORDER BY recipient_id", String::class.java)
        assertEquals(2, contents.size)
        contents.forEach { storedContent ->
            val content = checkNotNull(storedContent)
            assertContains(content, "담당자가 동명이인(회원 ID: $ownerId)에서 동명이인(회원 ID: $newOwnerId)(으)로 바뀌었습니다.")
        }
    }

    @Test
    fun `배포 플랫폼이 담당 변경을 거절하면 502이고 기록·알림을 남기지 않는다`() {
        val appId = insertApp()
        FakeDeploymentPlatform.respondOwner = { 500 }

        changeOwner(appId, newOwnerId).andExpect {
            status { isBadGateway() }
            jsonPath("$.error.code") { value("ERR-COMMON-07") }
        }

        assertEquals(emptyList<String?>(), events(appId))
        assertEquals(emptyList(), notifications())
    }

    @Test
    fun `이전 담당자가 퇴사했으면 새 담당자에게만 알리고 관리자에게 돌리지 않는다`() {
        val appId = insertApp(owner = retiredId, status = "STOPPED")

        changeOwner(appId, newOwnerId).andExpect { status { isOk() } }

        assertEquals(listOf("[담당 변경] 앱-sales $newOwnerId"), notifications())
    }

    @Test
    fun `지금 담당자·퇴사자·없는 회원은 400이고 기록하지 않는다`() {
        val appId = insertApp()

        listOf(ownerId, retiredId, 99_999L).forEach { target ->
            changeOwner(appId, target).andExpect {
                status { isBadRequest() }
                jsonPath("$.error.code") { value("ERR-COMMON-01") }
                jsonPath("$.error.fields[0].field") { value("ownerId") }
            }
        }
        mockMvc
            .patch("/api/v1/admin/services/$appId/owner") {
                header(HttpHeaders.AUTHORIZATION, bearer(adminId))
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect { status { isBadRequest() } }
        assertEquals(emptyList<String?>(), events(appId))
        assertEquals(emptyList<String?>(), notifications())
    }

    @Test
    fun `중단 앱의 담당자를 바꿀 수 있지만 진행 중에는 거절한다`() {
        val stopped = insertApp(status = "STOPPED")
        val stopping = insertApp(domain = "stopping")
        jdbcTemplate.update(
            "INSERT INTO lifecycle_event (app_id, event_type, actor_id) VALUES (?, 'STOP_STARTED'::lifecycle_event_type, ?)",
            stopping,
            adminId,
        )

        changeOwner(stopped, newOwnerId).andExpect { status { isOk() } }
        listOf(stopping).forEach { appId ->
            changeOwner(appId, newOwnerId).andExpect {
                status { isConflict() }
                jsonPath("$.error.code") { value("ERR-SVC-01") }
            }
        }
    }

    @Test
    fun `관리자만 바꿀 수 있고 없는 앱은 404다`() {
        val appId = insertApp()

        changeOwner(appId, newOwnerId, reviewerId, PlatformRole.REVIEWER).andExpect { status { isForbidden() } }
        changeOwner(appId, newOwnerId, ownerId, PlatformRole.DEVELOPER).andExpect { status { isForbidden() } }
        changeOwner(99_999L, newOwnerId).andExpect {
            status { isNotFound() }
            jsonPath("$.error.code") { value("ERR-PROJ-01") }
        }
        assertEquals(emptyList<String?>(), events(appId))
    }

    @Test
    fun `PROJ-06이 실패하면 502이고 기록·알림을 남기지 않는다`() {
        val appId = insertApp()
        val failing =
            object : DeploymentProjectClient {
                override fun changeOwner(
                    projectId: Long,
                    ownerId: Long,
                ) = throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_FAILED)
            }

        val error = assertThrows<BusinessException> { service(failing).changeOwner(appId, newOwnerId) }

        assertEquals(ErrorCode.EXTERNAL_SYSTEM_FAILED, error.errorCode)
        assertEquals(emptyList<String?>(), events(appId))
        assertEquals(emptyList<String?>(), notifications())
    }

    @Test
    fun `PROJ-06 응답은 시간 초과됐지만 배포 플랫폼이 이미 바꿨으면 기록·알림을 이어서 남긴다`() {
        val appId = insertApp()
        val changedThenTimedOut =
            object : DeploymentProjectClient {
                override fun changeOwner(
                    projectId: Long,
                    ownerId: Long,
                ) {
                    // 배포 플랫폼은 공유 DB에 커밋했고, 운영 관리는 응답을 받기 전에 시간 초과로 끝난 경우
                    jdbcTemplate.update("UPDATE app SET owner_id = ? WHERE app_id = ?", ownerId, projectId)
                    throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_FAILED)
                }
            }

        val response = service(changedThenTimedOut).changeOwner(appId, newOwnerId)

        assertEquals(newOwnerId, response.owner.memberId)
        assertEquals(listOf("OWNER_CHANGED $adminId owner(회원 ID: $ownerId) → next(회원 ID: $newOwnerId)"), events(appId))
        assertEquals(listOf("[담당 변경] 앱-sales $ownerId", "[담당 변경] 앱-sales $newOwnerId"), notifications())
    }

    @Test
    fun `같은 앱의 담당 변경이 겹치면 나중 요청은 409이고 기록은 먼저 요청 하나만 남는다`() {
        val appId = insertApp()
        val thirdId = insertMember("DEVELOPER", "third")
        val direct =
            object : DeploymentProjectClient {
                override fun changeOwner(
                    projectId: Long,
                    ownerId: Long,
                ) {
                    jdbcTemplate.update("UPDATE app SET owner_id = ? WHERE app_id = ?", ownerId, projectId)
                }
            }
        var overlapping: BusinessException? = null
        val overlapsWhilePending =
            object : DeploymentProjectClient {
                override fun changeOwner(
                    projectId: Long,
                    ownerId: Long,
                ) {
                    // 첫 요청이 PROJ-06 응답을 기다리는 사이 다른 관리자가 같은 앱의 담당자를 바꾼다.
                    overlapping = assertThrows<BusinessException> { service(direct).changeOwner(projectId, thirdId) }
                    direct.changeOwner(projectId, ownerId)
                }
            }

        service(overlapsWhilePending).changeOwner(appId, newOwnerId)

        assertEquals(ErrorCode.INVALID_SERVICE_STATE, overlapping?.errorCode)
        assertEquals(listOf("OWNER_CHANGED $adminId owner(회원 ID: $ownerId) → next(회원 ID: $newOwnerId)"), events(appId))
        assertEquals(
            newOwnerId,
            appRepository
                .findById(appId)
                .orElseThrow()
                .owner.id,
        )
    }

    private fun service(client: DeploymentProjectClient) =
        ServiceOwnerService(
            CurrentMemberService({ adminId }, memberRepository),
            appRepository,
            memberRepository,
            appOperationLock,
            lifecycleEventRecorder,
            notificationSender,
            client,
            transactionTemplate,
            dataSource,
        )

    private fun changeOwner(
        appId: Long,
        target: Long,
        memberId: Long = adminId,
        role: PlatformRole = PlatformRole.ADMIN,
    ): ResultActionsDsl =
        mockMvc.patch("/api/v1/admin/services/$appId/owner") {
            header(HttpHeaders.AUTHORIZATION, bearer(memberId, role))
            contentType = MediaType.APPLICATION_JSON
            content = """{"ownerId": $target}"""
        }

    /** "종류 수행자 설명" 목록 */
    private fun events(appId: Long): List<String?> =
        jdbcTemplate.queryForList(
            "SELECT event_type::text || ' ' || actor_id || ' ' || detail FROM lifecycle_event WHERE app_id = ? ORDER BY lifecycle_event_id",
            String::class.java,
            appId,
        )

    /** "제목 받는 사람" 목록 */
    private fun notifications(): List<String?> =
        jdbcTemplate.queryForList("SELECT title || ' ' || recipient_id FROM notification ORDER BY recipient_id", String::class.java)

    private fun bearer(
        memberId: Long,
        role: PlatformRole = PlatformRole.ADMIN,
    ) = TestPlatformJwts.bearer(memberId, setOf(role))

    private fun insertReturningId(
        sql: String,
        vararg args: Any?,
    ): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java, *args))

    private fun insertMember(
        role: String,
        name: String,
        status: String = "ACTIVE",
    ): Long =
        insertReturningId(
            "INSERT INTO member (name, sso_subject, email, role, status) " +
                "VALUES (?, ?, ?, ?::member_role, ?::member_status) RETURNING member_id",
            name,
            "sso-$name",
            "$name@example.com",
            role,
            status,
        )

    private fun insertApp(
        domain: String = "sales",
        status: String = "OPERATING",
        owner: Long = ownerId,
    ): Long =
        insertReturningId(
            "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, deploy_image_name) " +
                "VALUES (?, 'FE_BE'::app_type, 'DASHBOARD', ?, ?, ?::app_status, ?, ?) RETURNING app_id",
            "앱-$domain",
            owner,
            templateId,
            status,
            domain,
            "$domain:v1",
        )
}
