package kr.co.gscode.deployment.appdb.console

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import kr.co.gscode.deployment.appdb.AppDbAccount
import kr.co.gscode.deployment.appdb.AppDbEnv
import java.time.OffsetDateTime

/** ADB-01 응답입니다. DB 이름·호스트·계정은 주지 않습니다(ADR 0035 10절). */
data class AppDatabaseResponse(
    val projectId: Long,
    /** 이 앱에 앱 DB 기능을 쓸 수 있는지입니다. 플랫폼 기능 플래그가 꺼졌거나 서버가 없는 앱(정적 앱)이면 false입니다. */
    val available: Boolean,
    /** DB 하나의 크기 한도(바이트)입니다. 넘으면 쓰기(`INSERT`·`UPDATE`)가 막힙니다. */
    val sizeLimitBytes: Long,
    /** 공개 승인 전환 중이면 true입니다. 그동안 공개 DB는 조회만 됩니다. */
    val promoting: Boolean,
    /** 확인용(DEV)·공개(PROD) 순서로 늘 둘입니다. */
    val databases: List<AppDatabaseEnvResponse>,
)

data class AppDatabaseEnvResponse(
    /** `DEV`는 확인용 앱의 테스트 DB, `PROD`는 공개 앱의 공개 DB입니다. */
    val env: AppDbEnv,
    /** 그 환경의 앱이 지금 쓰는 DB가 있으면 true입니다. */
    val exists: Boolean,
    /** 마지막으로 잰 크기(바이트, 1분마다 잼)입니다. 재기 전이면 null입니다. */
    val sizeBytes: Long?,
    val sizeMeasuredAt: OffsetDateTime?,
    val createdAt: OffsetDateTime?,
    /** 적용된 마지막 Flyway 마이그레이션 버전입니다. 마이그레이션이 없거나 읽지 못했으면 null입니다. */
    val migrationVersion: String?,
)

/** ADB-02 응답입니다. 스키마 `public`의 테이블·뷰와 컬럼 이름·타입만 담고 데이터는 담지 않습니다. */
data class AppDatabaseTablesResponse(
    val env: AppDbEnv,
    val tables: List<AppDatabaseTableResponse>,
    /** 테이블이 [AppDbConsoleService.MAX_TABLES]개를 넘어 뒤를 뺐으면 true입니다. */
    val truncated: Boolean,
)

data class AppDatabaseTableResponse(
    val name: String,
    /** `TABLE` 또는 `VIEW`(구체화 뷰 포함)입니다. */
    val kind: String,
    val comment: String?,
    val columns: List<AppDatabaseColumnResponse>,
)

data class AppDatabaseColumnResponse(
    val name: String,
    /** PostgreSQL 타입(예: `bigint`, `character varying(100)`, `timestamp with time zone`)입니다. */
    val type: String,
    val nullable: Boolean,
    val primaryKey: Boolean,
    val comment: String?,
)

/** SQL-01 본문입니다. */
data class AppSqlQueryRequest(
    @field:NotBlank(message = "실행할 SQL을 입력해 주세요.")
    @field:Size(max = SqlStatementGuard.MAX_LENGTH, message = "SQL은 ${SqlStatementGuard.MAX_LENGTH}자까지 보낼 수 있습니다.")
    @field:Schema(description = "실행할 SQL 한 문장")
    val sql: String? = null,
    /** 공개 DB에서 ERR-ADB-03(확인 필요)을 받은 뒤, 사용자가 확인 창에서 앱 이름을 입력했으면 true로 다시 보냅니다. */
    val confirmWrite: Boolean? = null,
) {
    override fun toString(): String = "AppSqlQueryRequest(confirmWrite=$confirmWrite)"
}

/** SQL-01 응답입니다. */
data class AppSqlQueryResponse(
    val env: AppDbEnv,
    /** 조회 결과가 있으면 true입니다(`SELECT`, `RETURNING` 등). 아니면 [rowCount]가 바뀐 행 수입니다. */
    val hasResultSet: Boolean,
    val columns: List<AppSqlRunner.Column>,
    /** 셀 값은 문자열(또는 null)입니다. 최대 500행, 셀 1,000자, 응답 2MB까지 담습니다. */
    val rows: List<List<String?>>,
    val rowCount: Long,
    /** 행·셀·응답 크기 한도로 결과를 줄였으면 true입니다. */
    val truncated: Boolean,
    val durationMs: Long,
    /** 공개 DB에서 쓰기 문장이었으면 true, 조회였으면 false입니다. 테스트 DB는 판정하지 않아 null입니다. */
    val write: Boolean?,
)

/** SQL-03 목록의 한 행입니다. 문장 원문에 값이 들어 있을 수 있어 MCP로 열지 않습니다. */
data class AppSqlAuditResponse(
    val auditId: Long,
    val env: AppDbEnv,
    val memberId: Long,
    val memberName: String,
    /** `RW`는 담당자 콘솔(제한 계정), `ADMIN`은 관리자 콘솔(관리 계정)입니다. */
    val account: AppDbAccount,
    val statement: String,
    val write: Boolean?,
    val rowCount: Long?,
    val durationMs: Int?,
    /** 결과 SQLSTATE(성공 `00000`)입니다. 플랫폼이 보내기 전에 거절했으면 null입니다. */
    val sqlState: String?,
    val executedAt: OffsetDateTime,
) {
    companion object {
        fun of(row: AppSqlAuditRow) =
            AppSqlAuditResponse(
                row.id,
                row.env,
                row.memberId,
                row.memberName,
                row.account,
                row.statement,
                row.isWrite,
                row.rowCount,
                row.durationMs,
                row.sqlState,
                row.executedAt,
            )
    }
}

/** ADB-03 공간 정리 본문입니다. 화면이 ADB-02의 테이블마다 한 번씩 보냅니다. */
data class AppDbVacuumRequest(
    @field:NotBlank(message = "정리할 테이블을 골라 주세요.")
    @field:Size(max = 63, message = "테이블 이름은 63자까지입니다.")
    @field:Schema(description = "스키마 public의 테이블 이름(따옴표 없이)")
    val table: String? = null,
)

/** ADB-03 응답입니다. 크기는 인덱스·TOAST를 포함한 바이트입니다. */
data class AppDbVacuumResponse(
    val env: AppDbEnv,
    val table: String,
    val beforeBytes: Long,
    val afterBytes: Long,
    /** 정리한 뒤의 DB 전체 크기입니다. ADB-01의 `sizeBytes`도 이 값으로 바꿉니다. */
    val databaseSizeBytes: Long,
    val durationMs: Long,
)
