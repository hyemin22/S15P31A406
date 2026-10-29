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
import java.sql.SQLException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * 담당자 SQL 콘솔(ADR 0035 10절, ADB-01·02, SQL-01·03, S15P31A406-348)입니다.
 *
 * - **계정**: 그 환경의 제한 계정(`<env>-rw`, DML만)으로 **직접 로그인**합니다. `SET ROLE`을 쓰지 않습니다. 관리 계정(SQL-02)은 관리자 콘솔 작업에서 붙입니다.
 * - **권한**: 조회(ADB-01·02, SQL-03)는 담당 현업자와 관리자, 실행(SQL-01)은 담당 현업자만입니다. 관리자는 운영 관리 서비스 상세에서 관리 계정으로 실행합니다.
 * - **안전장치**: 한 번에 한 문장([SqlStatementGuard]), 요청마다 새 연결·한 트랜잭션, 문장 10초·잠금 3초, 결과 500행·셀 1,000자·2MB([AppSqlRunner]).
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

    /** 권한 판정에 필요한 앱 값입니다. 트랜잭션 밖에서 쓰려고 엔티티 대신 둡니다. */
    private data class AppAccess(
        val appId: Long,
        /** 서버가 있는 앱(정적 앱이 아님)이면 true입니다. */
        val usable: Boolean,
        /** 중지·보관되지 않았으면 true입니다. */
        val running: Boolean,
    )

    /** ADB-01 앱 DB 상태: 환경별 DB 유무·크기·Flyway 버전·전환 중 여부. */
    fun status(
        memberId: Long,
        projectId: Long,
    ): AppDatabaseResponse {
        val app = access(memberId, projectId, ownerOnly = false)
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
                    migrationVersion = database?.let(::migrationVersion),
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

    /** ADB-02 스키마 `public`의 테이블·뷰와 컬럼. 제한 계정으로 카탈로그만 읽습니다. */
    fun tables(
        memberId: Long,
        projectId: Long,
        env: AppDbEnv,
    ): AppDatabaseTablesResponse {
        val app = access(memberId, projectId, ownerOnly = false)
        val database = usableDatabase(app, env)
        val tables = linkedMapOf<String, MutableTableInfo>()
        try {
            appDatabaseService.connect(database, AppDbAccount.RW).use { connection ->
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
            throw translate(e)
        }
        return AppDatabaseTablesResponse(
            env = env,
            tables = tables.values.take(MAX_TABLES).map { AppDatabaseTableResponse(it.name, it.kind, it.comment, it.columns) },
            truncated = tables.size > MAX_TABLES,
        )
    }

    /** SQL-01 담당자 SQL 실행(제한 계정). */
    fun execute(
        memberId: Long,
        projectId: Long,
        env: AppDbEnv,
        request: AppSqlQueryRequest,
        clientIp: String?,
    ): AppSqlQueryResponse {
        val sql = checkNotNull(request.sql)
        val app = access(memberId, projectId, ownerOnly = true)
        val database = usableDatabase(app, env)
        val key = memberId to app.appId
        if (!running.add(key)) throw BusinessException(ErrorCode.APP_DB_BUSY)
        try {
            val audit = AuditDraft(app.appId, database, memberId, sql, clientIp)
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
                    appDatabaseService.connect(database, AppDbAccount.RW).use {
                        AppSqlRunner.execute(it, checkNotNull(checked.statement), readOnly, AppSqlRunner.Limits.OWNER)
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
                    throw translate(e)
                }
            val durationMs = elapsedMs(started)
            audit.record(isWrite = isWrite, rowCount = result.rowCount, durationMs = durationMs, sqlState = SUCCESS)
            log.info(
                "SQL 콘솔에서 실행했습니다. projectId={} env={} memberId={} keyword={} write={} rows={} durationMs={}",
                projectId,
                env,
                memberId,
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

    /** SQL-03 실행 기록(최근 것부터). 담당 현업자와 관리자가 봅니다. */
    fun auditLogs(
        memberId: Long,
        projectId: Long,
        env: AppDbEnv?,
        page: Int,
        size: Int,
    ): PageResponse<AppSqlAuditResponse> {
        val app = access(memberId, projectId, ownerOnly = false)
        val rows = audits.page(app.appId, env, (page - 1).toLong() * size, size)
        return PageResponse(rows.map(AppSqlAuditResponse::of), page, audits.count(app.appId, env))
    }

    /** 감사 한 건의 공통 값입니다. */
    private inner class AuditDraft(
        val appId: Long,
        val database: AppDatabase,
        val memberId: Long,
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
                    account = AppDbAccount.RW,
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

    /** 폐기되지 않은 앱과 회원을 확인합니다. [ownerOnly]면 담당 현업자만, 아니면 관리자도 됩니다. */
    private fun access(
        memberId: Long,
        projectId: Long,
        ownerOnly: Boolean,
    ): AppAccess =
        checkNotNull(
            readTransaction.execute {
                val member =
                    memberRepository.findByIdOrNull(memberId)?.takeIf { it.isActive } ?: throw BusinessException(ErrorCode.UNAUTHORIZED)
                val app =
                    appRepository.findByIdOrNull(projectId)?.takeUnless { it.isDisposed }
                        ?: throw BusinessException(ErrorCode.PROJECT_NOT_FOUND)
                val isOwner = app.owner.id == member.id
                if (!isOwner && (ownerOnly || member.role != MemberRole.ADMIN)) throw BusinessException(ErrorCode.FORBIDDEN)
                AppAccess(checkNotNull(app.id), usable = !app.type.isStatic, running = app.status !in STOPPED_STATUSES)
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
    private fun migrationVersion(database: AppDatabase): String? =
        try {
            appDatabaseService.connect(database, AppDbAccount.RW).use {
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

    /** DB 오류를 응답 오류로 바꿉니다. DB 메시지는 담당자에게만 돌려주고 서버 로그에는 SQLSTATE만 남깁니다. */
    private fun translate(e: SQLException): BusinessException {
        val state = e.sqlState.orEmpty()
        return when {
            state == SizeGuard.SIZE_LIMIT_SQLSTATE -> BusinessException(ErrorCode.APP_DB_SIZE_LIMIT_EXCEEDED)
            state == TOO_MANY_CONNECTIONS -> BusinessException(ErrorCode.APP_DB_BUSY)
            state.startsWith("08") || state.startsWith("28") || state == CANNOT_CONNECT_NOW || state.isEmpty() -> {
                log.error("앱 DB에 접속하지 못했습니다. sqlState={}", state, e)
                BusinessException(ErrorCode.EXTERNAL_SYSTEM_ERROR)
            }
            else -> BusinessException(ErrorCode.APP_DB_STATEMENT_FAILED, listOf(ErrorResponse.FieldError("sql", reason(e))))
        }
    }

    /**
     * 담당자에게 돌려줄 오류 문구입니다. 드라이버 메시지(`ERROR: …`, 다음 줄부터 `Detail`·`Position`)의 첫 줄과 위치만 씁니다.
     * `Detail`에는 행의 값이 들어갈 수 있어 넣지 않습니다.
     */
    private fun reason(e: SQLException): String {
        val state = e.sqlState
        val lines = e.message.orEmpty().lines()
        val primary = lines.first().removePrefix("ERROR: ").trim()
        val message =
            when (state) {
                QUERY_CANCELED -> "${AppSqlRunner.Limits.OWNER.statementTimeout.seconds}초 안에 끝나지 않아 취소했습니다."
                LOCK_NOT_AVAILABLE -> "다른 작업이 잡고 있는 잠금을 ${AppSqlRunner.Limits.OWNER.lockTimeout.seconds}초 안에 얻지 못했습니다."
                INSUFFICIENT_PRIVILEGE -> "권한이 없습니다. 담당자 콘솔은 데이터 조회·추가·수정·삭제만 할 수 있습니다. ($primary)"
                else -> primary
            }
        val position = lines.firstNotNullOfOrNull { POSITION.find(it)?.groupValues?.get(1) }?.let { " 위치 $it" }.orEmpty()
        return "$message (SQLSTATE $state$position)"
    }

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
