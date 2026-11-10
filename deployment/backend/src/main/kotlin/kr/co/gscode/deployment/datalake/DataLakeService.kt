package kr.co.gscode.deployment.datalake

import jakarta.annotation.PreDestroy
import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.appdb.AppDbEnv
import kr.co.gscode.deployment.datasource.domain.DataSource
import kr.co.gscode.deployment.datasource.domain.DataSourcePermission
import kr.co.gscode.deployment.datasource.domain.DataSourceTarget
import kr.co.gscode.deployment.datasource.domain.ObjectStorageLocation
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.manifest.DeployManifestService
import kr.co.gscode.deployment.manifest.ReleaseDataLake
import kr.co.gscode.deployment.manifest.SAMPLE_ENV
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppType
import kr.co.gscode.deployment.sampledata.SampleDataProperties
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.event.TransactionalEventListener
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** 앱의 Athena·오브젝트 스토리지 권한이 바뀌었습니다. 트랜잭션이 커밋된 뒤 [DataLakeService]가 실제 권한을 다시 맞춥니다. */
data class DataLakeChanged(
    val appId: Long,
)

/** Athena 샘플 테이블의 열(이름, 타입)과 데이터 위치입니다(DS-06). 샘플이 없으면 둘 다 null입니다. */
data class SampleTable(
    val columns: List<Pair<String, String>>?,
    val location: ObjectStorageLocation?,
)

/** 데이터 소스 한 행에서 권한을 정하는 데 쓰는 값입니다. */
private data class GrantSource(
    val target: DataSourceTarget,
    val key: String?,
    val permissions: Set<DataSourcePermission>,
)

/**
 * Athena 테이블·오브젝트 스토리지 데이터 소스를 앱에 연결합니다([ADR 0043](docs/wiki/02-architecture/adr/0043-athena-s3-pod-identity-session-policy.md)).
 *
 * - 공개 요청이 승인된(`app_data_source.granted_at`이 있는) 데이터 소스만, 공개 제한 계정 ServiceAccount `prod-rw`에만 줍니다.
 *   확인용 pod(심사 전 코드)는 받지 않습니다. 공용 데이터 DB([ADR 0041](docs/wiki/02-architecture/adr/0041-shared-data-database.md))와 같은 원칙입니다.
 * - 앱마다 IAM 역할을 만들지 않습니다. 공용 역할 하나를 두고, 앱의 Pod Identity 연결에 넣는 세션 정책([DataLakePolicy])으로 앱이 받은 것만 남깁니다.
 * - Athena 테이블은 읽기만, 오브젝트 스토리지는 세부 권한대로 줍니다. 백엔드가 있는 앱(`FE_BE`)만 쓰고, 앱 전용 DB가 없어도 앱 DB 역할·접속 수단을 함께 만듭니다.
 * - Athena는 앱마다 작업 그룹을 두고, 조회 1회 스캔 한도와 하루 과금량 한도([AthenaUsageMeter])로 막습니다.
 * - 승인 때 바로 맞추고 [RECONCILE_INTERVAL]마다 다시 맞춥니다. 운영 관리의 권한 회수·재부여, 관리자의 데이터 소스 수정이 이 안에 반영됩니다.
 * - 설정([DataLakeProperties.roleArn])이 없거나 앱 DB 기능이 운영 IAM 방식으로 켜져 있지 않으면 아무것도 하지 않습니다.
 * - 개발용 샘플([ADR 0054](docs/wiki/02-architecture/adr/0054-dev-sample-datasets.md))을 설정하면([Runtime.sample]) 확인용 pod(`dev-rw`)의
 *   연결에도 세션 정책을 넣습니다. 개발 중·운영 중인 앱의 데이터 소스 전부를 샘플 Glue DB·샘플 버킷으로 바꿔 주고, 오브젝트 스토리지 쓰기는
 *   앱별 공간(`apps/app-<앱 ID>/objects/`)에만 줍니다.
 */
class DataLakeService(
    private val appDatabaseService: AppDatabaseService,
    private val deployManifestService: DeployManifestService,
    private val jdbcTemplate: JdbcTemplate,
    private val eventPublisher: ApplicationEventPublisher,
    private val runtime: Runtime?,
    private val coordinator: kr.co.gscode.deployment.appdb.AppGrantCoordinator,
) {
    /** 켜진 때만 있는 구성 요소입니다. */
    class Runtime(
        val properties: DataLakeProperties,
        val region: String,
        val catalog: AthenaTableCatalog,
        val access: DataLakeAccess,
        val workgroups: AthenaWorkgroups,
        /** 업로드 한도를 세는 수단입니다. 업로드 차단 정책을 설정하지 않으면 둘 다 null입니다. */
        val uploadUsage: ObjectStorageUsage? = null,
        val uploadBlockPolicy: UploadBlockPolicy? = null,
        /** 개발용 샘플입니다(ADR 0054). 설정하지 않으면 null입니다. */
        val sample: Sample? = null,
    ) {
        val policy = DataLakePolicy(properties.resultsBucket)
        val meter = AthenaUsageMeter(workgroups, properties.dailyQuota.toBytes())
    }

    /**
     * 개발용 샘플 구성 요소입니다. [access]는 확인용 ServiceAccount(`dev-rw`)의 연결을 샘플 공용 역할로 고칩니다.
     * [uploadUsage]·[uploadBlockPolicy]가 있으면 앱별 공간 업로드 한도([sampleUploads])를 셉니다. 업로드 차단 정책을 설정하지 않으면 둘 다 null입니다.
     */
    class Sample(
        val bucket: String,
        val glueDatabase: String,
        val access: DataLakeAccess,
        val uploadUsage: ObjectStorageUsage? = null,
        val uploadBlockPolicy: UploadBlockPolicy? = null,
        /** 앱별 공간 하나의 용량(지난 버전 포함) 한도입니다. */
        val uploadAppQuota: Long = 200L * 1024 * 1024,
        /** 앱별 공간 하나의 하루(한국 시간) 업로드 수 한도입니다. */
        val uploadDailyLimit: Long = 500,
        /** 앱별 공간 하나의 파일 수(지난 버전 포함) 한도입니다. */
        val uploadMaxFiles: Long = 2_000,
    )

    private val log = LoggerFactory.getLogger(javaClass)
    private val scheduler: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { Thread(it, "data-lake-reconcile").apply { isDaemon = true } }

    val isEnabled: Boolean get() = runtime != null

    /** Athena·오브젝트 스토리지 개발용 샘플이 켜져 있는지입니다(ADR 0054). */
    val isSampleEnabled: Boolean get() = runtime?.sample != null

    /** 오브젝트 스토리지 업로드 한도입니다(ADR 0043 4절). 업로드 차단 정책을 설정하지 않으면 null입니다. */
    val uploads: UploadQuota? =
        runtime?.let { r ->
            val usage = r.uploadUsage ?: return@let null
            val blockPolicy = r.uploadBlockPolicy ?: return@let null
            UploadQuota(
                usage,
                blockPolicy,
                r.properties.bucket,
                r.properties.uploadFolderQuota.toBytes(),
                r.properties.uploadDailyLimit,
                r.properties.uploadMaxFiles,
                ::writableFolders,
            )
        }

    /**
     * 개발용 샘플 앱별 공간 업로드 한도입니다(ADR 0054 2절). 쓰기 권한(생성·수정)이 있는 오브젝트 스토리지 데이터 소스를 가진
     * 개발 중·운영 중인 앱마다 앱별 공간 전체를 셉니다. 샘플 업로드 차단 정책을 설정하지 않으면 null입니다.
     */
    val sampleUploads: UploadQuota? =
        runtime?.sample?.let { sample ->
            val usage = sample.uploadUsage ?: return@let null
            val blockPolicy = sample.uploadBlockPolicy ?: return@let null
            UploadQuota(
                usage,
                blockPolicy,
                sample.bucket,
                sample.uploadAppQuota,
                sample.uploadDailyLimit,
                sample.uploadMaxFiles,
                { sampleWritableFolders(sample) },
                label = "개발용 샘플 앱별 공간",
                fallbackPrefix = SampleDataProperties.APPS_PREFIX,
            )
        }

    /** 공개 release에 적을 Athena 설정입니다. 기능이 꺼져 있으면 null입니다. */
    fun releaseValue(appId: Long): ReleaseDataLake? =
        runtime?.let {
            ReleaseDataLake(
                region = it.region,
                workgroup = AthenaWorkgroups.name(appId),
                database = it.properties.glueDatabase,
                outputLocation = "s3://${it.properties.resultsBucket}/${DataLakePolicy.resultPrefix(appId)}",
            )
        }

    /** [app]이 [dataSources]로 Athena·오브젝트 스토리지를 쓰는지입니다. 기능이 꺼져 있거나 백엔드가 없는 앱이면 false입니다. */
    fun uses(
        app: App,
        dataSources: Collection<DataSource>,
    ): Boolean = isEnabled && app.type == AppType.FE_BE && dataSources.map(::sourceOf).any(::isDataLake)

    /**
     * 데이터 소스 등록·수정(DS-02·03)의 확인입니다. 문제가 있으면 `error.fields`에 넣을 (필드, 이유)이고 없으면 null입니다.
     * - Athena 테이블은 읽기 전용이라 세부 권한은 「읽기」 하나여야 합니다. 기능이 꺼져 있어도 봅니다.
     * - 기능이 켜져 있으면 Athena 테이블은 Glue에 있고 데이터 위치가 회사 데이터 버킷 안이어야 하며, 오브젝트 스토리지는 그 버킷이어야 합니다.
     */
    fun registrationProblem(
        target: DataSourceTarget,
        key: String?,
        permissions: Collection<DataSourcePermission>,
    ): Pair<String, String>? {
        if (target == DataSourceTarget.ATHENA_TABLE && permissions.toSet() != ATHENA_PERMISSIONS) {
            return "permissions" to "Athena 테이블은 읽기 전용이라 세부 권한은 읽기만 고를 수 있습니다."
        }
        val runtime = runtime ?: return null
        val bucket = runtime.properties.bucket
        return when {
            key == null -> null
            target == DataSourceTarget.ATHENA_TABLE -> {
                val name =
                    AthenaTableName.parse(key, runtime.properties.glueDatabase)
                        ?: return "key" to "Athena 테이블명은 테이블 또는 DB.테이블 형식의 영문 소문자·숫자·밑줄이어야 합니다."
                val location =
                    external("Athena 테이블 확인") { runtime.catalog.freshLocation(name) }
                        ?: return "key" to "Glue 데이터 카탈로그에 없는 테이블입니다. DB.테이블 이름을 확인해 주세요."
                ("key" to "테이블 데이터가 회사 데이터 버킷($bucket) 밖에 있어 앱이 읽을 수 없습니다.").takeIf { location.bucket != bucket }
            }
            target == DataSourceTarget.OBJECT_STORAGE ->
                ("key" to "회사 데이터 버킷($bucket) 안의 경로만 등록할 수 있습니다.").takeIf { ObjectStorageLocation.of(key).bucket != bucket }
            else -> null
        }
    }

    /**
     * 공개 승인에서 배포 정의를 커밋하기 전에 부릅니다. [dataSources]의 세션 정책이 상한을 넘으면 ERR-DS-05입니다.
     * 커밋 뒤에 실패하면 DB만 되돌아가고 커밋은 남기 때문입니다. 쓰지 않으면 아무것도 하지 않습니다.
     */
    fun check(
        app: App,
        dataSources: Collection<DataSource>,
    ) {
        if (!uses(app, dataSources)) return
        render(checkNotNull(app.id), grants(dataSources.map(::sourceOf)))
    }

    /**
     * 공개 승인 전에 [dataSources]대로 공개 제한 계정을 준비하고 권한을 맞춥니다. 앱 DB 역할·Pod Identity 연결을 먼저 만들고(멱등) 세션 정책을 넣습니다.
     * pod가 새 값으로 뜨기 전에 불러야 합니다. 쓰지 않거나, 골랐어도 줄 수 있는 것이 없으면(Glue에 없는 테이블 등) 아무것도 하지 않습니다.
     * 실패하면 ERR-COMMON-07, 정책이 상한을 넘으면 ERR-DS-05이고 부르는 쪽의 승인이 되돌려집니다.
     */
    fun prepare(
        app: App,
        dataSources: Collection<DataSource>,
    ) {
        if (!uses(app, dataSources)) return
        val runtime = checkNotNull(runtime)
        val appId = checkNotNull(app.id)
        val grants = grants(dataSources.map(::sourceOf))
        if (grants.isEmpty) return
        val policy = render(appId, grants)
        external("Athena·오브젝트 스토리지 권한 준비") {
            appDatabaseService.prepareApp(appId)
            if (grants.tables.isNotEmpty()) runtime.workgroups.ensure(appId)
            runtime.access.apply(appId, policy)
        }
    }

    /**
     * 앱 DB 전환이 없는 공개 승인(APR-03)에서 부릅니다. 호출하는 쪽이 앱 행을 잠그고, 앱의 데이터 소스를 승인한 것으로 맞춘 뒤 부릅니다.
     * 승인된 데이터 소스에 Athena·오브젝트 스토리지가 있으면 권한을 준비하고 공개 release에 `dataLake`를 커밋합니다. 없으면 값을 지웁니다.
     * 커밋된 뒤 다시 한 번 실제 권한을 맞춥니다([DataLakeChanged]).
     */
    fun applyToProd(app: App) {
        if (!isEnabled || app.type != AppType.FE_BE) return
        val appId = checkNotNull(app.id)
        val granted = app.dataSources.filter { it.grantedAt != null }.map { it.dataSource }
        if (uses(app, granted)) {
            prepare(app, granted)
            deployManifestService.setProdDataLake(app, releaseValue(appId))
        } else {
            deployManifestService.setProdDataLake(app, null)
        }
        eventPublisher.publishEvent(DataLakeChanged(appId))
    }

    /**
     * 확인용 release에 적을 샘플 값입니다(ADR 0054 5절). 샘플이 꺼져 있거나 백엔드가 없거나, 앱의 데이터 소스에 Athena·오브젝트 스토리지가 없으면 null입니다.
     * 승인 여부와 관계없이 앱의 데이터 소스를 모두 봅니다. 작업 그룹·조회 결과 경로는 공개 pod와 같이 씁니다.
     */
    fun devReleaseValue(app: App): ReleaseDataLake? {
        val runtime = runtime ?: return null
        val sample = runtime.sample ?: return null
        if (app.type != AppType.FE_BE || app.dataSources.map { sourceOf(it.dataSource) }.none(::isDataLake)) return null
        val prod = checkNotNull(releaseValue(checkNotNull(app.id)))
        return prod.copy(database = sample.glueDatabase, env = SAMPLE_ENV, sampleBucket = sample.bucket)
    }

    /**
     * 확인용 배포를 커밋하기 전에 확인용 pod의 샘플 권한을 맞춥니다(ADR 0054 3절). 샘플을 쓰지 않으면 아무것도 하지 않습니다.
     * 부르는 쪽이 앱 행을 잠그고 부르므로 조정자를 거치지 않습니다. 실패하면 예외이고, 부르는 쪽은 확인용 배포를 계속합니다.
     */
    fun prepareSample(app: App) {
        if (devReleaseValue(app) == null) return
        applySample(checkNotNull(app.id), app.dataSources.map { sourceOf(it.dataSource) })
    }

    /** 앱의 확인용 pod 샘플 권한을 앱 상태와 데이터 소스대로 맞춥니다. 받을 것이 없으면 연결을 앱 DB 역할로 되돌립니다. */
    fun syncSample(appId: Long) =
        coordinator.sync(appId) {
            if (runtime?.sample == null) return@sync
            applySample(appId, sampleSources(appId))
        }

    /**
     * Glue 샘플 테이블의 열 이름·타입과 데이터 위치입니다(DS-06). 샘플이 꺼져 있으면 null, 샘플 테이블이 없거나 샘플 버킷 밖이면
     * 열이 null입니다. [key]는 데이터 소스의 테이블명(`t` 또는 `DB.t`)입니다.
     */
    fun sampleTable(key: String): SampleTable? {
        val runtime = runtime ?: return null
        val sample = runtime.sample ?: return null
        val name = sampleTableName(key, runtime, sample) ?: return SampleTable(null, null)
        val location = external("Athena 샘플 테이블 확인") { runtime.catalog.freshLocation(name) }
        if (location?.bucket != sample.bucket) return SampleTable(null, null)
        return SampleTable(external("Athena 샘플 테이블 확인") { runtime.catalog.columns(name) }, location)
    }

    /** 오브젝트 스토리지 데이터 소스([key])의 샘플 위치입니다(DS-06). 샘플이 꺼져 있거나 회사 데이터 버킷의 경로가 아니면 null입니다. */
    fun sampleObjects(key: String): ObjectStorageLocation? {
        val runtime = runtime ?: return null
        val sample = runtime.sample ?: return null
        val location = ObjectStorageLocation.of(key)
        if (location.bucket != runtime.properties.bucket) return null
        return ObjectStorageLocation(sample.bucket, SampleDataProperties.OBJECTS_PREFIX + (location.path ?: ""))
    }

    @TransactionalEventListener(fallbackExecution = true)
    fun onChanged(event: DataLakeChanged) {
        quietly(event.appId) { coordinator.independently { syncGranted(event.appId) } }
    }

    /**
     * 앱의 권한을 승인 상태(`granted_at`이 있는 데이터 소스)대로 맞춥니다. 받을 권한이 있는데 연결이 없으면(중단 삭제로 지운 뒤 다시 운영 등)
     * 앱 DB 역할·연결부터 만듭니다. 받을 것이 없으면 연결을 앱 DB 역할로 되돌립니다. 전환 중인 앱은 건너뜁니다.
     */
    fun syncGranted(appId: Long) =
        coordinator.sync(appId) {
            val runtime = runtime ?: return@sync
            if (isPromoting(appId)) return@sync
            val grants = grants(grantedSources(appId))
            if (grants.isEmpty) {
                runtime.access.apply(appId, null)
                return@sync
            }
            val policy = render(appId, grants)
            if (runtime.access.currentPolicy(appId) == null) appDatabaseService.prepareApp(appId)
            if (grants.tables.isNotEmpty() && runtime.workgroups.isEnabled(appId) == null) runtime.workgroups.ensure(appId)
            runtime.access.apply(appId, policy)
        }

    /** 앱 폐기(최종 삭제)에서 앱 작업 그룹과 조회 기록을 지웁니다. Pod Identity 연결은 앱 DB 삭제가 지웁니다. 기능이 꺼져 있으면 아무것도 하지 않습니다. */
    fun deleteApp(appId: Long) {
        runtime?.workgroups?.delete(appId)
    }

    /** 오늘(한국 시간) [appId]가 쓴 Athena 과금량(바이트)입니다. 기능이 꺼져 있으면 0입니다. */
    fun billedBytesToday(appId: Long): Long = runtime?.meter?.billedBytes(appId) ?: 0

    /** 데이터 소스를 쓰는 모든 백엔드 앱의 권한을 다시 맞춥니다. 승인이 회수된 앱도 되돌리도록 승인 여부와 관계없이 봅니다. */
    fun reconcile() {
        val runtime = runtime ?: return
        val candidates = candidateAppIds()
        candidates.forEach { appId -> quietly(appId) { syncGranted(appId) } }
        if (runtime.sample != null) candidates.forEach { appId -> quietly(appId) { syncSample(appId) } }
    }

    @EventListener(ApplicationReadyEvent::class)
    fun start() {
        val runtime = runtime ?: return
        scheduler.scheduleWithFixedDelay(
            { runCatching { reconcile() }.onFailure { log.warn("Athena·오브젝트 스토리지 권한을 정리하지 못했습니다.", it) } },
            RECONCILE_INTERVAL.toSeconds(),
            RECONCILE_INTERVAL.toSeconds(),
            TimeUnit.SECONDS,
        )
        scheduler.scheduleWithFixedDelay(
            { runCatching { runtime.meter.check() }.onFailure { log.warn("Athena 사용량을 세지 못했습니다.", it) } },
            USAGE_INTERVAL.toSeconds(),
            USAGE_INTERVAL.toSeconds(),
            TimeUnit.SECONDS,
        )
        uploads?.let { quota ->
            scheduler.scheduleWithFixedDelay(
                { runCatching { quota.check() }.onFailure { log.warn("오브젝트 스토리지 업로드 한도를 세지 못했습니다.", it) } },
                UploadQuota.INTERVAL.toSeconds(),
                UploadQuota.INTERVAL.toSeconds(),
                TimeUnit.SECONDS,
            )
        } ?: log.warn("업로드 차단 정책(DATA_LAKE_UPLOAD_BLOCK_POLICY_ARN)이 없어 오브젝트 스토리지 업로드 한도를 세지 않습니다.")
        if (runtime.sample != null) {
            sampleUploads?.let { quota ->
                scheduler.scheduleWithFixedDelay(
                    { runCatching { quota.check() }.onFailure { log.warn("개발용 샘플 앱별 공간 업로드 한도를 세지 못했습니다.", it) } },
                    UploadQuota.INTERVAL.toSeconds(),
                    UploadQuota.INTERVAL.toSeconds(),
                    TimeUnit.SECONDS,
                )
            } ?: log.warn("샘플 업로드 차단 정책(SAMPLE_DATA_UPLOAD_BLOCK_POLICY_ARN)이 없어 앱별 공간 업로드 한도를 세지 않습니다.")
        }
        log.info(
            "Athena·오브젝트 스토리지 권한 정리와 사용량 확인을 시작합니다. interval={} dailyQuota={}",
            RECONCILE_INTERVAL,
            runtime.properties.dailyQuota,
        )
    }

    @PreDestroy
    fun shutdown() {
        scheduler.shutdownNow()
    }

    private fun render(
        appId: Long,
        grants: DataLakeGrants,
    ): String =
        try {
            checkNotNull(runtime).policy.render(appId, grants)
        } catch (e: DataLakePolicyTooLargeException) {
            log.warn("세션 정책이 상한을 넘습니다. appId={} length={}", appId, e.length)
            throw BusinessException(ErrorCode.DATA_LAKE_POLICY_TOO_LARGE)
        }

    /**
     * 데이터 소스를 권한으로 바꿉니다. Athena 테이블은 「읽기」가 있는 것만 읽기로 줍니다(쓰기 권한이 남은 예전 행도 읽기만).
     * Glue에 없거나 회사 데이터 버킷 밖의 테이블, 그 버킷이 아닌 오브젝트 스토리지는 건너뜁니다(공용 역할도 막음).
     */
    private fun grants(sources: Collection<GrantSource>): DataLakeGrants {
        val runtime = checkNotNull(runtime)
        val bucket = runtime.properties.bucket
        val tables =
            sources
                .filter { it.target == DataSourceTarget.ATHENA_TABLE && DataSourcePermission.READ in it.permissions }
                .mapNotNull { source -> AthenaTableName.parse(checkNotNull(source.key), runtime.properties.glueDatabase) }
                .distinct()
                .mapNotNull { name ->
                    val location = external("Athena 테이블 확인") { runtime.catalog.location(name) }
                    if (location?.bucket != bucket) {
                        log.warn("권한을 줄 수 없는 Athena 테이블을 건너뜁니다. table={}.{} location={}", name.database, name.table, location)
                        return@mapNotNull null
                    }
                    AthenaTableGrant(name.database, name.table, location)
                }
        val objects =
            sources
                .filter { it.target == DataSourceTarget.OBJECT_STORAGE }
                .map { ObjectStorageGrant(ObjectStorageLocation.of(checkNotNull(it.key)), it.permissions intersect OBJECT_PERMISSIONS) }
                .filter { it.location.bucket == bucket && it.permissions.isNotEmpty() }
        return DataLakeGrants(tables, objects)
    }

    /**
     * 확인용 pod의 샘플 권한을 [sources]대로 맞춥니다. Athena 테이블은 같은 이름의 샘플 Glue 테이블(샘플 버킷 안)을 읽기로,
     * 오브젝트 스토리지는 샘플 경로 읽기와 앱별 공간의 세부 권한으로 바꿉니다. 세션 정책이 상한을 넘으면 경고만 남기고 샘플 권한을 주지 않습니다.
     */
    private fun applySample(
        appId: Long,
        sources: Collection<GrantSource>,
    ) {
        val runtime = checkNotNull(runtime)
        val sample = checkNotNull(runtime.sample)
        val grants = sampleGrants(appId, sources, runtime, sample)
        if (grants.isEmpty) {
            sample.access.apply(appId, null)
            return
        }
        val policy =
            try {
                runtime.policy.render(appId, grants, AppDbEnv.DEV)
            } catch (e: DataLakePolicyTooLargeException) {
                log.warn("확인용 pod 샘플 세션 정책이 상한을 넘어 샘플 권한을 주지 않습니다. appId={} length={}", appId, e.length)
                sample.access.apply(appId, null)
                return
            }
        if (sample.access.currentPolicy(appId) == null) appDatabaseService.prepareApp(appId)
        if (grants.tables.isNotEmpty() && runtime.workgroups.isEnabled(appId) == null) runtime.workgroups.ensure(appId)
        sample.access.apply(appId, policy)
    }

    private fun sampleGrants(
        appId: Long,
        sources: Collection<GrantSource>,
        runtime: Runtime,
        sample: Sample,
    ): DataLakeGrants {
        val tables =
            sources
                .filter { it.target == DataSourceTarget.ATHENA_TABLE && DataSourcePermission.READ in it.permissions && it.key != null }
                .mapNotNull { sampleTableName(checkNotNull(it.key), runtime, sample) }
                .distinct()
                .mapNotNull { name ->
                    val location = external("Athena 샘플 테이블 확인") { runtime.catalog.location(name) }
                    if (location?.bucket != sample.bucket) {
                        log.info("샘플이 없는 Athena 테이블을 건너뜁니다. table={}.{} location={}", name.database, name.table, location)
                        return@mapNotNull null
                    }
                    AthenaTableGrant(name.database, name.table, location)
                }
        val objects =
            sources
                .filter { it.target == DataSourceTarget.OBJECT_STORAGE && it.key != null }
                .map { ObjectStorageLocation.of(checkNotNull(it.key)) to (it.permissions intersect OBJECT_PERMISSIONS) }
                .filter { (location, permissions) -> location.bucket == runtime.properties.bucket && permissions.isNotEmpty() }
                .flatMap { (location, permissions) ->
                    val path = location.path ?: ""
                    listOfNotNull(
                        ObjectStorageGrant(
                            ObjectStorageLocation(sample.bucket, SampleDataProperties.OBJECTS_PREFIX + path),
                            setOf(DataSourcePermission.READ),
                        ).takeIf { DataSourcePermission.READ in permissions },
                        ObjectStorageGrant(
                            ObjectStorageLocation(sample.bucket, SampleDataProperties.appSpacePrefix(appId) + path),
                            permissions,
                        ).takeIf { (permissions intersect WRITE_PERMISSIONS).isNotEmpty() },
                    )
                }
        return DataLakeGrants(tables, objects)
    }

    /** 샘플 Glue DB의 같은 이름 테이블입니다. 실제 데이터 소스가 다른 DB여도 샘플은 샘플 Glue DB 하나에 둡니다(ADR 0054 1절). */
    private fun sampleTableName(
        key: String,
        runtime: Runtime,
        sample: Sample,
    ): AthenaTableName? =
        AthenaTableName.parse(key, runtime.properties.glueDatabase)?.let { AthenaTableName(sample.glueDatabase, it.table) }

    /** 확인용 pod가 쓸 수 있는 앱별 공간입니다. 쓰기 권한(생성·수정)이 있는 오브젝트 스토리지를 가진 개발 중·운영 중인 백엔드 앱마다 하나입니다. */
    private fun sampleWritableFolders(sample: Sample): List<ObjectStorageLocation> =
        jdbcTemplate
            .queryForList(
                """
                SELECT DISTINCT ads.app_id
                  FROM app_data_source ads
                  JOIN data_source ds ON ds.data_source_id = ads.data_source_id
                  JOIN app a ON a.app_id = ads.app_id
                 WHERE a.type = 'FE_BE' AND a.status IN ('DEVELOPING', 'OPERATING')
                   AND ds.target = 'OBJECT_STORAGE' AND ds.key IS NOT NULL
                   AND ('CREATE' = ANY (ds.permission) OR 'UPDATE' = ANY (ds.permission))
                 ORDER BY ads.app_id
                """.trimIndent(),
                Long::class.java,
            ).filterNotNull()
            .map { ObjectStorageLocation(sample.bucket, SampleDataProperties.appSpacePrefix(it)) }

    /** 확인용 pod가 받을 데이터 소스입니다. 개발 중·운영 중인 백엔드 앱의 데이터 소스 전부이고 승인 여부는 보지 않습니다. */
    private fun sampleSources(appId: Long): List<GrantSource> =
        jdbcTemplate.query(
            """
            SELECT ds.target::text AS target, ds.key, ds.permission::text[] AS permission
              FROM app_data_source ads
              JOIN data_source ds ON ds.data_source_id = ads.data_source_id
              JOIN app a ON a.app_id = ads.app_id
             WHERE ads.app_id = ? AND a.type = 'FE_BE' AND a.status IN ('DEVELOPING', 'OPERATING')
               AND ds.target IN ('ATHENA_TABLE', 'OBJECT_STORAGE') AND ds.key IS NOT NULL
            """.trimIndent(),
            { rs, _ ->
                @Suppress("UNCHECKED_CAST")
                val permissions = (rs.getArray("permission").array as Array<String>).map(DataSourcePermission::valueOf).toSet()
                GrantSource(DataSourceTarget.valueOf(rs.getString("target")), rs.getString("key"), permissions)
            },
            appId,
        )

    private fun grantedSources(appId: Long): List<GrantSource> =
        jdbcTemplate.query(
            """
            SELECT ds.target::text AS target, ds.key, ds.permission::text[] AS permission
              FROM app_data_source ads
              JOIN data_source ds ON ds.data_source_id = ads.data_source_id
              JOIN app a ON a.app_id = ads.app_id
             WHERE ads.app_id = ? AND ads.granted_at IS NOT NULL AND a.type = 'FE_BE'
               AND ds.target IN ('ATHENA_TABLE', 'OBJECT_STORAGE') AND ds.key IS NOT NULL
            """.trimIndent(),
            { rs, _ ->
                @Suppress("UNCHECKED_CAST")
                val permissions = (rs.getArray("permission").array as Array<String>).map(DataSourcePermission::valueOf).toSet()
                GrantSource(DataSourceTarget.valueOf(rs.getString("target")), rs.getString("key"), permissions)
            },
            appId,
        )

    /** 쓰기 권한(생성·수정)으로 공개 승인된 오브젝트 스토리지 폴더입니다. 같은 폴더를 여러 앱이 받아도 하나로 셉니다. */
    private fun writableFolders(): List<ObjectStorageLocation> =
        jdbcTemplate
            .queryForList(
                """
                SELECT DISTINCT ds.key
                  FROM app_data_source ads
                  JOIN data_source ds ON ds.data_source_id = ads.data_source_id
                  JOIN app a ON a.app_id = ads.app_id
                 WHERE ads.granted_at IS NOT NULL AND a.type = 'FE_BE'
                   AND ds.target = 'OBJECT_STORAGE' AND ds.key IS NOT NULL
                   AND ('CREATE' = ANY (ds.permission) OR 'UPDATE' = ANY (ds.permission))
                """.trimIndent(),
                String::class.java,
            ).filterNotNull()
            .map(ObjectStorageLocation::of)

    private fun candidateAppIds(): List<Long> =
        jdbcTemplate
            .queryForList(
                """
                SELECT DISTINCT ads.app_id
                  FROM app_data_source ads
                  JOIN app a ON a.app_id = ads.app_id
                 WHERE a.type = 'FE_BE' AND a.status IN ('DEVELOPING', 'OPERATING')
                 ORDER BY ads.app_id
                """.trimIndent(),
                Long::class.java,
            ).filterNotNull()

    private fun isPromoting(appId: Long): Boolean =
        jdbcTemplate.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM publish_request WHERE app_id = ? AND status = 'PROMOTING')",
            Boolean::class.java,
            appId,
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
            log.warn("Athena·오브젝트 스토리지 권한을 맞추지 못했습니다. 다음 정리에서 다시 합니다. appId={}", appId, e)
        }
    }

    companion object {
        val RECONCILE_INTERVAL: Duration = Duration.ofMinutes(1)

        /** 앱별 Athena 사용량을 세는 간격입니다. 한도를 넘은 뒤 막힐 때까지 이만큼 더 쓸 수 있습니다. */
        val USAGE_INTERVAL: Duration = Duration.ofMinutes(1)

        /** Athena 테이블에 줄 수 있는 세부 권한입니다(읽기 전용, ADR 0043). */
        val ATHENA_PERMISSIONS: Set<DataSourcePermission> = setOf(DataSourcePermission.READ)

        /** 오브젝트 스토리지에서 쓰는 세부 권한입니다. 「앱 전용 DB」는 공용 PostgreSQL 전용이라 뺍니다. */
        private val OBJECT_PERMISSIONS: Set<DataSourcePermission> =
            setOf(DataSourcePermission.CREATE, DataSourcePermission.READ, DataSourcePermission.UPDATE, DataSourcePermission.DELETE)

        /** 확인용 pod가 앱별 공간에서만 쓰는 권한입니다(ADR 0054 2절). */
        private val WRITE_PERMISSIONS: Set<DataSourcePermission> =
            setOf(DataSourcePermission.CREATE, DataSourcePermission.UPDATE, DataSourcePermission.DELETE)

        private fun sourceOf(dataSource: DataSource) = GrantSource(dataSource.target, dataSource.key, dataSource.permissions.toSet())

        /** Athena 테이블(읽기)이나 오브젝트 스토리지이고 `key`가 있는지입니다. 버킷·Glue 확인 전의 판단입니다. */
        private fun isDataLake(source: GrantSource): Boolean =
            source.key != null &&
                when (source.target) {
                    DataSourceTarget.ATHENA_TABLE -> DataSourcePermission.READ in source.permissions
                    DataSourceTarget.OBJECT_STORAGE -> (source.permissions intersect OBJECT_PERMISSIONS).isNotEmpty()
                    DataSourceTarget.SHARED_RDBMS -> false
                }
    }
}
