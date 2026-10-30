package kr.co.gscode.deployment.deploy.service

import kr.co.gscode.deployment.appdb.AppDatabase
import kr.co.gscode.deployment.appdb.AppDatabaseRepository
import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.appdb.AppDatabaseStatus
import kr.co.gscode.deployment.appdb.AppDbEnv
import kr.co.gscode.deployment.datasource.domain.DataSource
import kr.co.gscode.deployment.datasource.domain.DataSourcePermission
import kr.co.gscode.deployment.datasource.domain.DataSourceTarget
import kr.co.gscode.deployment.datasource.repository.DataSourceRepository
import kr.co.gscode.deployment.deploy.dto.PipelineResponse
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppType
import kr.co.gscode.deployment.project.dto.AppDatabaseSummary
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * 앱이 앱 전용 DB(테스트 DB)를 쓰는지 정하고 바꿉니다([ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 11절).
 *
 * - 켜짐: 앱의 데이터 소스에 「앱 전용 DB」(공용 PostgreSQL, 권한 `PRIVATE_APP_TABLE`, 테이블명 없음)가 있습니다. 확인용 배포 요청(DEP-01)의
 *   `appDatabase: true`가 `granted_at` 없이 넣고, 한 번 켜면 이후 배포도 켜진 채입니다. 공개 요청이 승인되면 `granted_at`이 생깁니다.
 * - 앱 타입은 `FE_BE`만 받습니다. 정적 앱·`FE_ONLY`·`FE_BE_DB`는 켤 수 없고(ERR-ADB-09), 이미 그 데이터 소스가 있어도 꺼진 것으로 봅니다.
 * - 기능 플래그(`APP_DB_ENABLED`)가 꺼져 있으면 켤 수 없고(ERR-ADB-11), 이미 켜진 앱도 테스트 DB 없이 지금처럼 배포합니다.
 * - 끄기(`appDatabase: false`)는 공개 DB가 없을 때만 받습니다(ERR-ADB-10). 남은 테스트 DB는 폐기 때 지웁니다.
 */
@Component
class DevAppDatabaseSettings(
    private val appDatabaseService: AppDatabaseService,
    private val appDatabaseRepository: AppDatabaseRepository,
    private val dataSourceRepository: DataSourceRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 이번 확인용 배포에서 테스트 DB를 만드는지입니다. */
    fun isOn(app: App): Boolean = appDatabaseService.isEnabled && app.type == AppType.FE_BE && hasAppDatabaseSource(app)

    /**
     * DEP-01의 `appDatabase`를 앱에 반영하고, 이번 배포에서 테스트 DB를 만드는지 돌려줍니다. 호출하는 쪽이 앱 행을 잠그고 부릅니다.
     * 켜진 채로 배포하면 1차 용량 확인(13절)을 하고, 모자라면 ERR-ADB-01로 Jenkins를 실행하기 전에 거절합니다.
     */
    fun apply(
        app: App,
        requested: Boolean?,
    ): Boolean {
        when (requested) {
            true -> turnOn(app)
            false -> turnOff(app)
            null -> Unit
        }
        val on = isOn(app)
        if (on) appDatabaseService.checkCapacity()
        return on
    }

    /** 앱 상세(PROJ-02)의 앱 전용 DB 요약입니다. 백엔드가 있는 앱(FE_BE)만 있습니다. */
    fun summary(app: App): AppDatabaseSummary? {
        if (app.type != AppType.FE_BE) return null
        val appId = app.id ?: return null
        val live = if (appDatabaseService.isEnabled) appDatabaseRepository.findLive(appId) else emptyList()
        val migrationDurationMs = live.firstOrNull { it.env == AppDbEnv.DEV && it.status == AppDatabaseStatus.ACTIVE }?.migrationDurationMs
        return AppDatabaseSummary(
            enabled = isOn(app),
            available = appDatabaseService.isEnabled,
            publicDatabase = hasPublicDatabase(app, live),
            migrationDurationMs = migrationDurationMs,
            migrationWarning = PipelineResponse.migrationWarning(migrationDurationMs),
        )
    }

    private fun hasPublicDatabase(
        app: App,
        live: List<AppDatabase>,
    ): Boolean =
        app.dataSources.any { isAppDatabaseSource(it.dataSource) && it.grantedAt != null } ||
            live.any { it.env == AppDbEnv.PROD && it.status != AppDatabaseStatus.CREATING }

    private fun turnOn(app: App) {
        if (app.type != AppType.FE_BE) throw BusinessException(ErrorCode.APP_DB_UNSUPPORTED_APP_TYPE)
        if (!appDatabaseService.isEnabled) throw BusinessException(ErrorCode.APP_DB_NOT_READY)
        if (hasAppDatabaseSource(app)) return
        val dataSource =
            findAppDatabaseSource() ?: run {
                log.error("「앱 전용 DB」 데이터 소스(공용 PostgreSQL, PRIVATE_APP_TABLE, 테이블명 없음)가 등록되지 않아 앱 DB를 켤 수 없습니다.")
                throw BusinessException(ErrorCode.APP_DB_NOT_READY)
            }
        app.addDataSource(dataSource)
        log.info("앱 전용 DB를 켭니다. projectId={} dataSourceId={}", app.id, dataSource.id)
    }

    private fun turnOff(app: App) {
        if (!hasAppDatabaseSource(app)) return
        val appId = checkNotNull(app.id)
        if (hasPublicDatabase(app, appDatabaseRepository.findLive(appId))) throw BusinessException(ErrorCode.APP_DB_PUBLIC_DATABASE_EXISTS)
        app.dataSources.removeIf { isAppDatabaseSource(it.dataSource) }
        log.info("앱 전용 DB를 끕니다. projectId={}", appId)
    }

    private fun hasAppDatabaseSource(app: App): Boolean = app.dataSources.any { isAppDatabaseSource(it.dataSource) }

    private fun findAppDatabaseSource(): DataSource? = dataSourceRepository.findAll().firstOrNull(::isAppDatabaseSource)

    companion object {
        /** 「앱 전용 DB」 데이터 소스입니다. 테이블명 없는 공용 PostgreSQL은 하나뿐입니다(ERR-DS-04). */
        fun isAppDatabaseSource(dataSource: DataSource): Boolean =
            dataSource.target == DataSourceTarget.SHARED_RDBMS &&
                dataSource.key == null &&
                DataSourcePermission.PRIVATE_APP_TABLE in dataSource.permissions
    }
}
