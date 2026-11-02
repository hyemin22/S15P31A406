package kr.co.gscode.deployment.appdb.console

import kr.co.gscode.deployment.appdb.AppDatabase
import kr.co.gscode.deployment.appdb.AppDatabaseRepository
import kr.co.gscode.deployment.appdb.AppDatabaseService
import kr.co.gscode.deployment.appdb.AppDbAccount
import kr.co.gscode.deployment.appdb.AppDbEnv
import kr.co.gscode.deployment.appdb.AppDbProperties
import kr.co.gscode.deployment.appdb.guard.SizeGuard
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.global.error.ErrorResponse
import kr.co.gscode.deployment.global.response.PageResponse
import kr.co.gscode.deployment.manifest.isStatic
import kr.co.gscode.deployment.member.domain.MemberRole
import kr.co.gscode.deployment.member.repository.MemberRepository
import kr.co.gscode.deployment.project.domain.AppStatus
import kr.co.gscode.deployment.project.repository.AppRepository
import org.slf4j.LoggerFactory
import org.springframework.data.repository.findByIdOrNull
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Connection
import java.sql.SQLException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/** SQL 콘솔 종류입니다. 로그인 계정과 실행 한도가 다릅니다(ADR 0035 10절). */
enum class AppDbConsole(
    val account: AppDbAccount,
    val limits: AppSqlRunner.Limits,
) {
    /** 담당자 콘솔(포털 앱 상세): 제한 계정, 문장 10초 */
    OWNER(AppDbAccount.RW, AppSqlRunner.Limits.OWNER),

    /** 관리자 콘솔(운영 관리 서비스 상세): 관리 계정, 문장 60초 */
    ADMIN(AppDbAccount.ADMIN, AppSqlRunner.Limits.ADMIN),
}

/**
 * 앱 DB SQL 콘솔(ADR 0035 10절)입니다. 담당자 콘솔(ADB-01·02, SQL-01·03, S15P31A406-348)과 관리자 콘솔(SQL-02, ADB-03 공간 정리, S15P31A406-349)이 함께 씁니다.
 *
 * - **계정**: 담당자 콘솔은 그 환경의 제한 계정(`<env>-rw`, DML만), 관리자 콘솔은 관리 계정(`<env>-admin`, 그 앱 DB의 모든 권한)으로 **직접 로그인**합니다([AppDbConsole]).
 *   `SET ROLE`을 쓰지 않습니다.
 * - **권한**: 담당자 경로의 조회(ADB-01·02, SQL-03)는 담당 현업자와 관리자, 실행(SQL-01)은 담당 현업자만입니다.
 *   관리자 경로(`/api/v1/admin/projects/{projectId}/database`, 운영 관리 서비스 상세)는 조회·실행·공간 정리 모두 관리자만입니다.
 * - **안전장치**: 한 번에 한 문장([SqlStatementGuard]), 요청마다 새 연결·한 트랜잭션, 문장 10초(관리자 60초)·잠금 3초, 결과 500행·셀 1,000자·2MB([AppSqlRunner]).
 *   같은 사람이 같은 앱에 동시에 하나만 실행합니다(이 서버 안에서. 제한 계정 연결 한도 3이 서버 사이를 막음).
 * - **공개 DB 쓰기 확인**: 공개 DB는 먼저 `READ ONLY`로 실행하고, DB가 `25006`으로 거절하면 ERR-ADB-03(확인 필요)입니다. 화면이 앱 이름을 입력받은 뒤
 *   `confirmWrite: true`로 다시 보내면 쓰기로 실행합니다. 공개 승인 전환 중에는 공개 DB에 조회만 됩니다(ERR-ADB-08).
 * - **감사**: DB에 보냈거나 플랫폼이 거절한 실행은 모두 `app_sql_audit`에 남깁니다. 실행 결과와 관계없이 남도록 트랜잭션 밖에서 씁니다.
 *   문장 원문과 결과 값은 서버 로그에 남기지 않습니다.
 */
@Service
class AppDbConsoleService(
    private val appRepository: AppRepository,
    private val memberRepository: MemberRepository,
    private val appDatabaseService: AppDatabaseService,
    private val appDatabases: AppDatabaseRepository,
    private val audits: AppSqlAuditRepository,
    private val properties: AppDbProperties,
    private val jdbcTemplate: JdbcTemplate,
    transactionManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val readTransaction = TransactionTemplate(transactionManager).apply { isReadOnly = true }

    /** 실행 중인 (회원, 앱)입니다. */
    private val running = ConcurrentHashMap.newKeySet<Pair<Long, Long>>()

    /** 누가 부를 수 있는지입니다. */
    private enum class Caller {
        /** 담당 현업자와 관리자(담당자 경로의 조회) */
        OWNER_OR_ADMIN,

        /** 담당 현업자만(SQL-01) */
        OWNER,

        /** 관리자만(관리자 경로) */
        ADMIN,
    }

    /** 권한 판정에 필요한 앱 값입니다. 트랜잭션 밖에서 쓰려고 엔티티 대신 둡니다. */
    private data class AppAccess(
        val appId: Long,
        /** 서버가 있는 앱(정적 앱이 아님)이면 true입니다. */
        val usable: Boolean,
        /** 중지·보관되지 않았으면 true입니다. */
        val running: Boolean,
    )

    /** ADB-01 앱 DB 상태: 환경별 DB 유무·크기·Flyway 버전·전환 중 여부. [console]이 [AppDbConsole.ADMIN]이면 관리자 경로입니다. */
    fun status(
        memberId: Long,
        projectId: Long,
        console: AppDbConsole = AppDbConsole.OWNER,
    ): AppDatabaseResponse {
        val app = access(memberId, projectId, readerOf(console))
        val available = app.usable && appDatabaseService.isEnabled
        val databases =
            AppDbEnv.entries.map { env ->
                val database = if (available) appDatabases.findActive(app.appId, env) else null
                AppDatabaseEnvResponse(
                    env = env,
                    exists = database != null,
                    sizeBytes = database?.sizeBytes,
                    sizeMeasuredAt = database?.sizeMeasuredAt,
                    createdAt = database?.createdAt,
                    migrationVersion = database?.let { migrationVersion(it, console.account) },
                )
            }
        return AppDatabaseResponse(
            projectId = projectId,
            available = available,
            sizeLimitBytes = properties.capacity.perDatabase.toBytes(),
            promoting = available && isPromoting(app.appId),
            databases = databases,
        )
    }

    /** ADB-02 스키마 `public`의 테이블·뷰와 컬럼. 그 콘솔의 계정으로 카탈로그만 읽습니다. */
    fun tables(
        memberId: Long,
        projectId: Long,
        env: AppDbEnv,
        console: AppDbConsole = AppDbConsole.OWNER,
    ): AppDatabaseTablesResponse {
        val app = access(memberId, projectId, readerOf(console))
        val database = usableDatabase(app, env)
        val tables = linkedMapOf<String, MutableTableInfo>()
        try {
            appDatabaseService.connect(database, console.account).use { connection ->
                connection.autoCommit = false
                connection.createStatement().use {
                    it.execute("SET TRANSACTION READ ONLY")
                    it.execute("SET LOCAL statement_timeout = ${CATALOG_TIMEOUT.toMillis()}")
                }
                connection.prepareStatement(TABLES_SQL).use { statement ->
                    statement.executeQuery().use { rs ->
                        while (rs.next()) {
                            val table =
                                tables.getOrPut(rs.getString("table_name")) {
                                    MutableTableInfo(
                                        rs.getString("table_name"),
                                        if (rs.getString("relkind") in VIEW_KINDS) "VIEW" else "TABLE",
                                        rs.getString("table_comment"),
                                    )
                                }
                            table.columns +=
                                AppDatabaseColumnResponse(
                                    name = rs.getString("column_name"),
                                    type = rs.getString("column_type"),
                                    nullable = rs.getBoolean("nullable"),
                                    primaryKey = rs.getBoolean("primary_key"),
                                    comment = rs.getString("column_comment"),
                                )
                        }
                    }
                }
                connection.rollback()
            }
        } catch (e: SQLException) {
            throw translate(e, console)
        }
        return AppDatabaseTablesResponse(
            env = env,
            tables = tables.values.take(MAX_TABLES).map { AppDatabaseTableResponse(it.name, it.kind, it.comment, it.columns) },
            truncated = tables.size > MAX_TABLES,
        )
    }

    /** SQL-01 담당자 SQL 실행(제한 계정), SQL-02 관리자 SQL 실행(관리 계정, [console]이 [AppDbConsole.ADMIN]). */
    fun execute(
        memberId: Long,
        projectId: Long,
        env: AppDbEnv,
        request: AppSqlQueryRequest,
        clientIp: String?,
        console: AppDbConsole = AppDbConsole.OWNER,
    ): AppSqlQueryResponse {
        val sql = checkNotNull(request.sql)
        val app = access(memberId, projectId, if (console == AppDbConsole.ADMIN) Caller.ADMIN else Caller.OWNER)
        val database = usableDatabase(app, env)
        val key = memberId to app.appId
        if (!running.add(key)) throw BusinessException(ErrorCode.APP_DB_BUSY)
        try {
            val audit = AuditDraft(app.appId, database, memberId, console.account, sql, clientIp)
            val checked = SqlStatementGuard.check(sql)
            if (!checked.allowed) {
                audit.record(isWrite = null, rowCount = null, durationMs = null, sqlState = null)
                throw BusinessException(
                    ErrorCode.APP_DB_STATEMENT_NOT_ALLOWED,
                    listOf(ErrorResponse.FieldError("sql", checkNotNull(checked.reason))),
                )
            }
            val confirmWrite = env == AppDbEnv.PROD && request.confirmWrite == true
            val promoting = env == AppDbEnv.PROD && isPromoting(app.appId)
            if (confirmWrite && promoting) {
                audit.record(isWrite = true, rowCount = null, durationMs = null, sqlState = null)
                throw BusinessException(ErrorCode.APP_DB_PROMOTING)
            }
            // 공개 DB는 확인받기 전까지 READ ONLY로만 실행합니다. 쓰기 여부는 DB가 판정합니다.
            val readOnly = env == AppDbEnv.PROD && !confirmWrite
            val isWrite = if (env == AppDbEnv.PROD) confirmWrite else null
            val started = System.nanoTime()
            val result =
                try {
                    appDatabaseService.connect(database, console.account).use {
                        AppSqlRunner.execute(it, checkNotNull(checked.statement), readOnly, console.limits)
                    }
                } catch (e: SQLException) {
                    val durationMs = elapsedMs(started)
                    if (readOnly && e.sqlState == READ_ONLY_VIOLATION) {
                        audit.record(isWrite = true, rowCount = null, durationMs = durationMs, sqlState = e.sqlState)
                        throw BusinessException(if (promoting) ErrorCode.APP_DB_PROMOTING else ErrorCode.APP_DB_WRITE_CONFIRM_REQUIRED)
                    }
                    audit.record(
                        isWrite = if (confirmWrite) true else null,
                        rowCount = null,
                        durationMs = durationMs,
                        sqlState = e.sqlState,
                    )
                    throw translate(e, console)
                }
            val durationMs = elapsedMs(started)
            audit.record(isWrite = isWrite, rowCount = result.rowCount, durationMs = durationMs, sqlState = SUCCESS)
            log.info(
                "SQL 콘솔에서 실행했습니다. projectId={} env={} memberId={} account={} keyword={} write={} rows={} durationMs={}",
                projectId,
                env,
                memberId,
                console.account,
                checked.keyword,
                isWrite,
                result.rowCount,
                durationMs,
            )
            return AppSqlQueryResponse(
                env = env,
                hasResultSet = result.hasResultSet,
                columns = result.columns,
                rows = result.rows,
                rowCount = result.rowCount,
                truncated = result.truncated,
                durationMs = durationMs.toLong(),
                write = isWrite,
            )
        } finally {
            running.remove(key)
        }
    }

    /** SQL-03 실행 기록(최근 것부터). 담당 현업자와 관리자가 봅니다. 두 콘솔의 기록이 함께 나옵니다(`account`로 구분). */
    fun auditLogs(
        memberId: Long,
        projectId: Long,
        env: AppDbEnv?,
        page: Int,
        size: Int,
        console: AppDbConsole = AppDbConsole.OWNER,
    ): PageResponse<AppSqlAuditResponse> {
        val app = access(memberId, projectId, readerOf(console))
        val rows = audits.page(app.appId, env, (page - 1).toLong() * size, size)
        return PageResponse(rows.map(AppSqlAuditResponse::of), page, audits.count(app.appId, env))
    }

    /**
     * ADB-03 공간 정리(관리자, ADR 0035 13절): 관리 계정으로 스키마 `public`의 테이블 하나에 `VACUUM FULL`을 실행해 파일을 줄입니다.
     * `VACUUM`은 트랜잭션 안에서 실행할 수 없어 SQL 콘솔(SQL-02)로는 할 수 없습니다. 화면이 ADB-02의 테이블마다 차례로 부릅니다.
     * 요청 하나가 Gateway·ALB 시간 제한을 넘지 않도록 테이블 하나씩 받습니다. 문장 60초·잠금 3초이고, 감사에 `VACUUM FULL` 문장으로 남깁니다.
     * 공개 승인 전환 중에는 공개 DB를 정리하지 않습니다(복제와 잠금이 겹침).
     */
    fun vacuum(
        memberId: Long,
        projectId: Long,
        env: AppDbEnv,
        request: AppDbVacuumRequest,
        clientIp: String?,
    ): AppDbVacuumResponse {
        val table = checkNotNull(request.table)
        val app = access(memberId, projectId, Caller.ADMIN)
        val database = usableDatabase(app, env)
        val key = memberId to app.appId
        if (!running.add(key)) throw BusinessException(ErrorCode.APP_DB_BUSY)
        try {
            val statement = "VACUUM FULL public.${quoteIdentifier(table)}"
            val audit = AuditDraft(app.appId, database, memberId, AppDbAccount.ADMIN, statement, clientIp)
            if (env == AppDbEnv.PROD && isPromoting(app.appId)) {
                audit.record(isWrite = true, rowCount = null, durationMs = null, sqlState = null)
                throw BusinessException(ErrorCode.APP_DB_PROMOTING)
            }
            val started = System.nanoTime()
            val result =
                try {
                    appDatabaseService.connect(database, AppDbAccount.ADMIN).use { runVacuum(it, table, statement) }
                } catch (e: SQLException) {
                    audit.record(isWrite = true, rowCount = null, durationMs = elapsedMs(started), sqlState = e.sqlState)
                    throw translate(e, AppDbConsole.ADMIN)
                }
            if (result == null) {
                audit.record(isWrite = true, rowCount = null, durationMs = null, sqlState = null)
                throw BusinessException(
                    ErrorCode.INVALID_REQUEST,
                    listOf(ErrorResponse.FieldError("table", "스키마 public에 이 이름의 테이블이 없습니다.")),
                )
            }
            val durationMs = elapsedMs(started)
            audit.record(isWrite = true, rowCount = null, durationMs = durationMs, sqlState = SUCCESS)
            // 1분 측정을 기다리지 않고 ADB-01의 크기를 바로 바꿉니다.
            appDatabases.updateSizes(mapOf(database.name to result.databaseSizeBytes))
            log.info(
                "앱 DB 공간을 정리했습니다. projectId={} env={} memberId={} beforeBytes={} afterBytes={} durationMs={}",
                projectId,
                env,
                memberId,
                result.beforeBytes,
                result.afterBytes,
                durationMs,
            )
            return AppDbVacuumResponse(env, table, result.beforeBytes, result.afterBytes, result.databaseSizeBytes, durationMs.toLong())
        } finally {
            running.remove(key)
        }
    }

    private data class VacuumResult(
        val beforeBytes: Long,
        val afterBytes: Long,
        val databaseSizeBytes: Long,
    )

    /** 테이블이 없으면 실행하지 않고 null입니다. */
    private fun runVacuum(
        connection: Connection,
        table: String,
        statement: String,
    ): VacuumResult? {
        val limits = AppDbConsole.ADMIN.limits
        // VACUUM은 트랜잭션 밖이라 SET LOCAL이 듣지 않습니다. 연결을 다시 쓰지 않으므로 세션 설정으로 겁니다.
        connection.autoCommit = true
        connection.createStatement().use {
            it.execute("SET statement_timeout = ${limits.statementTimeout.toMillis()}")
            it.execute("SET lock_timeout = ${limits.lockTimeout.toMillis()}")
        }
        val before = tableSize(connection, table) ?: return null
        connection.createStatement().use { it.execute(statement) }
        val after = checkNotNull(tableSize(connection, table))
        val databaseSize =
            connection.createStatement().use { jdbc ->
                jdbc.executeQuery("SELECT pg_database_size(current_database())").use {
                    it.next()
                    it.getLong(1)
                }
            }
        return VacuumResult(before, after, databaseSize)
    }

    /** 스키마 `public`의 테이블 하나의 전체 크기(인덱스·TOAST 포함)입니다. 없으면 null입니다. */
    private fun tableSize(
        connection: Connection,
        table: String,
    ): Long? =
        connection.prepareStatement(TABLE_SIZE_SQL).use { statement ->
            statement.setString(1, table)
            statement.executeQuery().use { if (it.next()) it.getLong(1) else null }
        }

    /** 감사 한 건의 공통 값입니다. */
    private inner class AuditDraft(
        val appId: Long,
        val database: AppDatabase,
        val memberId: Long,
        val account: AppDbAccount,
        val statement: String,
        val clientIp: String?,
    ) {
        fun record(
            isWrite: Boolean?,
            rowCount: Long?,
            durationMs: Int?,
            sqlState: String?,
        ) {
            audits.insert(
                AppSqlAudit(
                    appId = appId,
                    env = database.env,
                    appDatabaseId = database.id,
                    memberId = memberId,
                    account = account,
                    statement = statement,
                    isWrite = isWrite,
                    rowCount = rowCount,
                    durationMs = durationMs,
                    sqlState = sqlState,
                    clientIp = clientIp,
                ),
            )
        }
    }

    private class MutableTableInfo(
        val name: String,
        val kind: String,
        val comment: String?,
    ) {
        val columns = mutableListOf<AppDatabaseColumnResponse>()
    }

    /** 조회 API를 부를 수 있는 사람입니다. 관리자 경로는 관리자만, 담당자 경로는 담당 현업자와 관리자입니다. */
    private fun readerOf(console: AppDbConsole): Caller = if (console == AppDbConsole.ADMIN) Caller.ADMIN else Caller.OWNER_OR_ADMIN

    /** 폐기되지 않은 앱과 회원을 확인합니다. 관리자 여부는 토큰이 아니라 DB의 현재 역할로 봅니다. */
    private fun access(
        memberId: Long,
        projectId: Long,
        caller: Caller,
    ): AppAccess =
        checkNotNull(
            readTransaction.execute {
                val member =
                    memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive } ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
                val app =
                    appRepository.findByIdOrNull(projectId)?.takeUnless { it.isDisposed }
                        ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
                val isOwner = app.owner.id == member.id
                val isAdmin = member.role == MemberRole.ADMIN
                val allowed =
                    when (caller) {
                        Caller.OWNER_OR_ADMIN -> isOwner || isAdmin
                        Caller.OWNER -> isOwner
                        Caller.ADMIN -> isAdmin
                    }
                if (!allowed) throw BusinessException(ErrorCode.FORBIDDEN)
                val idle = jdbcTemplate.queryForObject("SELECT ops_app_current_operation(?) IS NULL", Boolean::class.java, app.id) == true
                AppAccess(checkNotNull(app.id), usable = !app.type.isStatic, running = app.status !in STOPPED_STATUSES && idle)
            },
        )

    /** 실행할 수 있는 그 환경의 `ACTIVE` DB입니다. 기능이 꺼졌거나, 정적 앱이거나, 앱이 중지됐거나, DB가 없으면 ERR-ADB-06입니다. */
    private fun usableDatabase(
        app: AppAccess,
        env: AppDbEnv,
    ): AppDatabase {
        if (!appDatabaseService.isEnabled || !app.usable || !app.running) throw BusinessException(ErrorCode.APP_DB_NOT_AVAILABLE)
        return appDatabases.findActive(app.appId, env) ?: throw BusinessException(ErrorCode.APP_DB_NOT_AVAILABLE)
    }

    private fun isPromoting(appId: Long): Boolean =
        jdbcTemplate.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM publish_request WHERE app_id = ? AND status = 'PROMOTING')",
            Boolean::class.java,
            appId,
        ) == true

    /** 마지막으로 성공한 Flyway 버전입니다. 기록 테이블이 없거나 읽지 못하면 null입니다(ADB-01은 실패하지 않음). */
    private fun migrationVersion(
        database: AppDatabase,
        account: AppDbAccount,
    ): String? =
        try {
            appDatabaseService.connect(database, account).use {
                AppSqlRunner
                    .execute(it, FLYWAY_VERSION_SQL, readOnly = true, AppSqlRunner.Limits(statementTimeout = CATALOG_TIMEOUT))
                    .rows
                    .firstOrNull()
                    ?.firstOrNull()
            }
        } catch (e: SQLException) {
            if (e.sqlState != UNDEFINED_TABLE) {
                log.warn("앱 DB의 마이그레이션 버전을 읽지 못했습니다. appDatabaseId={} sqlState={}", database.id, e.sqlState)
            }
            null
        }

    /** DB 오류를 응답 오류로 바꿉니다. DB 메시지는 실행한 사람에게만 돌려주고 서버 로그에는 SQLSTATE만 남깁니다. */
    private fun translate(
        e: SQLException,
        console: AppDbConsole,
    ): BusinessException {
        val state = e.sqlState.orEmpty()
        return when {
            state == SizeGuard.SIZE_LIMIT_SQLSTATE -> BusinessException(ErrorCode.APP_DB_SIZE_LIMIT_EXCEEDED)
            state == TOO_MANY_CONNECTIONS -> BusinessException(ErrorCode.APP_DB_BUSY)
            state.startsWith("08") || state.startsWith("28") || state == CANNOT_CONNECT_NOW || state.isEmpty() -> {
                log.error("앱 DB에 접속하지 못했습니다. sqlState={}", state, e)
                BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
            }
            else -> BusinessException(ErrorCode.APP_DB_STATEMENT_FAILED, listOf(ErrorResponse.FieldError("sql", reason(e, console))))
        }
    }

    /**
     * 담당자에게 돌려줄 오류 문구입니다. 드라이버 메시지(`ERROR: …`, 다음 줄부터 `Detail`·`Position`)의 첫 줄과 위치만 씁니다.
     * `Detail`에는 행의 값이 들어갈 수 있어 넣지 않습니다.
     */
    private fun reason(
        e: SQLException,
        console: AppDbConsole,
    ): String {
        val state = e.sqlState
        val lines = e.message.orEmpty().lines()
        val primary = lines.first().removePrefix("ERROR: ").trim()
        val message =
            when (state) {
                QUERY_CANCELED -> "${console.limits.statementTimeout.seconds}초 안에 끝나지 않아 취소했습니다."
                LOCK_NOT_AVAILABLE -> "다른 작업이 잡고 있는 잠금을 ${console.limits.lockTimeout.seconds}초 안에 얻지 못했습니다."
                INSUFFICIENT_PRIVILEGE ->
                    if (console == AppDbConsole.OWNER) {
                        "권한이 없습니다. 담당자 콘솔은 데이터 조회·추가·수정·삭제만 할 수 있습니다. ($primary)"
                    } else {
                        "권한이 없습니다. 관리 계정은 이 앱 DB 안의 객체만 다룰 수 있습니다. ($primary)"
                    }
                else -> primary
            }
        val position = lines.firstNotNullOfOrNull { POSITION.find(it)?.groupValues?.get(1) }?.let { " 위치 $it" }.orEmpty()
        return "$message (SQLSTATE $state$position)"
    }

    /** 식별자를 큰따옴표로 감쌉니다(안의 큰따옴표는 두 번). 테이블이 있는지는 실행 전에 카탈로그로 확인합니다. */
    private fun quoteIdentifier(name: String): String = "\"" + name.replace("\"", "\"\"") + "\""

    private fun elapsedMs(started: Long): Int = ((System.nanoTime() - started) / 1_000_000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    companion object {
        /** ADB-02가 돌려주는 최대 테이블 수입니다. */
        const val MAX_TABLES = 300

        private const val SUCCESS = "00000"
        private const val READ_ONLY_VIOLATION = "25006"
        private const val UNDEFINED_TABLE = "42P01"
        private const val INSUFFICIENT_PRIVILEGE = "42501"
        private const val QUERY_CANCELED = "57014"
        private const val LOCK_NOT_AVAILABLE = "55P03"
        private const val TOO_MANY_CONNECTIONS = "53300"
        private const val CANNOT_CONNECT_NOW = "57P03"
        private val CATALOG_TIMEOUT: Duration = Duration.ofSeconds(5)
        private val STOPPED_STATUSES = setOf(AppStatus.STOPPED, AppStatus.ARCHIVED, AppStatus.DISPOSED)
        private val VIEW_KINDS = setOf("v", "m")
        private val POSITION = Regex("""^\s*Position: (\d+)""")

        /** 스키마 `public`의 테이블 하나의 크기입니다. `VACUUM FULL`을 할 수 있는 일반·파티션 테이블과 구체화 뷰만 찾습니다. */
        private const val TABLE_SIZE_SQL =
            "SELECT pg_total_relation_size(c.oid) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace " +
                "WHERE n.nspname = 'public' AND c.relname = ? AND c.relkind IN ('r', 'p', 'm')"

        private const val FLYWAY_VERSION_SQL =
            "SELECT version FROM public.flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1"

        /** 스키마 `public`의 테이블(파티션 자식 제외)·뷰·구체화 뷰·외부 테이블과 컬럼입니다. 카탈로그는 누구나 읽을 수 있습니다. */
        private val TABLES_SQL =
            """
            SELECT c.relname AS table_name, c.relkind, obj_description(c.oid, 'pg_class') AS table_comment,
                   a.attname AS column_name, format_type(a.atttypid, a.atttypmod) AS column_type, NOT a.attnotnull AS nullable,
                   EXISTS (SELECT 1 FROM pg_index i WHERE i.indrelid = c.oid AND i.indisprimary AND a.attnum = ANY (i.indkey)) AS primary_key,
                   col_description(c.oid, a.attnum) AS column_comment
            FROM pg_class c
            JOIN pg_namespace n ON n.oid = c.relnamespace
            JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum > 0 AND NOT a.attisdropped
            WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p', 'v', 'm', 'f') AND NOT c.relispartition
            ORDER BY c.relname, a.attnum
            """.trimIndent()
    }
}
