package kr.co.gscode.management.lifecycle

import jakarta.persistence.EntityManager
import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.client.ServingMode
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.repository.AppRuntimeRepository
import kr.co.gscode.management.lifecycle.repository.LifecycleStateRepository
import kr.co.gscode.management.lifecycle.service.ArchiveProcedure
import kr.co.gscode.management.lifecycle.service.OperationExecutor
import kr.co.gscode.management.lifecycle.service.OperationResultRecorder
import kr.co.gscode.management.lifecycle.service.OperationStarter
import kr.co.gscode.management.notification.service.NotificationSender
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 보관 절차(기능 명세서 9.3.8, 9.3.11)를 실제 PostgreSQL과 가짜 배포 플랫폼으로 검증합니다.
 * 오늘은 2026-10-20(KST)로 고정하고, 실행기는 테스트마다 직접 만들어 동기로 실행합니다.
 */
class ArchiveProcedureIntegrationTests : OpsIntegrationTest() {
    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var operationStarter: OperationStarter

    @Autowired
    lateinit var lifecycleStateRepository: LifecycleStateRepository

    @Autowired
    lateinit var appRuntimeRepository: AppRuntimeRepository

    @Autowired
    lateinit var operationResultRecorder: OperationResultRecorder

    @Autowired
    lateinit var notificationSender: NotificationSender

    @Autowired
    lateinit var entityManager: EntityManager

    private val clock = Clock.fixed(Instant.parse("2026-10-20T01:00:00Z"), ZoneId.of("Asia/Seoul"))

    /** 배포 플랫폼 가짜가 받은 호출을 순서대로 남긴다. */
    private val calls = mutableListOf<String>()

    /** 이 문자열로 시작하는 호출은 실패시킨다(예: "delete PROD"). */
    private val failing = mutableSetOf<String>()
    private var adminId = 0L
    private var ownerId = 0L
    private var templateId = 0L
    private var appSeq = 0

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute(
            "TRUNCATE lifecycle_event, notification, publish_request_data_source, publish_request, app_data_source, data_source, app, " +
                "template, member RESTART IDENTITY CASCADE",
        )
        adminId = insertMember("ADMIN", "admin")
        ownerId = insertMember("DEVELOPER", "owner")
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
    }

    @Nested
    inner class Succeed {
        @Test
        fun `배포가 있는 환경마다 자원을 지우고 ARCHIVED가 된다`() {
            val appId = insertApp(dev = true, prod = true)

            archive(appId)

            assertEquals(listOf("delete DEV", "delete PROD"), calls)
            assertEquals(AppStatus.ARCHIVED, status(appId))
            assertEquals(Event("ARCHIVED", adminId), lastEvent(appId))
        }

        @Test
        fun `정적 앱도 같은 요청으로 정적 파일을 지운다`() {
            val appId = insertApp(type = "STATIC_WEBSITE", prod = true)

            archive(appId)

            assertEquals(listOf("delete PROD"), calls)
            assertEquals(AppStatus.ARCHIVED, status(appId))
        }

        @Test
        fun `배포가 없는 앱은 자원 제거 없이 ARCHIVED가 된다`() {
            val appId = insertApp()

            archive(appId)

            assertEquals(emptyList<String>(), calls)
            assertEquals(AppStatus.ARCHIVED, status(appId))
        }
    }

    @Nested
    inner class Fail {
        @Test
        fun `일부 환경만 지워지고 실패하면 지운 것은 두고 STOPPED로 실패한다`() {
            val appId = insertApp(dev = true, prod = true)
            failing += "delete PROD"

            archive(appId)

            assertEquals(listOf("delete DEV"), calls)
            assertEquals(Event("ARCHIVE_FAILED", adminId, "DELETE_RESOURCES", "배포 플랫폼에 자원 제거를 요청하지 못했습니다"), lastEvent(appId))
            assertNull(lifecycleStateRepository.findRunningOperation(appId))
            assertEquals(AppStatus.STOPPED, status(appId))
        }

        @Test
        fun `실패한 뒤 다시 보관하면 이미 지운 환경도 다시 요청해 이어서 지운다`() {
            val appId = insertApp(dev = true, prod = true)
            failing += "delete PROD"
            archive(appId)
            failing.clear()

            archive(appId)

            assertEquals(listOf("delete DEV", "delete DEV", "delete PROD"), calls)
            assertEquals(AppStatus.ARCHIVED, status(appId))
        }
    }

    /** 보관 결과 알림(9.3.8, 9.3.11). 성공은 담당자와 관리자, 실패는 관리자만 받는다. */
    @Nested
    inner class Notify {
        @Test
        fun `수동 보관이 끝나면 담당자와 관리자에게 관리자·사유·폐기 예정일을 알린다`() {
            val appId = insertApp(prod = true)

            archive(appId)

            assertEquals(listOf(adminId, ownerId), notices().map { it.recipientId }.sorted())
            assertTrue(notices().all { it.title == "[보관] app-1" })
            assertEquals(
                "관리자가 보관했습니다.\n보관한 관리자: admin\n사유: 미사용\n실행 자원을 비웠고, 데이터는 폐기 전까지 남습니다.\n" +
                    "폐기 예정일: 2026-12-19\n다시 쓰려면 관리자에게 복구를 요청하세요.",
                notices().first().content,
            )
        }

        @Test
        fun `자동 보관이 끝나면 중지 30일 경과로 보관했다고 알린다`() {
            val appId = insertApp(prod = true)

            archive(appId, actorId = null)

            assertEquals(Event("ARCHIVED", null), lastEvent(appId))
            assertEquals(listOf(adminId, ownerId), notices().map { it.recipientId }.sorted())
            assertTrue(notices().all { it.content.startsWith("중지 후 30일이 지나 자동으로 보관했습니다.\n") })
        }

        @Test
        fun `수동 보관이 실패하면 관리자에게만 다시 요청하라고 알린다`() {
            val appId = insertApp(prod = true)
            failing += "delete PROD"

            archive(appId)

            assertEquals(
                listOf(
                    Notice(
                        adminId,
                        "[보관 실패] app-1",
                        "실패 단계: 자원 제거\n원인: 배포 플랫폼에 자원 제거를 요청하지 못했습니다\n" +
                            "앱은 중지 상태로 남아 있습니다. 이미 자원을 지운 환경은 재시작할 수 없으니 보관을 다시 요청하세요.",
                    ),
                ),
                notices(),
            )
        }

        @Test
        fun `자동 보관이 실패하면 다음 정리 배치에서 다시 보관한다고 알린다`() {
            val appId = insertApp(prod = true)
            failing += "delete PROD"

            archive(appId, actorId = null)

            assertTrue(notices().single().content.endsWith("다음 정리 배치(00:30)에서 다시 보관합니다."))
        }
    }

    /** 배포 플랫폼 가짜. 호출을 "종류 환경" 문자열로 [calls]에 남긴다. 보관은 자원 제거만 쓴다. */
    private inner class RecordingDeployment : DeploymentRuntimeClient {
        override fun cancelReview(
            projectId: Long,
            reason: String,
            actorId: Long?,
        ) = error("보관은 심사 취소를 요청하지 않습니다")

        override fun switchServing(
            projectId: Long,
            env: AppEnv,
            mode: ServingMode,
        ) = error("보관은 서빙을 바꾸지 않습니다")

        override fun setExecution(
            projectId: Long,
            env: AppEnv,
            running: Boolean,
        ) = error("보관은 실행을 바꾸지 않습니다")

        override fun deleteResources(
            projectId: Long,
            env: AppEnv,
        ) {
            val call = "delete $env"
            if (failing.any(call::startsWith)) error("$call 실패")
            calls += call
        }

        override fun redeploy(
            projectId: Long,
            env: AppEnv,
        ) = error("보관은 재배포하지 않습니다")

        override fun deleteDataVolume(projectId: Long) = error("보관은 데이터 볼륨을 지우지 않습니다")

        override fun deleteConfig(projectId: Long) = error("보관은 앱 설정을 지우지 않습니다")

        override fun servingOf(projectId: Long): Map<AppEnv, ServingMode> = emptyMap()
    }

    /** [actorId]가 사유 "미사용"으로 보관을 시작하고 실행기를 한 번 돌린다. null이면 자동 보관. */
    private fun archive(
        appId: Long,
        actorId: Long? = adminId,
    ) {
        operationStarter.start(appId, Operation.ARCHIVE, actorId, "미사용")
        OperationExecutor(
            { true },
            lifecycleStateRepository,
            operationResultRecorder,
            listOf(ArchiveProcedure(RecordingDeployment(), appRuntimeRepository, notificationSender, entityManager, clock)),
            { it.run() },
            clock,
        ).poll()
    }

    private data class Event(
        val type: String,
        val actorId: Long?,
        val failedStep: String? = null,
        val detail: String? = null,
    )

    private data class Notice(
        val recipientId: Long,
        val title: String,
        val content: String,
    )

    private fun notices(): List<Notice> =
        jdbcTemplate.query(
            "SELECT recipient_id, title, content FROM notification ORDER BY notification_id",
            { rs, _ -> Notice(rs.getLong(1), rs.getString(2), rs.getString(3)) },
        )

    private fun status(appId: Long): AppStatus =
        AppStatus.valueOf(
            checkNotNull(jdbcTemplate.queryForObject("SELECT status::text FROM app WHERE app_id = ?", String::class.java, appId)),
        )

    /** 실패 기록 뒤에 다시 시작하면 시작 기록이 마지막이 되므로, 시작 기록이 아닌 마지막 기록을 읽는다. */
    private fun lastEvent(appId: Long): Event =
        jdbcTemplate.queryForObject(
            "SELECT event_type::text, actor_id, failed_step, detail FROM lifecycle_event " +
                "WHERE app_id = ? AND event_type <> 'ARCHIVE_STARTED' ORDER BY lifecycle_event_id DESC LIMIT 1",
            { rs, _ -> Event(rs.getString(1), rs.getLong(2).takeUnless { rs.wasNull() }, rs.getString(3), rs.getString(4)) },
            appId,
        )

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
            "sso-$name",
            "E-$name",
            "$name@example.com",
            role,
        )

    /** 중지된 앱을 만든다. */
    private fun insertApp(
        type: String = "FE_BE",
        dev: Boolean = false,
        prod: Boolean = false,
    ): Long {
        appSeq += 1
        val name = "app-$appSeq"
        return insertReturningId(
            "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, develop_image_name, deploy_image_name) " +
                "VALUES (?, ?::app_type, 'DASHBOARD', ?, ?, 'STOPPED', ?, ?, ?) RETURNING app_id",
            name,
            type,
            ownerId,
            templateId,
            name,
            if (dev) "img:dev" else null,
            if (prod) "img:prod" else null,
        )
    }
}
