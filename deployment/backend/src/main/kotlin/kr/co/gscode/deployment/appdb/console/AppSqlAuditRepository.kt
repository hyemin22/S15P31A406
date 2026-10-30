package kr.co.gscode.deployment.appdb.console

import kr.co.gscode.deployment.appdb.AppDbAccount
import kr.co.gscode.deployment.appdb.AppDbEnv
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import java.time.OffsetDateTime

/** SQL 콘솔 실행 기록 한 건입니다(`app_sql_audit`, DB 변경 0010). */
data class AppSqlAudit(
    val appId: Long,
    val env: AppDbEnv,
    val appDatabaseId: Long,
    val memberId: Long,
    val account: AppDbAccount,
    val statement: String,
    /** 공개 DB를 READ ONLY로 먼저 실행해 DB가 판정한 쓰기 여부입니다. 판정하지 않았으면 null입니다. */
    val isWrite: Boolean?,
    val rowCount: Long?,
    val durationMs: Int?,
    /** 결과 SQLSTATE(성공 `00000`)입니다. DB에 보내기 전에 플랫폼이 거절했으면 null입니다. */
    val sqlState: String?,
    val clientIp: String?,
)

/** SQL-03 목록의 한 행입니다. 실행한 사람의 이름을 함께 읽습니다. */
data class AppSqlAuditRow(
    val id: Long,
    val env: AppDbEnv,
    val memberId: Long,
    val memberName: String,
    val account: AppDbAccount,
    val statement: String,
    val isWrite: Boolean?,
    val rowCount: Long?,
    val durationMs: Int?,
    val sqlState: String?,
    val executedAt: OffsetDateTime,
)

/**
 * `app_sql_audit`에 남기고 읽습니다. 행은 넣기만 하고 바꾸지 않습니다(DB의 `app_sql_audit_no_update` 트리거가 `UPDATE`를 막음).
 * 호출한 쪽의 트랜잭션과 관계없이 바로 커밋되도록 트랜잭션 밖에서 부릅니다.
 */
@Repository
class AppSqlAuditRepository(
    private val jdbc: JdbcTemplate,
) {
    fun insert(audit: AppSqlAudit): Long =
        checkNotNull(
            jdbc.queryForObject(
                """
                INSERT INTO app_sql_audit
                  (app_id, env, app_database_id, member_id, account, statement, is_write, row_count, duration_ms, sqlstate, client_ip)
                VALUES (?, ?::app_env, ?, ?, ?::app_db_account, ?, ?, ?, ?, ?, ?)
                RETURNING app_sql_audit_id
                """.trimIndent(),
                Long::class.java,
                audit.appId,
                audit.env.name,
                audit.appDatabaseId,
                audit.memberId,
                audit.account.name,
                audit.statement,
                audit.isWrite,
                audit.rowCount,
                audit.durationMs,
                audit.sqlState,
                audit.clientIp?.take(CLIENT_IP_LENGTH),
            ),
        )

    /** 앱의 실행 기록을 최근 것부터 읽습니다. [env]가 null이면 두 환경 모두입니다. */
    fun page(
        appId: Long,
        env: AppDbEnv?,
        offset: Long,
        limit: Int,
    ): List<AppSqlAuditRow> =
        jdbc.query(
            """
            SELECT a.app_sql_audit_id, a.env, a.member_id, m.name AS member_name, a.account, a.statement, a.is_write,
                   a.row_count, a.duration_ms, a.sqlstate, a.executed_at
            FROM app_sql_audit a JOIN member m ON m.member_id = a.member_id
            WHERE a.app_id = ? AND (?::app_env IS NULL OR a.env = ?::app_env)
            ORDER BY a.executed_at DESC, a.app_sql_audit_id DESC
            OFFSET ? LIMIT ?
            """.trimIndent(),
            ROW_MAPPER,
            appId,
            env?.name,
            env?.name,
            offset,
            limit,
        )

    fun count(
        appId: Long,
        env: AppDbEnv?,
    ): Long =
        jdbc.queryForObject(
            "SELECT count(*) FROM app_sql_audit WHERE app_id = ? AND (?::app_env IS NULL OR env = ?::app_env)",
            Long::class.java,
            appId,
            env?.name,
            env?.name,
        ) ?: 0

    private companion object {
        /** `client_ip varchar(45)`(IPv6 최대 길이)입니다. */
        const val CLIENT_IP_LENGTH = 45

        val ROW_MAPPER =
            RowMapper { rs, _ ->
                AppSqlAuditRow(
                    id = rs.getLong("app_sql_audit_id"),
                    env = AppDbEnv.valueOf(rs.getString("env")),
                    memberId = rs.getLong("member_id"),
                    memberName = rs.getString("member_name"),
                    account = AppDbAccount.valueOf(rs.getString("account")),
                    statement = rs.getString("statement"),
                    isWrite = rs.getObject("is_write", java.lang.Boolean::class.java)?.booleanValue(),
                    rowCount = rs.getObject("row_count", java.lang.Long::class.java)?.toLong(),
                    durationMs = rs.getObject("duration_ms", Integer::class.java)?.toInt(),
                    sqlState = rs.getString("sqlstate"),
                    executedAt = rs.getObject("executed_at", OffsetDateTime::class.java),
                )
            }
    }
}
