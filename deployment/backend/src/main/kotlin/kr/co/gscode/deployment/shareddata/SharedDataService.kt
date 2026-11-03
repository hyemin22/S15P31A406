package kr.co.gscode.deployment.shareddata

import jakarta.annotation.PreDestroy
import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.appdb.SharedDataGrants
import kr.co.gscode.deployment.appdb.SharedTablePrivilege
import kr.co.gscode.deployment.datasource.domain.DataSource
import kr.co.gscode.deployment.datasource.domain.DataSourcePermission
import kr.co.gscode.deployment.datasource.domain.DataSourceTarget
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.ReleaseSharedData
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppType
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.event.TransactionalEventListener
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** 앱의 공용 데이터 권한이 바뀌었습니다. 트랜잭션이 커밋된 뒤 [SharedDataService]가 실제 DB 권한을 다시 맞춥니다. */
data class SharedDataChanged(
    val appId: Long,
)

/**
 * 공용 데이터 DB(회사 데이터)의 테이블을 데이터 소스로 앱에 연결합니다([ADR 0040](docs/wiki/02-architecture/adr/0040-shared-data-database.md)).
 *
 * - 대상 데이터 소스: 공용 PostgreSQL(`SHARED_RDBMS`)이고 테이블명(`key`)이 있으며 「앱 전용 DB」 권한이 없는 것입니다.
 *   세부 권한 읽기·생성·수정·삭제가 `SELECT`·`INSERT`·`UPDATE`·`DELETE`가 됩니다.
 * - 권한은 공개 요청이 승인된(`app_data_source.granted_at`이 있는) 데이터 소스만, 공개 제한 계정 `app-<앱 ID>.prod-rw`에만 줍니다.
 *   확인용 pod(심사 전 코드)는 공용 데이터에 접속하지 못합니다(사용자 결정 2026-11-03).
 * - 백엔드가 있는 앱(`FE_BE`)만 씁니다. 앱 전용 DB를 켜지 않은 앱도 쓸 수 있고, 그때도 앱 DB 역할·접속 수단을 함께 만듭니다.
 * - 승인 때 바로 맞추고, [RECONCILE_INTERVAL]마다 모든 앱을 다시 맞춥니다. 운영 관리의 권한 회수·재부여(`granted_at`),
 *   관리자의 데이터 소스 권한 수정, 실패한 공개 승인 전환이 이 주기 안에 실제 DB 권한에 반영됩니다. 전환 중(PROMOTING)인 앱은 건너뜁니다.
 * - 앱 DB 기능이 꺼져 있거나 공용 데이터 DB 이름을 설정하지 않으면 아무것도 하지 않습니다(데이터 소스는 지금처럼 등록·심사만 됨).
 */
@Service
class SharedDataService(
    private val appDatabaseService: AppDatabaseService,
    private val deployManifestService: DeployManifestService,
    private val jdbcTemplate: JdbcTemplate,
    private val eventPublisher: ApplicationEventPublisher,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val scheduler: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { Thread(it, "shared-data-reconcile").apply { isDaemon = true } }

    private val grants: SharedDataGrants? get() = appDatabaseService.sharedData

    val isEnabled: Boolean get() = grants != null

    /** release에 적을 공용 데이터 DB입니다. 기능이 꺼져 있으면 null입니다. */
    val releaseValue: ReleaseSharedData? get() = grants?.let { ReleaseSharedData(it.database) }

    /** [app]이 [dataSources]로 공용 데이터를 쓰는지입니다. 기능이 꺼져 있거나 백엔드가 없는 앱이면 false입니다. */
    fun uses(
        app: App,
        dataSources: Collection<DataSource>,
    ): Boolean = isEnabled && app.type == AppType.FE_BE && tables(dataSources).isNotEmpty()

    /**
     * 공용 데이터 DB 스키마 `public`에 [table]이 있는지입니다. 기능이 꺼져 있으면 확인하지 않고 null입니다.
     * 서버에 접속하지 못하면 ERR-COMMON-07입니다.
     */
    fun tableExists(table: String): Boolean? {
        val grants = grants ?: return null
        return external("공용 데이터 DB 테이블 확인") { grants.tableExists(table) }
    }

    /**
     * 공개 승인 전에 [dataSources]대로 공개 제한 계정을 준비하고 권한을 맞춥니다. 역할·pod 접속 수단(Pod Identity 연결, 로컬 Secret)은
     * 앱 DB와 같은 것을 씁니다. pod가 새 값으로 뜨기 전에 불러야 합니다. 공용 데이터를 쓰지 않으면 아무것도 하지 않습니다.
     * 실패하면 ERR-COMMON-07이고 부르는 쪽의 승인이 되돌려집니다. 이미 맞춘 권한은 다음 정리에서 승인 상태대로 돌아갑니다.
     */
    fun prepare(
        app: App,
        dataSources: Collection<DataSource>,
    ) {
        if (!uses(app, dataSources)) return
        val appId = checkNotNull(app.id)
        external("공용 데이터 권한 준비") {
            appDatabaseService.prepareApp(appId)
            checkNotNull(grants).sync(appId, tables(dataSources))
        }
    }

    /**
     * 앱 DB 전환이 없는 공개 승인(APR-03)에서 부릅니다. 호출하는 쪽이 앱 행을 잠그고, 앱의 데이터 소스를 승인한 것으로 맞춘 뒤 부릅니다.
     * 승인된 데이터 소스에 공용 데이터가 있으면 계정·권한을 준비하고 공개 release에 `sharedData`를 커밋합니다. 없으면 권한을 거두고 값을 지웁니다.
     * 커밋된 뒤 다시 한 번 실제 권한을 맞춥니다([SharedDataChanged]).
     */
    fun applyToProd(app: App) {
        if (!isEnabled || app.type != AppType.FE_BE) return
        val granted = app.dataSources.filter { it.grantedAt != null }.map { it.dataSource }
        if (uses(app, granted)) {
            prepare(app, granted)
            deployManifestService.setProdSharedData(app, releaseValue)
        } else {
            deployManifestService.setProdSharedData(app, null)
        }
        eventPublisher.publishEvent(SharedDataChanged(checkNotNull(app.id)))
    }

    @TransactionalEventListener(fallbackExecution = true)
    fun onChanged(event: SharedDataChanged) {
        quietly(event.appId) { syncGranted(event.appId) }
    }

    /**
     * 앱의 공용 데이터 권한을 승인 상태(`granted_at`이 있는 데이터 소스)대로 맞춥니다. 받을 권한이 있는데 역할이 없으면
     * (중단 삭제로 역할을 지운 뒤 다시 운영 등) 역할·접속 수단부터 만듭니다. 전환 중인 앱은 건너뜁니다.
     */
    fun syncGranted(appId: Long) {
        val grants = grants ?: return
        if (isPromoting(appId)) return
        val desired = grantedTables(appId)
        if (desired.isNotEmpty() && !hasRole(appId)) appDatabaseService.prepareApp(appId)
        grants.sync(appId, desired)
    }

    /** 모든 앱의 공용 데이터 권한을 다시 맞춥니다. 받을 권한이 있는 앱과 권한이 남아 있는 앱을 함께 봅니다. */
    fun reconcile() {
        val grants = grants ?: return
        val appIds = grantedAppIds() + grants.grantedAppIds()
        appIds.sorted().forEach { appId -> quietly(appId) { syncGranted(appId) } }
    }

    @EventListener(ApplicationReadyEvent::class)
    fun start() {
        if (!isEnabled) return
        scheduler.scheduleWithFixedDelay(
            { runCatching { reconcile() }.onFailure { log.warn("공용 데이터 권한을 정리하지 못했습니다.", it) } },
            RECONCILE_INTERVAL.toSeconds(),
            RECONCILE_INTERVAL.toSeconds(),
            TimeUnit.SECONDS,
        )
        log.info("공용 데이터 권한 정리를 시작합니다. interval={}", RECONCILE_INTERVAL)
    }

    @PreDestroy
    fun shutdown() {
        scheduler.shutdownNow()
    }

    private fun grantedTables(appId: Long): Map<String, Set<SharedTablePrivilege>> =
        jdbcTemplate
            .query(
                """
                SELECT ds.key, ds.permission::text[] AS permission
                  FROM app_data_source ads
                  JOIN data_source ds ON ds.data_source_id = ads.data_source_id
                  JOIN app a ON a.app_id = ads.app_id
                 WHERE ads.app_id = ? AND ads.granted_at IS NOT NULL AND a.type = 'FE_BE'
                   AND ds.target = 'SHARED_RDBMS' AND ds.key IS NOT NULL AND NOT ('PRIVATE_APP_TABLE' = ANY (ds.permission))
                """.trimIndent(),
                { rs, _ ->
                    val permissions = (rs.getArray("permission").array as Array<*>).map { DataSourcePermission.valueOf(it.toString()) }
                    rs.getString("key") to privileges(permissions)
                },
                appId,
            ).groupBy({ it.first }, { it.second })
            .mapValues { (_, values) -> values.flatten().toSet() }
            .filterValues { it.isNotEmpty() }

    private fun grantedAppIds(): Set<Long> =
        jdbcTemplate
            .queryForList(
                """
                SELECT DISTINCT ads.app_id
                  FROM app_data_source ads
                  JOIN data_source ds ON ds.data_source_id = ads.data_source_id
                 WHERE ads.granted_at IS NOT NULL AND ds.target = 'SHARED_RDBMS' AND ds.key IS NOT NULL
                """.trimIndent(),
                Long::class.java,
            ).filterNotNull()
            .toSet()

    private fun isPromoting(appId: Long): Boolean =
        jdbcTemplate.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM publish_request WHERE app_id = ? AND status = 'PROMOTING')",
            Boolean::class.java,
            appId,
        ) == true

    private fun hasRole(appId: Long): Boolean =
        jdbcTemplate.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = ?)",
            Boolean::class.java,
            SharedDataGrants.role(appId),
        ) == true

    private fun <T> external(
        action: String,
        block: () -> T,
    ): T =
        try {
            block()
        } catch (e: BusinessException) {
            throw e
        } catch (e: Exception) {
            log.warn("{}에 실패했습니다.", action, e)
            throw BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
        }

    private fun quietly(
        appId: Long,
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (e: Exception) {
            log.warn("공용 데이터 권한을 맞추지 못했습니다. 다음 정리에서 다시 합니다. appId={}", appId, e)
        }
    }

    companion object {
        val RECONCILE_INTERVAL: Duration = Duration.ofMinutes(1)

        /** 데이터 소스 세부 권한을 테이블 권한으로 바꿉니다. 「앱 전용 DB」는 공용 데이터 권한이 아닙니다. */
        fun privileges(permissions: Collection<DataSourcePermission>): Set<SharedTablePrivilege> =
            permissions
                .mapNotNull {
                    when (it) {
                        DataSourcePermission.READ -> SharedTablePrivilege.SELECT
                        DataSourcePermission.CREATE -> SharedTablePrivilege.INSERT
                        DataSourcePermission.UPDATE -> SharedTablePrivilege.UPDATE
                        DataSourcePermission.DELETE -> SharedTablePrivilege.DELETE
                        DataSourcePermission.PRIVATE_APP_TABLE -> null
                    }
                }.toSet()

        /** 공용 데이터 데이터 소스인지입니다. 테이블명이 있는 공용 PostgreSQL이고 「앱 전용 DB」 권한이 섞이지 않아야 합니다. */
        fun isSharedData(dataSource: DataSource): Boolean =
            dataSource.target == DataSourceTarget.SHARED_RDBMS &&
                dataSource.key != null &&
                DataSourcePermission.PRIVATE_APP_TABLE !in dataSource.permissions

        /** 테이블 이름 → 권한입니다. 같은 테이블을 가리키는 데이터 소스가 여럿이면 권한을 합칩니다. */
        fun tables(dataSources: Collection<DataSource>): Map<String, Set<SharedTablePrivilege>> =
            dataSources
                .filter(::isSharedData)
                .groupBy({ checkNotNull(it.key) }, { privileges(it.permissions) })
                .mapValues { (_, values) -> values.flatten().toSet() }
                .filterValues { it.isNotEmpty() }
    }
}
