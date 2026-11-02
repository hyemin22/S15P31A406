package kr.co.gscode.management.lifecycle

import kr.co.gscode.management.OpsIntegrationTest
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.app.repository.AppRepository
import kr.co.gscode.management.lifecycle.domain.BackupTarget
import kr.co.gscode.management.lifecycle.domain.LifecycleEvent
import kr.co.gscode.management.lifecycle.domain.LifecycleEventType
import kr.co.gscode.management.lifecycle.domain.LifecycleState
import kr.co.gscode.management.lifecycle.domain.Operation
import kr.co.gscode.management.lifecycle.domain.OperationStatus
import kr.co.gscode.management.lifecycle.domain.Stage
import kr.co.gscode.management.lifecycle.domain.StageCounts
import kr.co.gscode.management.lifecycle.service.AppLockResult
import kr.co.gscode.management.lifecycle.service.AppOperationLock
import kr.co.gscode.management.lifecycle.service.LifecycleEventRecorder
import kr.co.gscode.management.lifecycle.service.LifecycleStateService
import kr.co.gscode.management.member.repository.MemberRepository
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.IllegalTransactionStateException
import org.springframework.transaction.support.TransactionTemplate
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 파생 상태 판정(DB 함수 `ops_app_lifecycle`), 앱 행 잠금, 정리 기록을 실제 PostgreSQL로 검증합니다. 오늘은 2026-10-20(KST)로 고정합니다. */
class LifecycleIntegrationTests : OpsIntegrationTest() {
    @Autowired
    lateinit var jdbcTemplate: JdbcTemplate

    @Autowired
    lateinit var transactionTemplate: TransactionTemplate

    @Autowired
    lateinit var lifecycleStateService: LifecycleStateService

    @Autowired
    lateinit var appOperationLock: AppOperationLock

    @Autowired
    lateinit var lifecycleEventRecorder: LifecycleEventRecorder

    @Autowired
    lateinit var appRepository: AppRepository

    @Autowired
    lateinit var memberRepository: MemberRepository

    private var ownerId = 0L
    private var adminId = 0L
    private var templateId = 0L
    private var appSeq = 0

    @BeforeEach
    fun setUp() {
        jdbcTemplate.execute(
            "TRUNCATE lifecycle_event, publish_request_access_member, publish_request_access_department, " +
                "publish_request_data_source, publish_request, app_data_source, data_source, app, template, member " +
                "RESTART IDENTITY CASCADE",
        )
        ownerId = insertMember("DEVELOPER", "owner")
        adminId = insertMember("ADMIN", "admin")
        templateId =
            insertReturningId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'templates/fullstack') RETURNING template_id")
    }

    @Nested
    inner class Inactive {
        @Test
        fun `마지막 접속 후 23일이 지나면 미접속(중단 예고 대상)이고 감지일은 접속일 + 30일이다`() {
            val state = find(insertApp(lastAccessedAt = kst(9, 15)))

            assertTrue(state.inactive)
            assertEquals(Stage.INACTIVE, state.stage)
            assertEquals(date(10, 15), state.detectedOn)
            assertEquals(date(10, 8), state.enteredOn)
            assertNull(state.notifiedOn)
            assertNull(state.nextStageOn)
            assertFalse(state.autoStopTarget, "예고 전에는 감지일이 지나도 중단하지 않음")
        }

        @Test
        fun `접속 기록이 없으면 생성일을 기준으로 판정한다`() {
            assertEquals(date(10, 1), find(insertApp(createdAt = kst(9, 1))).detectedOn)
        }

        @Test
        fun `감지일 7일 전이 오늘이면 미접속이고, 8일 전이면 아직 아니다`() {
            assertTrue(find(insertApp(lastAccessedAt = kst(9, 27))).inactive)
            assertFalse(find(insertApp(lastAccessedAt = kst(9, 28))).inactive)
        }

        @Test
        fun `연장한 만료일이 감지일보다 늦으면 비활성이 아니다`() {
            assertFalse(find(insertApp(lastAccessedAt = kst(9, 1), expiresAt = kst(11, 30))).inactive)
        }

        @Test
        fun `중지된 앱은 비활성 판정을 하지 않는다`() {
            assertFalse(find(insertApp(status = AppStatus.STOPPED, lastAccessedAt = kst(8, 1))).inactive)
        }
    }

    @Nested
    inner class Reviewing {
        @Test
        fun `승인 대기 공개 요청이 있으면 심사 중이고 비활성에서 빠진다`() {
            val appId = insertApp(lastAccessedAt = kst(8, 1))
            insertReview(appId, "PENDING", createdAt = kst(10, 1))

            val state = find(appId)

            assertTrue(state.reviewing)
            assertFalse(state.inactive)
        }

        @Test
        fun `보완 요청 후 30일 이내면 심사 중이고, 지나면 아니다`() {
            val recent = insertApp(lastAccessedAt = kst(8, 1))
            insertReview(recent, "CHANGE_REQUIRED", createdAt = kst(9, 20), closedAt = kst(9, 20))
            val old = insertApp(lastAccessedAt = kst(8, 1))
            insertReview(old, "CHANGE_REQUIRED", createdAt = kst(9, 19), closedAt = kst(9, 19))

            assertTrue(find(recent).reviewing)
            assertFalse(find(old).reviewing)
            assertTrue(find(old).inactive)
        }

        @Test
        fun `가장 최근 요청이 승인이면 그 전의 보완 요청은 보지 않는다`() {
            val appId = insertApp(status = AppStatus.OPERATING, lastAccessedAt = kst(10, 18))
            insertReview(appId, "CHANGE_REQUIRED", createdAt = kst(10, 5), closedAt = kst(10, 6))
            insertReview(appId, "APPROVED", createdAt = kst(10, 10), closedAt = kst(10, 11))

            assertFalse(find(appId).reviewing)
        }

        @Test
        fun `승인 뒤 앱 DB 전환 중이면 심사 중이고, 전환이 실패하면 심사가 끝난다`() {
            val promoting = insertApp(status = AppStatus.OPERATING, lastAccessedAt = kst(8, 1))
            insertPromotion(promoting, "PROMOTING")
            val failed = insertApp(status = AppStatus.OPERATING, lastAccessedAt = kst(8, 1))
            insertPromotion(failed, "PROMOTION_FAILED")

            assertTrue(find(promoting).reviewing)
            assertFalse(find(promoting).inactive)
            assertFalse(find(failed).reviewing)
        }
    }

    @Nested
    inner class OwnerNotice {
        @Test
        fun `알림을 보냈으면 알림일·응답 기한이 채워지고 기한이 오늘이면 자동 중지 대상이다`() {
            val state = find(notifiedApp())

            assertEquals(date(10, 13), state.notifiedOn)
            assertEquals(date(10, 20), state.respondUntil)
            assertEquals(date(10, 20), state.nextStageOn)
            assertEquals(0, state.daysLeft(TODAY))
            assertTrue(state.autoStopTarget)
        }

        @Test
        fun `예고 7일 뒤와 감지일 중 늦은 날에 자동 중단한다`() {
            // 감지일(10/1)이 지난 뒤 늦게 예고했으면 예고 7일 뒤(10/22)까지 기다린다.
            val late = find(notifiedApp(notifiedAt = kst(10, 15), respondUntil = date(10, 22)))
            assertEquals(date(10, 22), late.nextStageOn)
            assertFalse(late.autoStopTarget)
            // 이전 정책의 응답 기한이 감지일보다 빨라도 감지일(10/25) 전에는 중단하지 않는다.
            val early = insertApp(lastAccessedAt = kst(9, 25))
            insertEvent(early, LifecycleEventType.OWNER_NOTIFIED, kst(10, 18), respondUntil = date(10, 20))
            assertEquals(date(10, 25), find(early).nextStageOn)
            assertFalse(find(early).autoStopTarget)
        }

        @Test
        fun `알림 뒤에 접속했으면 그 알림은 무효다`() {
            val appId = insertApp(lastAccessedAt = kst(9, 20))
            insertEvent(appId, LifecycleEventType.OWNER_NOTIFIED, kst(9, 10), respondUntil = date(9, 17))

            val state = find(appId)

            assertTrue(state.inactive)
            assertNull(state.notifiedOn)
            assertFalse(state.autoStopTarget, "새로 예고하고 7일 뒤에 중단함")
        }

        @Test
        fun `알림 뒤에 연장·재시작·복구 기록이 있으면 그 알림은 무효다`() {
            for (type in listOf(LifecycleEventType.EXTENDED, LifecycleEventType.RESTARTED, LifecycleEventType.RESTORED)) {
                val appId = notifiedApp()
                insertEvent(appId, type, kst(10, 14), actorId = adminId)

                assertNull(find(appId).notifiedOn, "$type 뒤에도 알림이 유효함")
            }
        }

        @Test
        fun `알림 뒤 관리자 알림을 보냈는지 알려 준다`() {
            val appId = notifiedApp()
            insertEvent(appId, LifecycleEventType.ADMIN_NOTIFIED, kst(10, 16))

            assertTrue(find(appId).adminNotified)
        }

        @Test
        fun `같은 알림에 대한 자동 중지가 3번 실패하면 자동 재시도를 멈춘다`() {
            val appId = notifiedApp(notifiedAt = kst(10, 10), respondUntil = date(10, 17))
            insertStopFailure(appId, kst(10, 17))
            insertStopFailure(appId, kst(10, 18))
            insertStopFailure(appId, kst(10, 19), actorId = adminId)
            assertFalse(find(appId).autoStopHalted, "관리자의 수동 중지 실패는 세지 않음")

            insertStopFailure(appId, kst(10, 20))
            assertTrue(find(appId).autoStopHalted)
        }
    }

    @Nested
    inner class OperationAndStage {
        @Test
        fun `시작 기록만 있으면 진행 중이고 관리자도 동작할 수 없다`() {
            val appId = insertApp()
            insertEvent(appId, LifecycleEventType.STOP_STARTED, kst(10, 20), actorId = adminId)

            val state = find(appId)

            assertEquals(Operation.STOP, state.currentOperation?.operation)
            assertEquals(adminId, state.currentOperation?.actorId)
            assertNull(state.lastOperation)
        }

        @Test
        fun `실패로 끝난 작업은 진행 중이 아니고 직전 작업에 실패 단계와 원인이 남는다`() {
            val appId = insertApp()
            insertStopFailure(appId, kst(10, 20), actorId = adminId)

            val state = find(appId)

            assertNull(state.currentOperation)
            assertEquals(Operation.STOP, state.lastOperation?.operation)
            assertEquals(OperationStatus.FAILED, state.lastOperation?.status)
            assertEquals("BACKUP", state.lastOperation?.failedStep)
            assertEquals("S3 업로드 실패", state.lastOperation?.detail)
        }

        @Test
        fun `중지된 앱은 중지일 + 30일에 보관 예정이고 최근 백업을 알려 준다`() {
            val appId = insertApp(status = AppStatus.STOPPED)
            insertEvent(appId, LifecycleEventType.STOP_STARTED, kst(10, 19))
            insertEvent(appId, LifecycleEventType.STOPPED, kst(10, 19), backupKey = "backup/1/20261019003105.dump")

            val state = find(appId)

            assertEquals(Stage.STOPPED, state.stage)
            assertEquals(date(10, 19), state.enteredOn)
            assertEquals(LocalDate.of(2027, 1, 17), state.nextStageOn)
            assertEquals("backup/1/20261019003105.dump", state.latestBackup?.key)
            assertEquals(OperationStatus.SUCCEEDED, state.lastOperation?.status)
        }

        @Test
        fun `중단 중에 확인용 배포를 하면 삭제 예정일과 삭제 예고를 그날 기준으로 미룬다`() {
            // 10/19에 중단했고 중단 전 마지막 접속은 10/18입니다. 중단 전 접속은 기준일을 바꾸지 않습니다.
            val appId = insertApp(status = AppStatus.STOPPED, lastAccessedAt = kst(10, 18))
            insertEvent(appId, LifecycleEventType.STOPPED, kst(10, 19))
            assertEquals(LocalDate.of(2027, 1, 17), find(appId).nextStageOn)

            // 배포 플랫폼이 중단 중 확인용 배포 요청을 마지막 사용 일시로 남깁니다(S15P31A406-399).
            jdbcTemplate.update("UPDATE app SET last_accessed_at = ? WHERE app_id = ?", kst(10, 25), appId)

            val state = find(appId)
            assertEquals(date(10, 19), state.enteredOn)
            assertEquals(LocalDate.of(2027, 1, 23), state.nextStageOn)
            assertFalse(state.disposeNoticeDue)
        }

        @Test
        fun `2단계 전에 보관된 앱은 중지일 + 30일, 폐기는 폐기일 + 90일이 다음 단계다`() {
            val archived = insertApp(status = AppStatus.ARCHIVED)
            insertEvent(archived, LifecycleEventType.STOPPED, kst(10, 31))
            insertEvent(archived, LifecycleEventType.ARCHIVED, kst(11, 30))
            val disposed = insertApp(status = AppStatus.DISPOSED)
            insertEvent(disposed, LifecycleEventType.DISPOSED, kst(10, 1))

            assertEquals(LocalDate.of(2027, 1, 29), find(archived).nextStageOn)
            assertEquals(date(12, 30), find(disposed).nextStageOn)
        }

        @Test
        fun `KST 자정 직후의 기록은 KST 날짜로 센다`() {
            val appId = insertApp(status = AppStatus.STOPPED)
            insertEvent(appId, LifecycleEventType.STOPPED, OffsetDateTime.of(2026, 10, 19, 15, 30, 0, 0, ZoneOffset.UTC))

            assertEquals(date(10, 20), find(appId).enteredOn)
        }

        @Test
        fun `여러 앱을 한 번에 조회하고 없는 ID는 빠진다`() {
            val first = insertApp()
            val second = insertApp()

            assertEquals(setOf(first, second), lifecycleStateService.findAll(listOf(first, second, 999), TODAY).keys)
        }
    }

    @Nested
    inner class BackupTargetOf {
        @Test
        fun `FE_BE_DB의 pod 안 DB는 볼륨이 없어 중지 때 사라지므로 백업 대상이 없다`() {
            assertEquals(BackupTarget.NONE, find(insertApp(type = "FE_BE_DB")).backupTarget)
        }

        @Test
        fun `테이블명이 있는 공용 DB 앱 전용 테이블 권한만 그 테이블을 백업한다`() {
            val withTable = insertApp(type = "FE_BE")
            linkDataSource(withTable, "SHARED_RDBMS", "READ", "PRIVATE_APP_TABLE", key = "app_data.sales")
            val keyless = insertApp(type = "FE_BE")
            linkDataSource(keyless, "SHARED_RDBMS", "PRIVATE_APP_TABLE")
            val readOnly = insertApp(type = "FE_BE")
            linkDataSource(readOnly, "SHARED_RDBMS", "READ", key = "app_data.shared")

            assertEquals(BackupTarget.SHARED_DB_TABLES, find(withTable).backupTarget)
            assertEquals(BackupTarget.NONE, find(keyless).backupTarget)
            assertEquals(BackupTarget.NONE, find(readOnly).backupTarget)
        }

        @Test
        fun `앱 전용 DB 데이터 소스와 공개 DB가 있으면 그 공개 DB를 백업한다`() {
            val published = insertApp(type = "FE_BE")
            linkDataSource(published, "SHARED_RDBMS", "PRIVATE_APP_TABLE")
            insertAppDatabase(published, "PROD", "ACTIVE")
            val testOnly = insertApp(type = "FE_BE")
            linkDataSource(testOnly, "SHARED_RDBMS", "PRIVATE_APP_TABLE")
            insertAppDatabase(testOnly, "DEV", "ACTIVE")
            insertAppDatabase(testOnly, "PROD", "CREATING")

            assertEquals(BackupTarget.APP_DB, find(published).backupTarget)
            // 공개 DB가 없으면 이전 판정이고, 테이블명이 없는 앱 전용 테이블은 백업할 데이터가 없습니다(0011).
            assertEquals(BackupTarget.APP_DB, find(testOnly).backupTarget)
        }

        @Test
        fun `앱 데이터가 없는 타입은 백업하지 않는다`() {
            assertEquals(BackupTarget.NONE, find(insertApp(type = "STATIC_WEBSITE")).backupTarget)
            assertEquals(BackupTarget.NONE, find(insertApp(type = "FE_ONLY")).backupTarget)
        }
    }

    @Nested
    inner class StageCount {
        @Test
        fun `단계별 앱 수를 세고 폐기된 앱은 전체에서 뺀다`() {
            insertApp(status = AppStatus.OPERATING, lastAccessedAt = kst(10, 18))
            insertReview(insertApp(lastAccessedAt = kst(8, 1)), "PENDING", createdAt = kst(10, 15))
            insertApp(status = AppStatus.OPERATING, lastAccessedAt = kst(8, 1))
            insertApp(status = AppStatus.STOPPED)
            insertApp(status = AppStatus.ARCHIVED)
            insertApp(status = AppStatus.DISPOSED)

            assertEquals(
                StageCounts(total = 5, running = 2, runningReviewing = 1, inactive = 1, stopped = 1, archived = 1),
                lifecycleStateService.countStages(TODAY),
            )
        }
    }

    @Nested
    inner class AppLock {
        @Test
        fun `진행 중인 작업이 없으면 잠금을 얻고 상태를 돌려준다`() {
            val appId = insertApp(status = AppStatus.OPERATING)

            assertEquals(AppLockResult.Acquired(AppStatus.OPERATING), inTransaction { appOperationLock.lock(appId) })
        }

        @Test
        fun `진행 중인 작업이 있으면 그 작업을 알려 준다`() {
            val appId = insertApp(status = AppStatus.OPERATING)
            insertEvent(appId, LifecycleEventType.STOP_STARTED, kst(10, 20))

            assertEquals(AppLockResult.Busy(AppStatus.OPERATING, Operation.STOP), inTransaction { appOperationLock.lock(appId) })
        }

        @Test
        fun `앱이 없으면 NotFound다`() {
            assertEquals(AppLockResult.NotFound, inTransaction { appOperationLock.lock(999) })
        }

        @Test
        fun `트랜잭션 밖에서는 잠글 수 없다`() {
            val appId = insertApp()

            assertFailsWith<IllegalTransactionStateException> { appOperationLock.lock(appId) }
        }

        @Test
        fun `배포 플랫폼이 쓰는 진행 중 작업 함수는 마지막 작업 기록만 본다`() {
            val appId = insertApp()
            insertEvent(appId, LifecycleEventType.RESTART_STARTED, kst(10, 19))
            insertEvent(appId, LifecycleEventType.OWNER_CHANGED, kst(10, 19), actorId = adminId)
            assertEquals("RESTART", currentOperation(appId))

            insertEvent(appId, LifecycleEventType.RESTARTED, kst(10, 19))
            assertNull(currentOperation(appId))
        }
    }

    @Nested
    inner class EventRecord {
        @Test
        fun `기록하면 ID와 기록 일시가 채워진다`() {
            val appId = insertApp()

            val saved =
                inTransaction {
                    lifecycleEventRecorder.record(
                        LifecycleEvent(
                            app = appRepository.getReferenceById(appId),
                            type = LifecycleEventType.STOP_STARTED,
                            actor = memberRepository.getReferenceById(adminId),
                            detail = "사유: 미사용",
                        ),
                    )
                }

            assertNotNull(saved.id)
            assertNotNull(saved.createdAt)
        }

        @Test
        fun `기록은 수정하거나 삭제할 수 없다`() {
            insertEvent(insertApp(), LifecycleEventType.EXTENDED, kst(10, 20), actorId = adminId)

            assertFailsWith<DataAccessException> { jdbcTemplate.update("UPDATE lifecycle_event SET detail = '변경'") }
            assertFailsWith<DataAccessException> { jdbcTemplate.update("DELETE FROM lifecycle_event") }
        }
    }

    private fun find(appId: Long): LifecycleState = checkNotNull(lifecycleStateService.find(appId, TODAY))

    private fun currentOperation(appId: Long): String? =
        jdbcTemplate.queryForObject("SELECT ops_app_current_operation(?)", String::class.java, appId)

    private fun <T : Any> inTransaction(block: () -> T): T = checkNotNull(transactionTemplate.execute { block() })

    private fun insertReturningId(
        sql: String,
        vararg args: Any?,
    ): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java, *args))

    private fun insertMember(
        role: String,
        name: String,
    ): Long =
        insertReturningId(
            "INSERT INTO member (name, sso_subject, email, role) VALUES (?, ?, ?, ?::member_role) RETURNING member_id",
            name,
            "sso-$name",
            "$name@example.com",
            role,
        )

    private fun insertApp(
        status: AppStatus = AppStatus.DEVELOPING,
        type: String = "FE_BE",
        lastAccessedAt: OffsetDateTime? = null,
        expiresAt: OffsetDateTime? = null,
        createdAt: OffsetDateTime = kst(10, 1),
    ): Long {
        appSeq += 1
        return insertReturningId(
            "INSERT INTO app (name, type, category, owner_id, template_id, status, domain, last_accessed_at, expires_at, created_at) " +
                "VALUES (?, ?::app_type, 'DASHBOARD', ?, ?, ?::app_status, ?, ?, ?, ?) RETURNING app_id",
            "app-$appSeq",
            type,
            ownerId,
            templateId,
            status.name,
            "app-$appSeq",
            lastAccessedAt,
            expiresAt,
            createdAt,
        )
    }

    /** 9/1 이후 접속이 없어 비활성이 되었고, [notifiedAt]에 현업자 알림을 받은 앱. */
    private fun notifiedApp(
        notifiedAt: OffsetDateTime = kst(10, 13),
        respondUntil: LocalDate = date(10, 20),
    ): Long {
        val appId = insertApp(lastAccessedAt = kst(9, 1))
        insertEvent(appId, LifecycleEventType.OWNER_NOTIFIED, notifiedAt, respondUntil = respondUntil)
        return appId
    }

    /** 백업 단계에서 실패한 중지 작업 한 번. [actorId]가 null이면 자동 중지. */
    private fun insertStopFailure(
        appId: Long,
        at: OffsetDateTime,
        actorId: Long? = null,
    ) {
        insertEvent(appId, LifecycleEventType.STOP_STARTED, at, actorId = actorId)
        insertEvent(appId, LifecycleEventType.STOP_FAILED, at, actorId = actorId, failedStep = "BACKUP", detail = "S3 업로드 실패")
    }

    private fun linkDataSource(
        appId: Long,
        target: String,
        vararg permissions: String,
        key: String? = null,
    ) {
        val dataSourceId =
            insertReturningId(
                "INSERT INTO data_source (target, key, permission, display_name) " +
                    "VALUES (?::data_source_target, ?, string_to_array(?, ',')::data_source_permission[], ?) RETURNING data_source_id",
                target,
                key,
                permissions.joinToString(","),
                "데이터 소스-$appId",
            )
        jdbcTemplate.update("INSERT INTO app_data_source (app_id, data_source_id) VALUES (?, ?)", appId, dataSourceId)
    }

    private fun insertReview(
        appId: Long,
        status: String,
        createdAt: OffsetDateTime,
        closedAt: OffsetDateTime? = null,
    ) {
        jdbcTemplate.update(
            "INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, created_at, closed_at) " +
                "VALUES (?, ?, 'img', '변경', ?::publish_request_status, ?, ?)",
            appId,
            ownerId,
            status,
            createdAt,
            closedAt,
        )
    }

    private fun insertPromotion(
        appId: Long,
        status: String,
    ) {
        jdbcTemplate.update(
            "INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, created_at, closed_at, " +
                "promotion_step, promotion_step_at, promotion_error) " +
                "VALUES (?, ?, 'img', '변경', ?::publish_request_status, ?, ?, 'MIGRATE', ?, ?)",
            appId,
            ownerId,
            status,
            kst(10, 10),
            kst(10, 11),
            kst(10, 11),
            if (status == "PROMOTION_FAILED") "마이그레이션 실패" else null,
        )
    }

    private fun insertAppDatabase(
        appId: Long,
        env: String,
        status: String,
    ) {
        jdbcTemplate.update(
            "INSERT INTO app_database (app_id, env, status) VALUES (?, ?::app_env, ?::app_database_status)",
            appId,
            env,
            status,
        )
    }

    private fun insertEvent(
        appId: Long,
        type: LifecycleEventType,
        at: OffsetDateTime,
        actorId: Long? = null,
        respondUntil: LocalDate? = null,
        failedStep: String? = null,
        detail: String? = null,
        backupKey: String? = null,
    ) {
        jdbcTemplate.update(
            "INSERT INTO lifecycle_event (app_id, event_type, actor_id, respond_until, failed_step, detail, backup_key, created_at) " +
                "VALUES (?, ?::lifecycle_event_type, ?, ?, ?, ?, ?, ?)",
            appId,
            type.name,
            actorId,
            respondUntil,
            failedStep,
            detail,
            backupKey,
            at,
        )
    }

    /** 2026년 KST 오전 10시. */
    private fun kst(
        month: Int,
        day: Int,
    ): OffsetDateTime = OffsetDateTime.of(2026, month, day, 10, 0, 0, 0, ZoneOffset.ofHours(9))

    private fun date(
        month: Int,
        day: Int,
    ): LocalDate = LocalDate.of(2026, month, day)

    private companion object {
        val TODAY: LocalDate = LocalDate.of(2026, 10, 20)
    }
}
