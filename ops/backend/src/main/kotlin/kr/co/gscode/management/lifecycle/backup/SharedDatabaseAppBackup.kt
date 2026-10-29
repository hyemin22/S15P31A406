package kr.co.gscode.management.lifecycle.backup

import kr.co.gscode.management.lifecycle.domain.BackupTarget
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component

/** #126 공용 PostgreSQL 백업. POD_DB는 배포 플랫폼 API가 연결되기 전까지 실패로 처리한다. */
@Component
@ConditionalOnProperty(prefix = "gscode.backup", name = ["mode"], havingValue = "shared-db")
class SharedDatabaseAppBackup(
    private val tables: SharedBackupTables,
    private val dump: PostgresTableDump,
    private val store: S3BackupStore,
) : AppBackup {
    override fun precheck(
        appId: Long,
        target: BackupTarget,
    ) {
        requireShared(target)
        dump.precheck(tables.find(appId))
        store.precheck()
    }

    override fun backup(
        operation: RunningOperation,
        target: BackupTarget,
    ): String {
        requireShared(target)
        store.find(operation)?.let { return it }
        return dump.withDump(tables.find(operation.appId)) { file -> store.put(operation, file) }
    }

    override fun findBackup(operation: RunningOperation): String? = store.find(operation)

    override fun precheckRestore(
        appId: Long,
        key: String,
        target: BackupTarget,
    ) {
        requireShared(target)
        tables.requireExclusive(appId, tables.find(appId))
        check(store.exists(key)) { "백업 파일이 없습니다" }
    }

    override fun restore(
        appId: Long,
        key: String,
        target: BackupTarget,
    ) {
        requireShared(target)
        tables.requireExclusive(appId, tables.find(appId))
        store.withDownload(key) { file -> dump.restore(file) }
    }

    private fun requireShared(target: BackupTarget) {
        require(target == BackupTarget.SHARED_DB_TABLES) { "현재 실제 백업은 공용 PostgreSQL 테이블만 지원합니다" }
    }
}
