package kr.co.gscode.deployment.appdb

import org.slf4j.LoggerFactory
import org.springframework.transaction.support.TransactionTemplate
import java.nio.file.Files
import java.sql.Connection

/**
 * 앱 DB 제공 모듈의 서비스 API입니다([ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 작업 3).
 * 확인용 배포(S15P31A406-346), 공개 승인 전환(S15P31A406-347), 롤백(DEP-13), 폐기(INT-06·S15P31A406-350)가 이 메서드를 순서대로 부릅니다.
 *
 * 상태 전이(`app_database.status`):
 * ```
 * reserve ─▶ CREATING ─build─▶ CREATING ─activate─▶ ACTIVE ─(다음 activate)─▶ RETIRED ─dropRetired─▶ DROPPED
 *               └──────────── discard(만들기·복제·마이그레이션 실패, 전환 실패한 복제본) ──────────────▶ DROPPED
 * ```
 *
 * - 같은 앱의 작업은 부르는 쪽이 한 번에 하나씩 부릅니다(확인용 배포·전환이 서로 막음). 각 메서드는 다시 불러도 같은 결과입니다.
 * - 기능 플래그 `gscode.app-db.enabled`가 꺼져 있으면 [isEnabled]가 false이고, 나머지 메서드는 [AppDbDisabledException]을 던집니다.
 */
class AppDatabaseService(
    private val repository: AppDatabaseRepository,
    private val transactions: TransactionTemplate,
    private val runtime: Runtime?,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 켜진 때만 있는 구성 요소입니다. */
    class Runtime(
        val capacity: AppDbCapacity,
        val provisioner: AppDbProvisioner,
        val connector: AppDbConnector,
        val tools: PgTools,
        val backups: AppDbBackupStore,
        val workloadAccess: AppDbWorkloadAccess,
        /** 공용 데이터 DB 권한입니다([ADR 0041](docs/wiki/02-architecture/adr/0041-shared-data-database.md)). DB 이름을 설정하지 않으면 null입니다. */
        val sharedData: SharedDataGrants? = null,
        /** 개발용 샘플 DB 권한(확인용 계정 `dev-rw`, [ADR 0056](docs/wiki/02-architecture/adr/0056-dev-sample-datasets.md))입니다. 설정하지 않으면 null입니다. */
        val sampleData: SharedDataGrants? = null,
    )

    val isEnabled: Boolean get() = runtime != null

    /** 공용 데이터 DB 권한입니다. 앱 DB 기능이 꺼져 있거나 공용 데이터 DB를 설정하지 않으면 null입니다. */
    val sharedData: SharedDataGrants? get() = runtime?.sharedData

    /** 개발용 샘플 DB 권한입니다. 앱 DB 기능이 꺼져 있거나 샘플 DB를 설정하지 않으면 null입니다. */
    val sampleData: SharedDataGrants? get() = runtime?.sampleData

    private val r: Runtime get() = runtime ?: throw AppDbDisabledException()

    private fun requireEnabled() {
        if (runtime == null) throw AppDbDisabledException()
    }

    /** 1차 차단(요청 단계, 잠금 없음): DEP-01·02·13, APR-03에서 부릅니다. 모자라면 ERR-ADB-01입니다. */
    fun checkCapacity(newDatabases: Int = 1) = r.capacity.check(newDatabases)

    /**
     * 앱 DB를 처음 켤 때 한 번(다시 불러도 됨): 역할 여섯 개와 pod 접속 수단(운영 Pod Identity 연결, 로컬 Secret)을 만듭니다.
     * 3절 「커밋 순서」의 3단계입니다. `app.yaml`의 `appDatabase: true` 커밋 → `<앱>-routing`이 Synced·Healthy → **이 메서드** → DB를 쓰는 release 커밋.
     */
    fun prepareApp(appId: Long) {
        r.provisioner.ensureRoles(appId)
        r.workloadAccess.grant(appId)
    }

    /** 2차 차단: 용량을 예약하고 `CREATING` 행을 만듭니다(전환 단계 `RESERVE_SPACE`). 모자라면 ERR-ADB-01이고 아무것도 만들지 않습니다. */
    fun reserve(
        appId: Long,
        env: AppDbEnv,
        deploymentId: String? = null,
        publishRequestId: Long? = null,
    ): AppDatabase = r.capacity.reserve(appId, env, deploymentId, publishRequestId)

    /**
     * 예약한 DB를 실제로 만들고, [cloneFromId]가 있으면 그 DB를 `pg_dump | pg_restore`로 복제합니다(전환 단계 `CLONE`).
     * 상태는 `CREATING` 그대로이고, 마이그레이션 Job이 끝나 pod가 Healthy가 되면 [activate]를 부릅니다.
     * 실패하면 예외를 던지고 행은 `CREATING`으로 남습니다. 부르는 쪽이 [discard]로 지웁니다.
     */
    fun build(
        appDatabaseId: Long,
        cloneFromId: Long? = null,
    ): AppDatabase {
        val target = repository.get(appDatabaseId)
        check(target.status == AppDatabaseStatus.CREATING) { "만드는 중인 앱 DB만 만들 수 있습니다: ${target.name} ${target.status}" }
        r.provisioner.createDatabase(target.appId, target.env, target.name)
        if (cloneFromId != null) {
            val source = repository.get(cloneFromId)
            check(source.appId == target.appId && source.status in CLONE_SOURCES) { "복제할 수 없는 원본입니다: ${source.name} ${source.status}" }
            r.tools.clone(adminEndpoint(source), adminEndpoint(target))
            r.provisioner.applyGrants(target.appId, target.env, target.name)
            log.info("앱 DB를 복제했습니다. source={} target={}", source.name, target.name)
        }
        return target
    }

    /**
     * 확인용 배포의 테스트 DB를 만듭니다(6절): 예약 → 만들기 → 공개 DB가 있으면 잠그지 않고 복제(첫 공개 전이면 빈 DB).
     * 공개 DB가 없는 중지된 앱은 [stoppedBackupKey](중단 백업)를 복원해 중지 전 데이터로 만듭니다(S15P31A406-504).
     * 실패하면 만든 것을 지우고 예약을 돌려준 뒤 예외를 다시 던집니다. 성공하면 `CREATING` 행을 돌려줍니다.
     */
    fun createTestDatabase(
        appId: Long,
        deploymentId: String,
        stoppedBackupKey: String? = null,
    ): AppDatabase {
        require(stoppedBackupKey == null || stoppedBackupKey.startsWith("stopped/$appId/")) { "다른 앱의 백업입니다" }
        val reserved = reserve(appId, AppDbEnv.DEV, deploymentId = deploymentId)
        return try {
            if (stoppedBackupKey != null) {
                restoreBackup(reserved.id, stoppedBackupKey)
            } else {
                build(reserved.id, repository.findActive(appId, AppDbEnv.PROD)?.id)
            }
        } catch (e: Exception) {
            discardQuietly(reserved.id)
            throw e
        }
    }

    /**
     * [appDatabaseId]를 그 환경의 `ACTIVE`로 바꾸고, 이전 `ACTIVE`를 `RETIRED`로 바꿔 돌려줍니다(한 트랜잭션).
     * 확인용 배포는 새 확인용 pod가 Healthy일 때, 공개 승인 전환은 주소를 바꿀 때(`SWITCH_ROUTE`) 부릅니다.
     */
    fun activate(appDatabaseId: Long): AppDatabase? {
        requireEnabled()
        return transactions.execute { repository.activate(appDatabaseId) }
    }

    /** 공개 DB 쓰기 잠금(전환 단계 `LOCK_WRITES`, 롤백). 끊은 쓰기 세션 수를 돌려줍니다. */
    fun lockWrites(appId: Long): Int {
        repository.requestUnlock(appId)
        return r.provisioner.lockWrites(appId)
    }

    /** 쓰기 잠금 해제. 전환 실패 처리 3단계와 `UNLOCK_WRITES` 단계에서 부릅니다. */
    fun unlockWrites(appId: Long) {
        r.provisioner.unlockWrites(appId)
        repository.completeUnlock(appId)
    }

    /**
     * 교체된 DB(`RETIRED`)에서 제한 계정의 `CONNECT`를 회수하고 남은 세션을 끊습니다(`UNLOCK_WRITES` 단계 앞부분).
     * 이전 pod가 이전 공개 DB에 쓰지 못하게 한 다음 [unlockWrites]를 부릅니다.
     */
    fun closeRetired(appDatabaseId: Long): Int {
        val database = repository.get(appDatabaseId)
        check(database.status == AppDatabaseStatus.RETIRED) { "교체된 앱 DB만 닫을 수 있습니다: ${database.name} ${database.status}" }
        return r.provisioner.closeForApp(database.appId, database.env, database.name)
    }

    /** 마이그레이션 Job의 Flyway 걸린 시간(14절)을 남깁니다. 적용할 마이그레이션이 없었으면 부르지 않습니다. */
    fun recordMigrationDuration(
        appDatabaseId: Long,
        durationMs: Int,
    ) {
        requireEnabled()
        repository.setMigrationDuration(appDatabaseId, durationMs)
    }

    /** 만들다 실패했거나 전환이 실패한 `CREATING` DB를 지우고 예약을 돌려줍니다. 백업하지 않습니다. */
    fun discard(appDatabaseId: Long) {
        val database = repository.get(appDatabaseId)
        if (database.status == AppDatabaseStatus.DROPPED) return
        check(database.status == AppDatabaseStatus.CREATING) { "만드는 중인 앱 DB만 버릴 수 있습니다: ${database.name} ${database.status}" }
        r.provisioner.dropDatabase(database.name)
        repository.markDropped(database.id, setOf(AppDatabaseStatus.CREATING), null)
    }

    /**
     * 교체된 DB를 지웁니다. 공개 DB는 먼저 S3에 백업하고 `pg_restore --list`로 확인한 뒤 지우고 백업 키를 돌려줍니다(6절).
     * 테스트 DB는 백업하지 않습니다. 백업이 실패하면 지우지 않고 예외를 던집니다(다음 정리에서 다시 시도).
     */
    fun dropRetired(appDatabaseId: Long): String? {
        val database = repository.get(appDatabaseId)
        if (database.status == AppDatabaseStatus.DROPPED) return database.backupKey
        check(database.status == AppDatabaseStatus.RETIRED) { "교체된 앱 DB만 지울 수 있습니다: ${database.name} ${database.status}" }
        val backupKey = if (database.env == AppDbEnv.PROD) database.backupKey ?: backup(database) else null
        r.provisioner.dropDatabase(database.name)
        repository.markDropped(database.id, setOf(AppDatabaseStatus.RETIRED), backupKey)
        return backupKey
    }

    /**
     * 롤백(DEP-13, 작업 11): 예약한 `CREATING` DB를 만들고 S3 백업을 복원합니다. 실패하면 행은 `CREATING`으로 남고 부르는 쪽이 [discard]합니다.
     */
    fun restoreBackup(
        appDatabaseId: Long,
        backupKey: String,
    ): AppDatabase {
        val target = repository.get(appDatabaseId)
        check(target.status == AppDatabaseStatus.CREATING) { "만드는 중인 앱 DB에만 복원할 수 있습니다: ${target.name} ${target.status}" }
        r.provisioner.createDatabase(target.appId, target.env, target.name)
        r.backups.withDownload(backupKey) { file ->
            r.tools.verify(file)
            r.tools.restore(file, adminEndpoint(target))
        }
        r.provisioner.applyGrants(target.appId, target.env, target.name)
        log.info("앱 DB 백업을 복원했습니다. target={} backupKey={}", target.name, backupKey)
        return target
    }

    /**
     * 앱 폐기(INT-06 「앱 DB 삭제」, 12절): 남은 앱 DB를 모두 지우고 공용 데이터 권한을 거둔 뒤 역할 여섯 개와 pod 접속 수단을 지웁니다.
     * 공개 DB 백업은 운영 관리가 먼저 해 둡니다. 여기서는 백업하지 않습니다.
     */
    fun deleteApp(
        appId: Long,
        preserveRetired: Boolean = false,
    ) {
        val runtime = r
        if (preserveRetired) {
            repository
                .findLive(appId)
                .filter {
                    it.env == AppDbEnv.PROD && it.status == AppDatabaseStatus.RETIRED
                }.forEach { dropRetired(it.id) }
        }
        repository.findLive(appId).forEach { database ->
            runtime.provisioner.dropDatabase(database.name)
            repository.markDropped(database.id, AppDatabaseStatus.entries.toSet() - AppDatabaseStatus.DROPPED, null)
        }
        // 다른 DB에 권한이 남은 역할은 지울 수 없으므로 공용 데이터·샘플 DB 권한부터 거둡니다(ADR 0041·0056).
        runtime.sharedData?.revokeAll(appId)
        runtime.sampleData?.revokeAll(appId)
        runtime.provisioner.dropRoles(appId)
        runtime.workloadAccess.revoke(appId)
        repository.completeUnlock(appId)
        log.info("앱의 앱 DB를 모두 지웠습니다. appId={}", appId)
    }

    /** 앱 실행과 SQL 콘솔을 막은 다음 백업 직전에 부른다. */
    fun quiesce(appId: Long) {
        val live = repository.findLive(appId)
        if (live.isEmpty()) return
        live.filter { r.provisioner.databaseExists(it.name) }.forEach { r.provisioner.quiesce(appId, it.env, it.name) }
    }

    /** 삭제 직전 백업 객체와 덤프 형식을 다시 확인한다. 실패하면 DB를 지우지 않는다. */
    fun verifyBackup(
        appId: Long,
        key: String,
    ) {
        require(key.startsWith("stopped/$appId/") || key.startsWith("backup/$appId/")) { "다른 앱의 백업입니다" }
        r.backups.withDownload(key) { r.tools.verify(it) }
    }

    /** 중단 백업으로 원래 DB 이름을 복원한다. 실패한 복원은 삭제해 예약을 반환하며, 완료한 DB는 다시 덮어쓰지 않는다. */
    fun restoreStopped(
        appId: Long,
        names: List<String>,
        backupKey: String,
    ) {
        require(backupKey.startsWith("stopped/$appId/") || backupKey.startsWith("backup/$appId/")) { "다른 앱의 백업입니다" }
        prepareApp(appId)
        names.distinct().forEach { name ->
            val original = checkNotNull(repository.findByName(appId, name)) { "복구할 앱 DB 기록이 없습니다" }
            if (original.status == AppDatabaseStatus.ACTIVE) return@forEach
            check(original.status in setOf(AppDatabaseStatus.DROPPED, AppDatabaseStatus.CREATING)) { "복구할 수 없는 앱 DB 상태입니다" }
            val target = r.capacity.reserveDropped(original.id)
            try {
                // 앞선 실행이 물리 DB를 만든 직후 끊겼어도 빈 DB부터 같은 백업을 복원한다.
                r.provisioner.dropDatabase(target.name)
                restoreBackup(target.id, backupKey)
                activate(target.id)
            } catch (e: Exception) {
                discardQuietly(target.id)
                throw e
            }
        }
    }

    /** 앱 DB 크기를 재서 `app_database`에 남깁니다(1분 측정, 13절). 주기 실행과 알림은 부르는 쪽이 정합니다. */
    fun measureSizes(): Map<String, Long> = r.provisioner.databaseSizes().also(repository::updateSizes)

    /**
     * SQL 콘솔(10절, S15P31A406-348): [database]에 그 환경의 [account] 계정으로 **직접 로그인한** 새 연결을 엽니다.
     * 공용 계정으로 접속한 뒤 `SET ROLE`로 바꾸지 않습니다(실행할 문장이 `RESET ROLE`로 권한을 되돌릴 수 있음). 부르는 쪽이 닫습니다.
     */
    fun connect(
        database: AppDatabase,
        account: AppDbAccount,
    ): Connection = r.connector.endpoint(database.name, AppDbNames.role(database.appId, database.env, account)).connect()

    private fun backup(database: AppDatabase): String {
        val key = AppDbBackupStore.key(database.appId, database.name)
        val file = Files.createTempFile("gscode-app-db-backup-", ".dump")
        try {
            r.tools.dump(adminEndpoint(database), file)
            r.tools.verify(file)
            r.backups.put(key, file)
        } finally {
            Files.deleteIfExists(file)
        }
        repository.setBackupKey(database.id, key)
        log.info("공개 DB를 백업했습니다. database={} key={}", database.name, key)
        return key
    }

    private fun adminEndpoint(database: AppDatabase): PgEndpoint =
        r.connector.endpoint(database.name, AppDbNames.role(database.appId, database.env, AppDbAccount.ADMIN))

    private fun discardQuietly(appDatabaseId: Long) {
        try {
            discard(appDatabaseId)
        } catch (e: Exception) {
            log.error("만들다 실패한 앱 DB를 지우지 못했습니다. 다음 정리에서 다시 지웁니다. appDatabaseId={}", appDatabaseId, e)
        }
    }

    private companion object {
        val CLONE_SOURCES = setOf(AppDatabaseStatus.ACTIVE, AppDatabaseStatus.RETIRED)
    }
}

/** 앱 DB 기능 플래그(`gscode.app-db.enabled`)가 꺼져 있습니다. */
class AppDbDisabledException : IllegalStateException("앱 DB 기능이 꺼져 있습니다(APP_DB_ENABLED).")
