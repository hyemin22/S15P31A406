package kr.co.gscode.management.lifecycle.backup

import kr.co.gscode.management.lifecycle.client.DeploymentRuntimeClient
import kr.co.gscode.management.lifecycle.domain.BackupTarget
import kr.co.gscode.management.lifecycle.domain.RunningOperation
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.rds.RdsUtilities
import java.nio.file.Path

/** 앱 DB 전체를 백업한다. 공개 DB가 없으면 유일한 테스트 DB를 보존한다. 복원·권한 관리는 DB 제공 모듈이 담당한다. */
@Component
@ConditionalOnProperty(prefix = "gscode.backup", name = ["mode"], havingValue = "app-db")
class AppDatabaseBackup(
    private val jdbc: JdbcClient,
    private val properties: BackupProperties,
    private val store: S3BackupStore,
    private val runtime: DeploymentRuntimeClient,
    private val legacyTables: SharedBackupTables,
    private val legacyDump: PostgresTableDump,
    /** IAM 토큰 서명용. 운영은 Pod Identity(기본 자격 증명 체인)를 쓴다. */
    private val credentials: AwsCredentialsProvider = DefaultCredentialsProvider.builder().build(),
) : AppBackup {
    private val legacy by lazy { SharedDatabaseAppBackup(legacyTables, legacyDump, store) }
    private val rds by lazy {
        RdsUtilities
            .builder()
            .region(Region.of(properties.region))
            .credentialsProvider(credentials)
            .build()
    }

    init {
        require(properties.auth in setOf("iam", "password")) { "앱 DB 백업 인증 방식은 iam 또는 password입니다" }
    }

    override fun precheck(
        appId: Long,
        target: BackupTarget,
    ) {
        require(target == BackupTarget.APP_DB) { "앱 DB 전체 백업만 지원합니다" }
        withDump(appId, true) { }
        store.precheck()
    }

    override fun backup(
        operation: RunningOperation,
        target: BackupTarget,
    ): String {
        require(target == BackupTarget.APP_DB) { "앱 DB 전체 백업만 지원합니다" }
        store.find(operation)?.let { return it }
        return withDump(operation.appId, false) { store.put(operation, it) }
    }

    override fun findBackup(operation: RunningOperation): String? = if (hasDatabase(operation.appId)) store.find(operation) else null

    override fun precheckRestore(
        appId: Long,
        key: String,
        target: BackupTarget,
    ) {
        require(key.startsWith("backup/$appId/") || key.startsWith("stopped/$appId/")) { "다른 앱의 백업입니다" }
        if (target == BackupTarget.SHARED_DB_TABLES) return legacy.precheckRestore(appId, key, target)
        check(store.exists(key)) { "백업 파일이 없습니다" }
    }

    override fun restore(
        appId: Long,
        key: String,
        target: BackupTarget,
    ) {
        if (target == BackupTarget.SHARED_DB_TABLES) {
            legacy.restore(appId, key, target)
        } else {
            val operationId =
                jdbc
                    .sql("SELECT lifecycle_event_id FROM ops_app_running_operation(:id)")
                    .param("id", appId)
                    .query(Long::class.java)
                    .single()
            runtime.restoreAppDatabases(appId, key, operationId)
        }
    }

    override fun deleteRestored(
        appId: Long,
        key: String,
    ) = store.delete(appId, key)

    private fun hasDatabase(appId: Long): Boolean =
        jdbc
            .sql("SELECT EXISTS (SELECT 1 FROM app_database WHERE app_id = :id)")
            .param("id", appId)
            .query(Boolean::class.java)
            .single()

    private fun <T> withDump(
        appId: Long,
        schemaOnly: Boolean,
        consume: (Path) -> T,
    ): T {
        val source =
            jdbc
                .sql(
                    "SELECT name, env::text FROM app_database WHERE app_id = :id AND status = 'ACTIVE' " +
                        "ORDER BY CASE WHEN env = 'PROD' THEN 0 ELSE 1 END LIMIT 1",
                ).param("id", appId)
                .query { rs, _ -> rs.getString("name") to rs.getString("env").lowercase() }
                .optional()
                .orElseThrow { IllegalStateException("백업할 앱 DB가 없습니다") }
        require(Regex("app_${appId}_[1-9][0-9]*").matches(source.first)) { "앱 DB 이름이 올바르지 않습니다" }
        val user = "app-$appId.${source.second}-admin"
        val password =
            if (properties.auth == "iam") {
                rds.generateAuthenticationToken { it.hostname(properties.host).port(properties.port).username(user) }
            } else {
                require(properties.localPasswordKey.length >= 16) { "로컬 앱 DB 비밀번호 키가 필요합니다" }
                val mac = javax.crypto.Mac.getInstance("HmacSHA256")
                mac.init(javax.crypto.spec.SecretKeySpec(properties.localPasswordKey.toByteArray(), "HmacSHA256"))
                mac.doFinal(user.toByteArray()).joinToString("") { "%02x".format(it) }
            }
        return legacyDump.withDatabaseDump(
            source.first,
            user,
            password,
            if (properties.auth == "iam") "require" else "disable",
            schemaOnly,
            consume,
        )
    }
}
