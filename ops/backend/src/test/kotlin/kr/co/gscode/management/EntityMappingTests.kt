package kr.co.gscode.management

import kr.co.gscode.management.app.domain.App
import kr.co.gscode.management.app.domain.AppCategory
import kr.co.gscode.management.app.domain.AppDataSource
import kr.co.gscode.management.app.domain.AppDataSourceId
import kr.co.gscode.management.app.domain.AppStatus
import kr.co.gscode.management.app.domain.AppType
import kr.co.gscode.management.datasource.domain.DataSource
import kr.co.gscode.management.datasource.domain.DataSourcePermission
import kr.co.gscode.management.datasource.domain.DataSourceTarget
import kr.co.gscode.management.health.domain.AppEnv
import kr.co.gscode.management.health.domain.AppHealth
import kr.co.gscode.management.health.domain.AppHealthId
import kr.co.gscode.management.health.domain.AppHealthStatus
import kr.co.gscode.management.lifecycle.domain.LifecycleEvent
import kr.co.gscode.management.lifecycle.domain.LifecycleEventType
import kr.co.gscode.management.member.domain.Member
import kr.co.gscode.management.member.domain.MemberRole
import kr.co.gscode.management.member.domain.MemberStatus
import kr.co.gscode.management.notification.domain.Notification
import kr.co.gscode.management.publish.domain.PublishRequest
import kr.co.gscode.management.publish.domain.PublishRequestDataSource
import kr.co.gscode.management.publish.domain.PublishRequestDataSourceId
import kr.co.gscode.management.publish.domain.PublishRequestStatus
import kr.co.gscode.management.template.domain.Template
import kr.co.gscode.management.template.domain.TemplateStatus
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager
import org.springframework.context.annotation.Import
import org.testcontainers.junit.jupiter.Testcontainers
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

// 엔티티와 공통 스키마 원본(common/db/schema.sql)이 맞는지(ddl-auto=validate) 확인하고, 저장한 값이 그대로 읽히는지 검사합니다.
// JPA만 띄우는 슬라이스 테스트라 OpsApplicationTests와 컨텍스트(컨테이너)를 따로 씁니다.
@Testcontainers(disabledWithoutDocker = true)
@Import(TestcontainersConfiguration::class)
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class EntityMappingTests {
    @Autowired
    lateinit var em: TestEntityManager

    @Test
    fun `회원을 저장하면 기본 역할·상태와 생성 시각이 채워진다`() {
        val member = save(member("1001"))

        val found = reload<Member>(member.id)
        assertEquals(MemberRole.DEVELOPER, found.role)
        assertEquals(MemberStatus.ACTIVE, found.status)
        assertNotNull(found.createdAt)
        assertNotNull(found.updatedAt)
    }

    @Test
    fun `템플릿 상태 ENUM이 그대로 읽힌다`() {
        val template = save(Template("기본 대시보드", "templates/dashboard", status = TemplateStatus.DEPRECATED))

        assertEquals(TemplateStatus.DEPRECATED, reload<Template>(template.id).status)
    }

    @Test
    fun `데이터 소스의 권한 배열과 저장소 종류가 그대로 읽힌다`() {
        val permissions = listOf(DataSourcePermission.READ, DataSourcePermission.PRIVATE_APP_TABLE)
        val dataSource = save(DataSource(DataSourceTarget.SHARED_RDBMS, permissions, "공용 DB", key = "sales_daily"))

        val found = reload<DataSource>(dataSource.id)
        assertEquals(DataSourceTarget.SHARED_RDBMS, found.target)
        assertEquals(permissions, found.permissions)
        assertEquals("sales_daily", found.key)
    }

    @Test
    fun `앱을 저장하면 기본 상태가 DEVELOPING이고 타입·담당자·템플릿을 다시 읽는다`() {
        val owner = save(member("1002"))
        val template = save(template())
        val app = save(App("매출 대시보드", "sales", AppType.FE_BE_DB, AppCategory.DASHBOARD, owner, template))

        val found = reload<App>(app.id)
        assertEquals(AppStatus.DEVELOPING, found.status)
        assertEquals(AppType.FE_BE_DB, found.type)
        assertEquals("1002", found.owner.employeeNo)
        assertEquals(template.id, found.template.id)
        assertNull(found.deployImageName)
        assertNotNull(found.createdAt)
    }

    @Test
    fun `앱 데이터 소스를 복합 키로 조회하고 권한 부여 시각을 읽는다`() {
        val app = app("1003", "inventory")
        val dataSource = save(dataSource("재고 테이블"))
        val grantedAt = OffsetDateTime.of(2026, 10, 20, 9, 0, 0, 0, ZoneOffset.ofHours(9))
        save(AppDataSource(app, dataSource, grantedAt))

        val found = reload<AppDataSource>(AppDataSourceId(requireNotNull(app.id), requireNotNull(dataSource.id)))
        assertEquals(grantedAt.toInstant(), found.grantedAt?.toInstant())
    }

    @Test
    fun `공개 요청을 저장하면 PENDING이고, 신청한 데이터 소스를 복합 키로 조회한다`() {
        val app = app("1004", "quality")
        val dataSource = save(dataSource("품질 테이블"))
        val request = save(PublishRequest(app, app.owner, "quality:1.0.0", "첫 공개"))
        save(PublishRequestDataSource(request, dataSource))

        val found = reload<PublishRequest>(request.id)
        assertEquals(PublishRequestStatus.PENDING, found.status)
        assertNull(found.reviewer)
        assertNotNull(found.createdAt)
        reload<PublishRequestDataSource>(PublishRequestDataSourceId(requireNotNull(request.id), requireNotNull(dataSource.id)))
    }

    @Test
    fun `알림을 저장하면 발송 시각이 DB 기본값으로 채워진다`() {
        val recipient = save(member("1005"))
        val notification = save(Notification(recipient, "[사용 확인] 매출 대시보드", "30일간 사용되지 않았습니다"))

        val found = reload<Notification>(notification.id)
        assertNotNull(found.createdAt)
        assertNull(found.checkedAt)
    }

    @Test
    fun `중지 이벤트를 저장하면 백업 키와 수행자를 다시 읽고 기록 시각이 채워진다`() {
        val app = app("1006", "stopped")
        val admin = save(Member("관리자", "sso-admin", "9001", "admin@example.com", role = MemberRole.ADMIN))
        val key = "backup/1/20261020003105.dump"
        val event = save(LifecycleEvent(app, LifecycleEventType.STOPPED, admin, "사유: 미사용", backupKey = key))

        val found = reload<LifecycleEvent>(event.id)
        assertEquals(LifecycleEventType.STOPPED, found.type)
        assertEquals("9001", found.actor?.employeeNo)
        assertEquals(key, found.backupKey)
        assertNull(found.respondUntil)
        assertNotNull(found.createdAt)
    }

    @Test
    fun `실패 이벤트는 실패 단계와 원인을 따로 저장한다`() {
        val app = app("1009", "failed")
        val event = save(LifecycleEvent(app, LifecycleEventType.STOP_FAILED, detail = "S3 업로드 실패", failedStep = "BACKUP"))

        val found = reload<LifecycleEvent>(event.id)
        assertEquals("BACKUP", found.failedStep)
        assertEquals("S3 업로드 실패", found.detail)
    }

    @Test
    fun `시스템이 남긴 알림 이벤트는 수행자 없이 응답 기한 날짜를 저장한다`() {
        val app = app("1007", "notified")
        val respondUntil = LocalDate.of(2026, 10, 27)
        val event = save(LifecycleEvent(app, LifecycleEventType.OWNER_NOTIFIED, respondUntil = respondUntil))

        val found = reload<LifecycleEvent>(event.id)
        assertNull(found.actor)
        assertEquals(respondUntil, found.respondUntil)
    }

    @Test
    fun `앱 헬스를 앱·환경 복합 키로 조회하고 기동 중 상태로 시작한다`() {
        val app = app("1008", "health")
        val startedAt = OffsetDateTime.of(2026, 10, 20, 9, 0, 0, 0, ZoneOffset.ofHours(9))
        save(AppHealth(app, AppEnv.PROD, startedAt))

        val found = reload<AppHealth>(AppHealthId(requireNotNull(app.id), AppEnv.PROD))
        assertEquals(AppEnv.PROD, found.env)
        assertEquals(AppHealthStatus.STARTING, found.health)
        assertEquals(0, found.consecutiveFailures)
        assertEquals(startedAt.toInstant(), found.startingSince?.toInstant())
        assertEquals(startedAt.toInstant(), found.changedAt.toInstant())
        assertEquals(false, found.alertSent)
    }

    private fun <T : Any> save(entity: T): T = requireNotNull(em.persistFlushFind(entity))

    /** 영속성 컨텍스트를 비우고 DB에서 다시 읽습니다. 없으면 테스트가 실패합니다. */
    private inline fun <reified T : Any> reload(id: Any?): T {
        em.clear()
        return requireNotNull(em.find(T::class.java, requireNotNull(id))) { "${T::class.simpleName}($id)이 없습니다" }
    }

    private fun member(employeeNo: String) = Member("회원$employeeNo", "sso-$employeeNo", employeeNo, "m$employeeNo@example.com")

    private fun template() = Template("템플릿", "templates/default")

    private fun dataSource(displayName: String) = DataSource(DataSourceTarget.ATHENA_TABLE, listOf(DataSourcePermission.READ), displayName)

    private fun app(
        employeeNo: String,
        domain: String,
    ) = save(App("앱-$domain", domain, AppType.FE_BE, AppCategory.ETC, save(member(employeeNo)), save(template())))
}
